package dev.codebase.assistant.syntax;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.codebase.assistant.graph.Code;
import dev.codebase.assistant.graph.JavaCallExtractor;
import dev.codebase.assistant.graph.JavaCallExtractor.FieldInfo;
import dev.codebase.assistant.graph.JavaCallExtractor.FileCalls;
import dev.codebase.assistant.graph.JavaCallExtractor.MethodInfo;
import dev.codebase.assistant.graph.JavaCallExtractor.Name;
import dev.codebase.assistant.graph.JavaCallExtractor.RawCall;
import dev.codebase.assistant.graph.JavaCallExtractor.Receiver;
import dev.codebase.assistant.graph.JavaCallExtractor.Result;
import dev.codebase.assistant.graph.JavaCallExtractor.Self;
import dev.codebase.assistant.graph.JavaCallExtractor.Super;
import dev.codebase.assistant.graph.JavaCallExtractor.TypeName;
import dev.codebase.assistant.graph.JavaCallExtractor.Unknown;
import dev.codebase.assistant.graph.JavaGraphExtractor.Imports;
import dev.codebase.assistant.graph.JavaGraphExtractor.TypeInfo;
import dev.codebase.assistant.syntax.Reading.Block;
import dev.codebase.assistant.syntax.Reading.Member;
import org.treesitter.TSLanguage;
import org.treesitter.TreeSitterSwift;

/**
 * Swift. All files of a target see each other's types without imports, so the target is the package
 * ({@code Sources/Core/...} is {@code Core}; elsewhere the folder) and {@code import Core} makes its types visible.
 * An {@code extension} gives its methods to the extended type instead of being a node. The first type a class
 * inherits is taken as its superclass and the rest as protocols; for structs and enums all are protocols. The free
 * functions of a package form one "module" node, shared by its files.
 */
final class SwiftReader extends ReaderBase {

	private static TSLanguage grammar;

	private static final Set<String> TYPE_NODES = Set.of("class_declaration", "protocol_declaration");

	@Override
	public String label() {
		return "swift";
	}

	@Override
	public boolean supports(String path) {
		return path.endsWith(".swift");
	}

	@Override
	public synchronized TSLanguage grammar() {
		if (grammar == null) {
			grammar = new TreeSitterSwift();
		}
		return grammar;
	}

	/** What a read collects as it goes down the nesting. */
	private static final class Collected {

		final List<TypeInfo> types = new ArrayList<>();

		final List<FieldInfo> fields = new ArrayList<>();

		final List<MethodInfo> methods = new ArrayList<>();

		final List<Block> blocks = new ArrayList<>();

	}

	/** "Sources/Core/Models/Owner.swift" is in the package "Core"; any other folder is its own package. */
	static String packageOf(String path) {
		String[] segments = path.split("/");
		for (int i = 0; i < segments.length - 2; i++) {
			if (segments[i].equals("Sources") || segments[i].equals("Tests")) {
				return segments[i + 1];
			}
		}
		String directory = path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : "";
		String dotted = Code.dotted(directory);
		return dotted.isEmpty() ? "main" : dotted;
	}

	@Override
	public Reading read(String path, Ast root) {
		String pkg = packageOf(path);
		List<String> wildcards = new ArrayList<>();
		for (Ast declaration : root.named("import_declaration")) {
			String module = declaration.text().replaceFirst("^import\\s+(?:\\w+\\s+)?", "").strip();
			if (!module.isEmpty()) {
				wildcards.add(module.split("\\.")[0]);
			}
		}
		Imports imports = new Imports(Map.of(), wildcards);
		Collected out = new Collected();
		scan(root, pkg, List.of(pkg), pkg, imports, path, out);

		List<Ast> functions = root.named("function_declaration");
		if (!functions.isEmpty()) {
			List<String> refs = new ArrayList<>();
			functions.forEach(f -> refs.addAll(typeRefs(f)));
			out.types.add(new TypeInfo(pkg, Code.lastSegment(pkg), pkg, "module", path,
					functions.get(0).startLine(), root.endLine(), functions.size(), List.of(), List.of(),
					count(refs, Set.of()), List.of(), imports));
			for (Ast function : functions) {
				out.methods.add(method(pkg, function, path, true));
				out.blocks.add(new Block(function.fieldText("name"), function.startLine(), function.endLine(), List.of()));
			}
		}
		out.blocks.sort((a, b) -> Integer.compare(a.startLine(), b.startLine()));
		return new Reading(out.types, new FileCalls(out.methods, out.fields), out.blocks);
	}

