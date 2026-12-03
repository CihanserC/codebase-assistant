package dev.codebase.assistant.syntax;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.codebase.assistant.graph.Code;
import dev.codebase.assistant.graph.JavaCallExtractor.FieldInfo;
import dev.codebase.assistant.graph.JavaCallExtractor.FileCalls;
import dev.codebase.assistant.graph.JavaCallExtractor.MethodInfo;
import dev.codebase.assistant.graph.JavaCallExtractor.Name;
import dev.codebase.assistant.graph.JavaCallExtractor.RawCall;
import dev.codebase.assistant.graph.JavaCallExtractor.Receiver;
import dev.codebase.assistant.graph.JavaCallExtractor.Result;
import dev.codebase.assistant.graph.JavaCallExtractor.Self;
import dev.codebase.assistant.graph.JavaCallExtractor.TypeName;
import dev.codebase.assistant.graph.JavaCallExtractor.Unknown;
import dev.codebase.assistant.graph.JavaGraphExtractor.Imports;
import dev.codebase.assistant.graph.JavaGraphExtractor.TypeInfo;
import dev.codebase.assistant.syntax.Reading.Block;
import org.treesitter.TSLanguage;
import org.treesitter.TreeSitterGo;

/**
 * Go. A package is a folder: its types are named after it ("internal.service.OwnerService") and see each other
 * without imports, and its functions form one "module" node, shared by the files of the package. A method belongs to
 * the type of its receiver, wherever in the package it is written; a struct embedding another type extends it.
 * Interfaces are implemented implicitly, so there are no "implements" edges.
 */
final class GoReader extends ReaderBase {

	private static TSLanguage grammar;

	/** Functions that are part of the language: calling one says nothing about the code. */
	private static final Set<String> BUILTINS = Set.of("len", "cap", "make", "new", "append", "copy", "delete", "close",
			"panic", "recover", "print", "println", "min", "max", "clear", "string", "int", "int8", "int16", "int32",
			"int64", "uint", "uint8", "uint16", "uint32", "uint64", "float32", "float64", "byte", "rune", "bool",
			"complex", "real", "imag");

	@Override
	public String label() {
		return "go";
	}

	@Override
	public boolean supports(String path) {
		return path.endsWith(".go");
	}

	@Override
	public synchronized TSLanguage grammar() {
		if (grammar == null) {
			grammar = new TreeSitterGo();
		}
		return grammar;
	}

	/** A function or method as it is declared. */
	private record Func(String typeFqn, String name, boolean isMethod, boolean isStatic, Ast node, Ast receiver) {
	}

	@Override
	public Reading read(String path, Ast root) {
		String clause = root.firstNamed("package_clause") == null ? "main"
				: root.firstNamed("package_clause").text().replaceFirst("^package\\s+", "").strip();
		String directory = path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : "";
		String pkg = directory.isEmpty() ? clause : Code.dotted(directory);
		Imports imports = imports(root);

		List<Ast> specs = new ArrayList<>();
		List<Ast> functions = new ArrayList<>();
		List<Ast> methods = new ArrayList<>();
		for (Ast child : root.named()) {
			switch (child.type()) {
				case "type_declaration" -> specs.addAll(child.find("type_spec"));
				case "function_declaration" -> functions.add(child);
				case "method_declaration" -> methods.add(child);
				default -> {
				}
			}
		}

		// The methods of each type, from this file
		Map<String, List<Ast>> methodsOf = new HashMap<>();
		for (Ast method : methods) {
			String receiver = receiverType(method);
			if (receiver != null) {
				methodsOf.computeIfAbsent(receiver, key -> new ArrayList<>()).add(method);
			}
		}

		List<TypeInfo> types = new ArrayList<>();
		List<FieldInfo> fields = new ArrayList<>();
		List<MethodInfo> infos = new ArrayList<>();
		List<Block> blocks = new ArrayList<>();
		List<String> enclosing = List.of(pkg);

		for (Ast spec : specs) {
			String name = spec.fieldText("name");
			Ast body = spec.field("type");
			if (name == null || body == null) {
				continue;
			}
			boolean struct = body.type().equals("struct_type");
			boolean contract = body.type().equals("interface_type");
			if (!struct && !contract) {
				continue;
			}
			String fqn = pkg + "." + name;
			List<String> extendsNames = new ArrayList<>();
			List<String> declared = new ArrayList<>();
			if (struct) {
				for (Ast field : body.find("field_declaration")) {
					Ast typeNode = field.field("type");
					String raw = typeNode == null ? null : simpleType(typeNode.text());
					List<Ast> names = field.named("field_identifier");
					if (names.isEmpty() && raw != null) {
						extendsNames.add(raw); // an embedded type
					}
					if (raw != null) {
						names.forEach(n -> fields.add(new FieldInfo(fqn, n.text(), raw)));
					}
				}
			}
			else {
				for (Ast element : body.named()) {
					if (element.type().equals("type_elem")) {
						String embedded = simpleType(element.text());
						if (embedded != null) {
							extendsNames.add(embedded);
						}
					}
					else if (element.type().equals("method_elem")) {
						declared.add(element.fieldText("name"));
						infos.add(interfaceMethod(fqn, element, path));
					}
				}
			}
			List<Ast> own = methodsOf.getOrDefault(name, List.of());
			List<String> refs = typeRefs(spec);
			own.forEach(method -> refs.addAll(typeRefs(method)));
			Map<String, Integer> uses = count(refs, Set.of(name));
			extendsNames.forEach(uses::remove);
			types.add(type(fqn, name, pkg, contract ? "interface" : "class", path, spec, own.size() + declared.size(),
					extendsNames, List.of(), uses, enclosing, imports));
			blocks.add(new Block(name, spec.startLine(), spec.endLine(), List.of()));
		}

		if (!functions.isEmpty()) {
			List<String> refs = new ArrayList<>();
			functions.forEach(function -> refs.addAll(typeRefs(function)));
			Ast first = functions.get(0);
			// The module is the package itself: the names of its types resolve in it
			types.add(new TypeInfo(pkg, Code.lastSegment(pkg), pkg, "module", path, first.startLine(),
					root.endLine(), functions.size(), List.of(), List.of(), count(refs, Set.of()), List.of(), imports));
		}

		for (Ast function : functions) {
			infos.add(method(new Func(pkg, function.fieldText("name"), false, true, function, null), pkg, path, fields));
			blocks.add(new Block(function.fieldText("name"), function.startLine(), function.endLine(), List.of()));
		}
		for (Ast method : methods) {
			String receiver = receiverType(method);
			if (receiver == null) {
				continue;
			}
			infos.add(method(new Func(pkg + "." + receiver, method.fieldText("name"), true, false, method,
					method.field("receiver")), pkg, path, fields));
			blocks.add(new Block(receiver + "." + method.fieldText("name"), method.startLine(), method.endLine(),
					List.of()));
		}
		blocks.sort((a, b) -> Integer.compare(a.startLine(), b.startLine()));
		return new Reading(types, new FileCalls(infos, fields), blocks);
	}