	/**
	 * @param container the file, or the body of a type
	 * @param outer the fqn types declared here are nested in (the package at the top)
	 * @param enclosing the scopes around them, innermost first
	 */
	private void scan(Ast container, String outer, List<String> enclosing, String pkg, Imports imports, String path,
			Collected out) {
		for (Ast item : container.named()) {
			if (!TYPE_NODES.contains(item.type())) {
				continue;
			}
			boolean protocol = item.type().equals("protocol_declaration");
			String keyword = protocol ? "protocol" : keyword(item);
			boolean extension = keyword.equals("extension");
			Ast nameNode = item.field("name");
			String name = nameNode == null ? null : simpleType(nameNode.text());
			if (name == null) {
				continue;
			}
			name = last(name);
			String fqn = outer + "." + name;
			if (extension) {
				fqn = typeFqn(pkg, outer, name);
			}
			Ast body = item.field("body");
			List<Ast> members = body == null ? List.of() : body.named("function_declaration", "init_declaration",
					"protocol_function_declaration");
			List<String> inherited = new ArrayList<>();
			for (Ast specifier : item.named("inheritance_specifier")) {
				String raw = simpleType(specifier.text());
				if (raw != null) {
					inherited.add(raw);
				}
			}
			List<String> extendsNames = new ArrayList<>();
			List<String> implementsNames = new ArrayList<>();
			for (int i = 0; i < inherited.size(); i++) {
				// A class's first parent may be its superclass; a protocol's parents are all "extends"
				if (protocol || keyword.equals("class") && i == 0) {
					extendsNames.add(inherited.get(i));
				}
				else {
					implementsNames.add(inherited.get(i));
				}
			}

			if (body != null) {
				for (Ast property : body.named("property_declaration")) {
					FieldInfo field = field(fqn, property);
					if (field != null) {
						out.fields.add(field);
					}
				}
			}
			for (Ast member : members) {
				out.methods.add(method(fqn, member, path, false));
			}
			if (!extension) {
				List<String> inner = new ArrayList<>();
				inner.add(fqn);
				inner.addAll(enclosing);
				Map<String, Integer> uses = count(typeRefs(item), Set.of(name));
				inherited.forEach(uses::remove);
				out.types.add(type(fqn, name, pkg, protocol ? "interface" : keyword.equals("enum") ? "enum" : "class",
						path, item, members.size(), extendsNames, implementsNames, uses, enclosing, imports));
				if (body != null) {
					scan(body, fqn, inner, pkg, imports, path, out);
				}
			}
			else if (body != null) {
				scan(body, fqn, enclosing, pkg, imports, path, out);
			}
			String label = extension ? "extension " + name : name;
			out.blocks.add(new Block(label, item.startLine(), item.endLine(), members.stream()
				.map(m -> new Member(memberName(m), m.startLine(), m.endLine()))
				.toList()));
		}
	}

	/** The fqn of the type an extension extends: a nested type is written in full ("Owner.Address"). */
	private static String typeFqn(String pkg, String outer, String name) {
		return outer.equals(pkg) || outer.startsWith(pkg + ".") ? pkg + "." + name : outer + "." + name;
	}

	private static String keyword(Ast declaration) {
		for (Ast child : declaration.children()) {
			if (!child.isNamed()) {
				String text = child.text();
				if (Set.of("class", "struct", "enum", "extension", "actor").contains(text)) {
					return text.equals("actor") ? "class" : text;
				}
			}
		}
		return "class";
	}

	private static String memberName(Ast member) {
		return member.type().equals("init_declaration") ? "init" : member.fieldText("name");
	}

	private static String swiftType(Ast type) {
		if (type == null) {
			return null;
		}
		String text = type.text().replaceAll("[?!]+$", "");
		String raw = simpleType(text);
		return raw == null || raw.equals("Void") ? null : raw;
	}

	/** {@code let repo: OwnerRepository}, {@code var owners = OwnerStore()}. */
	private static FieldInfo field(String fqn, Ast property) {
		Ast pattern = property.field("name");
		Ast bound = pattern == null ? null : pattern.field("bound_identifier");
		if (bound == null) {
			return null;
		}
		String raw = null;
		Ast annotation = property.firstNamed("type_annotation");
		if (annotation != null && !annotation.named().isEmpty()) {
			raw = swiftType(annotation.named().get(annotation.named().size() - 1));
		}
		Ast value = property.field("value");
		if (raw == null && value != null && value.type().equals("call_expression")) {
			raw = constructed(value);
		}
		return raw == null ? null : new FieldInfo(fqn, bound.text(), raw);
	}

	/** The type of {@code Owner(...)}: a capitalized function name is an initializer. */
	private static String constructed(Ast call) {
		Ast callee = call.named().isEmpty() ? null : call.named().get(0);
		return callee != null && callee.type().equals("simple_identifier")
				&& Character.isUpperCase(callee.text().charAt(0)) ? callee.text() : null;
	}