	/** The type a method is declared on, without its pointer and type parameters: null when it cannot be told. */
	private static String receiverType(Ast method) {
		Ast receiver = method.field("receiver");
		Ast parameter = receiver == null ? null : receiver.firstNamed("parameter_declaration");
		Ast type = parameter == null ? null : parameter.field("type");
		String name = type == null ? null : simpleType(type.text());
		return name == null ? null : last(name);
	}

	private static Imports imports(Ast root) {
		Map<String, String> single = new LinkedHashMap<>();
		for (Ast spec : root.find("import_spec")) {
			Ast literal = spec.field("path");
			if (literal == null) {
				continue;
			}
			String importPath = literal.text().replaceAll("^[\"`]|[\"`]$", "");
			String alias = spec.fieldText("name");
			String[] segments = importPath.split("/");
			if (alias == null) {
				alias = segments[segments.length - 1];
			}
			if (alias.equals("_") || alias.equals(".")) {
				continue;
			}
			// The import names the package by its module path; in the repository it is a folder, so any tail of it may
			// be the folder (github.com/acme/shop/internal/repository is internal/repository)
			single.put(alias, tails(List.of(Code.dotted(importPath).split("\\.")), 1));
		}
		return new Imports(single, List.of());
	}

	/** The types a declaration mentions: "OwnerRepository", and "repo.OwnerRepository" for a package's type. */
	private static List<String> typeRefs(Ast declaration) {
		List<String> refs = new ArrayList<>();
		int skipUntil = -1;
		for (Ast node : declaration.find("type_identifier", "qualified_type")) {
			if (node.startByte() < skipUntil) {
				continue; // the name inside a qualified type
			}
			if (node.type().equals("qualified_type")) {
				skipUntil = node.endByte();
			}
			refs.add(node.text());
		}
		return refs;
	}

	private MethodInfo interfaceMethod(String typeFqn, Ast element, String path) {
		List<String> parameters = new ArrayList<>();
		Ast list = element.field("parameters");
		if (list != null) {
			for (Ast parameter : list.named("parameter_declaration")) {
				int names = parameter.named("identifier").size();
				for (int i = 0; i < Math.max(1, names); i++) {
					parameters.add(rawOrUnknown(parameter.field("type")));
				}
			}
		}
		return new MethodInfo(typeFqn, element.fieldText("name"), parameters, returnType(element.field("result")),
				false, path, element.startLine(), element.endLine(), List.of());
	}