	/** The types a declaration mentions, and the capitalized names that start a static call or a case. */
	private static List<String> typeRefs(Ast declaration) {
		List<String> refs = new ArrayList<>();
		for (Ast node : declaration.find("type_identifier", "simple_identifier")) {
			String text = node.text();
			if (node.type().equals("type_identifier") || Character.isUpperCase(text.charAt(0))) {
				refs.add(text);
			}
		}
		return refs;
	}

	// --- methods and calls ---

	private MethodInfo method(String typeFqn, Ast node, String path, boolean free) {
		Scope scope = new Scope();
		List<String> parameters = new ArrayList<>();
		for (Ast parameter : node.named("parameter")) {
			List<Ast> named = parameter.named();
			Ast type = null;
			List<String> names = new ArrayList<>();
			for (Ast child : named) {
				if (child.type().equals("simple_identifier")) {
					names.add(child.text());
				}
				else {
					type = child;
				}
			}
			String raw = swiftType(type);
			// "external internal: Type": the body knows the second
			if (!names.isEmpty()) {
				scope.bind(names.get(names.size() - 1), raw);
			}
			parameters.add(raw == null ? "?" : raw);
		}
		Ast body = node.field("body");
		List<RawCall> calls = new ArrayList<>();
		if (body != null) {
			bindLocals(body, scope);
			for (Ast call : body.find("call_expression")) {
				RawCall raw = rawCall(call, scope);
				if (raw != null) {
					calls.add(raw);
				}
			}
		}
		boolean init = node.type().equals("init_declaration");
		Ast returnType = node.field("return_type");
		boolean isStatic = free || node.find("modifiers").stream().anyMatch(m -> m.text().contains("static")
				|| m.text().contains("class "));
		return new MethodInfo(typeFqn, init ? JavaCallExtractor.CONSTRUCTOR : node.fieldText("name"), parameters,
				swiftType(returnType), isStatic, path, node.startLine(), node.endLine(), calls);
	}

	/** {@code let x = Owner()}, {@code let x: Owner = ...}, {@code let x = service.make()}. */
	private void bindLocals(Ast body, Scope scope) {
		for (Ast property : body.find("property_declaration")) {
			Ast pattern = property.field("name");
			Ast bound = pattern == null ? null : pattern.field("bound_identifier");
			if (bound == null) {
				continue;
			}
			Ast annotation = property.firstNamed("type_annotation");
			if (annotation != null && !annotation.named().isEmpty()) {
				scope.bind(bound.text(), swiftType(annotation.named().get(annotation.named().size() - 1)));
				continue;
			}
			Ast value = property.field("value");
			if (value != null && value.type().equals("call_expression")) {
				String constructed = constructed(value);
				if (constructed != null) {
					scope.bind(bound.text(), constructed);
				}
				else {
					scope.bindResult(bound.text(), rawCall(value, scope));
				}
			}
		}
	}

	private RawCall rawCall(Ast call, Scope scope) {
		Ast callee = call.named().isEmpty() ? null : call.named().get(0);
		if (callee == null) {
			return null;
		}
		int line = call.startLine();
		if (callee.type().equals("simple_identifier")) {
			String name = callee.text();
			return Character.isUpperCase(name.charAt(0))
					? new RawCall(new TypeName(name), JavaCallExtractor.CONSTRUCTOR, -1, line)
					: new RawCall(new Self(), name, -1, line);
		}
		if (callee.type().equals("navigation_expression")) {
			Ast target = callee.field("target");
			Ast suffix = callee.field("suffix");
			String name = suffix == null ? null : suffix.fieldText("suffix");
			if (target == null || name == null) {
				return null;
			}
			return new RawCall(receiver(target, scope), name, -1, line);
		}
		return null;
	}

	private Receiver receiver(Ast expression, Scope scope) {
		return switch (expression.type()) {
			case "self_expression" -> new Self();
			case "super_expression" -> new Super();
			case "simple_identifier" -> {
				Receiver known = scope.variables.get(expression.text());
				yield known != null ? known : new Name(expression.text());
			}
			case "navigation_expression" -> {
				Ast target = expression.field("target");
				Ast suffix = expression.field("suffix");
				// self.repo: a property of this type
				yield target != null && target.type().equals("self_expression") && suffix != null
						&& suffix.fieldText("suffix") != null ? new Name(suffix.fieldText("suffix")) : new Unknown();
			}
			case "call_expression" -> {
				RawCall raw = rawCall(expression, scope);
				yield raw == null ? new Unknown() : new Result(raw);
			}
			default -> new Unknown();
		};
	}

}