	private MethodInfo method(Func func, String pkg, String path, List<FieldInfo> fields) {
		Ast node = func.node();
		Scope scope = new Scope();
		List<String> parameters = new ArrayList<>();
		if (func.receiver() != null) {
			Ast receiver = func.receiver().firstNamed("parameter_declaration");
			Ast name = receiver == null ? null : receiver.firstNamed("identifier");
			scope.selfName = name == null ? null : name.text();
		}
		Ast list = node.field("parameters");
		if (list != null) {
			for (Ast parameter : list.named("parameter_declaration", "variadic_parameter_declaration")) {
				String raw = simpleType(parameter.field("type") == null ? null : parameter.field("type").text());
				List<Ast> names = parameter.named("identifier");
				for (Ast name : names) {
					scope.bind(name.text(), raw);
					parameters.add(raw == null ? "?" : raw);
				}
				if (names.isEmpty()) {
					parameters.add(raw == null ? "?" : raw);
				}
			}
		}
		Ast body = node.field("body");
		List<RawCall> calls = new ArrayList<>();
		if (body != null) {
			bindLocals(body, scope);
			for (Ast call : body.find("call_expression")) {
				RawCall raw = rawCall(call, scope);
				if (raw != null && !(raw.receiver() instanceof Self && BUILTINS.contains(raw.name()))) {
					calls.add(raw);
				}
			}
		}
		return new MethodInfo(func.typeFqn(), func.name(), parameters, returnType(node.field("result")),
				func.isStatic(), path, node.startLine(), node.endLine(), calls);
	}

	private static String rawOrUnknown(Ast type) {
		String raw = type == null ? null : simpleType(type.text());
		return raw == null ? "?" : raw;
	}

	/** The first value a function returns, as a type name; null for none, or for one that is no named type. */
	private static String returnType(Ast result) {
		if (result == null) {
			return null;
		}
		if (result.type().equals("parameter_list")) {
			Ast first = result.firstNamed("parameter_declaration");
			return first == null || first.field("type") == null ? null : simpleType(first.field("type").text());
		}
		return simpleType(result.text());
	}

	/** Locals whose type shows: {@code x := Owner{}}, {@code x := &Owner{}}, {@code x := NewOwner()}, {@code var x Owner}. */
	private void bindLocals(Ast body, Scope scope) {
		for (Ast declaration : body.find("short_var_declaration", "var_spec")) {
			if (declaration.type().equals("var_spec")) {
				List<Ast> names = declaration.named("identifier");
				Ast type = declaration.field("type");
				if (type != null) {
					names.forEach(n -> scope.bind(n.text(), simpleType(type.text())));
				}
				continue;
			}
			Ast left = declaration.field("left");
			Ast right = declaration.field("right");
			if (left == null || right == null) {
				continue;
			}
			List<Ast> names = left.named();
			List<Ast> values = right.named();
			// "x, err := f()": the first name takes the first value
			int bound = values.size() == 1 ? 1 : Math.min(names.size(), values.size());
			for (int i = 0; i < bound; i++) {
				bindValue(scope, names.get(i).text(), values.get(i));
			}
		}
	}

	private void bindValue(Scope scope, String name, Ast value) {
		Ast inner = value.type().equals("unary_expression") && value.field("operand") != null ? value.field("operand")
				: value;
		if (inner.type().equals("composite_literal") && inner.field("type") != null) {
			scope.bind(name, simpleType(inner.field("type").text()));
		}
		else if (inner.type().equals("call_expression")) {
			scope.bindResult(name, rawCall(inner, scope));
		}
	}

	private RawCall rawCall(Ast call, Scope scope) {
		Ast function = call.field("function");
		if (function == null) {
			return null;
		}
		int arguments = arguments(call.field("arguments"), true);
		if (function.type().equals("identifier")) {
			return new RawCall(new Self(), function.text(), arguments, call.startLine());
		}
		if (function.type().equals("selector_expression") && function.field("operand") != null) {
			return new RawCall(receiver(function.field("operand"), scope), function.fieldText("field"), arguments,
					call.startLine());
		}
		return null;
	}

	private Receiver receiver(Ast expression, Scope scope) {
		return switch (expression.type()) {
			case "identifier" -> {
				if (expression.text().equals(scope.selfName)) {
					yield new Self();
				}
				Receiver known = scope.variables.get(expression.text());
				yield known != null ? known : new Name(expression.text());
			}
			case "selector_expression" -> {
				Ast operand = expression.field("operand");
				// A field of the receiver: s.repo
				yield operand != null && operand.type().equals("identifier") && operand.text().equals(scope.selfName)
						? new Name(expression.fieldText("field")) : new Unknown();
			}
			case "call_expression" -> {
				RawCall raw = rawCall(expression, scope);
				yield raw == null ? new Unknown() : new Result(raw);
			}
			case "parenthesized_expression", "unary_expression" -> {
				Ast inner = expression.field("operand") != null ? expression.field("operand")
						: expression.named().isEmpty() ? null : expression.named().get(0);
				yield inner == null ? new Unknown() : receiver(inner, scope);
			}
			case "composite_literal" -> {
				String raw = expression.field("type") == null ? null : simpleType(expression.field("type").text());
				yield raw == null ? new Unknown() : new TypeName(raw);
			}
			default -> new Unknown();
		};
	}

}
