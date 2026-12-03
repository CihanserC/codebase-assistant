package dev.codebase.assistant.syntax;

import java.util.ArrayList;
import java.util.LinkedHashMap;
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
import org.treesitter.TreeSitterPhp;

/**
 * PHP. Types are named after their namespace ({@code App\Service\OwnerService} is {@code App.Service.OwnerService}),
 * which is also how {@code use} statements name them, so references resolve the way PHP resolves them. The traits a
 * class uses count as its supertypes, since their methods become its own. Calls to plain functions are only kept
 * for functions the same file declares: PHP's own functions (count, array_map) are no part of the code.
 */
final class PhpReader extends ReaderBase {

	private static TSLanguage grammar;

	@Override
	public String label() {
		return "php";
	}

	@Override
	public boolean supports(String path) {
		return path.endsWith(".php");
	}

	@Override
	public synchronized TSLanguage grammar() {
		if (grammar == null) {
			grammar = new TreeSitterPhp();
		}
		return grammar;
	}

	@Override
	public Reading read(String path, Ast root) {
		List<Ast> items = new ArrayList<>(root.named());
		String namespace = "";
		for (Ast item : root.named("namespace_definition")) {
			namespace = dotted(item.fieldText("name"));
			// "namespace App { ... }" holds its declarations in a block
			Ast body = item.field("body");
			if (body != null) {
				items.addAll(body.named());
			}
		}
		Imports imports = imports(items);
		List<Ast> functions = items.stream().filter(i -> i.type().equals("function_definition")).toList();
		Set<String> functionNames = new java.util.HashSet<>();
		functions.forEach(f -> functionNames.add(f.fieldText("name")));

		List<TypeInfo> types = new ArrayList<>();
		List<FieldInfo> fields = new ArrayList<>();
		List<MethodInfo> infos = new ArrayList<>();
		List<Block> blocks = new ArrayList<>();
		for (Ast item : items) {
			String kind = switch (item.type()) {
				case "class_declaration" -> "class";
				case "interface_declaration" -> "interface";
				case "trait_declaration" -> "class";
				case "enum_declaration" -> "enum";
				default -> null;
			};
			String name = item.fieldText("name");
			if (kind == null || name == null) {
				continue;
			}
			String fqn = namespace.isEmpty() ? name : namespace + "." + name;
			Ast body = item.field("body");
			List<String> extendsNames = new ArrayList<>();
			List<String> implementsNames = new ArrayList<>();
			for (Ast clause : item.named("base_clause")) {
				names(clause).forEach(extendsNames::add);
			}
			for (Ast clause : item.named("class_interface_clause")) {
				names(clause).forEach(implementsNames::add);
			}
			List<Ast> methods = body == null ? List.of() : body.named("method_declaration");
			if (body != null) {
				for (Ast use : body.named("use_declaration")) {
					names(use).forEach(implementsNames::add);
				}
				for (Ast property : body.named("property_declaration")) {
					String raw = phpType(property.field("type"));
					for (Ast element : property.named("property_element")) {
						if (raw != null && element.field("name") != null) {
							fields.add(new FieldInfo(fqn, variable(element.fieldText("name")), raw));
						}
					}
				}
			}
			for (Ast method : methods) {
				infos.add(method(fqn, name, method, fields, functionNames, path));
			}
			List<String> refs = typeRefs(item);
			Map<String, Integer> uses = count(refs, Set.of(name));
			extendsNames.forEach(uses::remove);
			implementsNames.forEach(uses::remove);
			types.add(type(fqn, name, namespace, kind, path, item, methods.size(), extendsNames, implementsNames, uses,
					List.of(), imports));
			blocks.add(new Block(name, item.startLine(), item.endLine(), methods.stream()
				.map(m -> new Member(m.fieldText("name"), m.startLine(), m.endLine()))
				.toList()));
		}

		if (!functions.isEmpty()) {
			String module = Code.dottedPath(path);
			List<String> refs = new ArrayList<>();
			functions.forEach(f -> refs.addAll(typeRefs(f)));
			types.add(new TypeInfo(module, Code.lastSegment(module), namespace, "module", path,
					functions.get(0).startLine(), root.endLine(), functions.size(), List.of(), List.of(),
					count(refs, Set.of()), List.of(), imports));
			for (Ast function : functions) {
				infos.add(method(module, null, function, fields, functionNames, path));
				blocks.add(new Block(function.fieldText("name"), function.startLine(), function.endLine(), List.of()));
			}
		}
		blocks.sort((a, b) -> Integer.compare(a.startLine(), b.startLine()));
		return new Reading(types, new FileCalls(infos, fields), blocks);
	}

	private static String dotted(String name) {
		return name == null ? "" : name.replace('\\', '.').replaceAll("^\\.+|\\.+$", "");
	}

	/** "$repo" -> "repo" */
	private static String variable(String text) {
		return text == null ? null : text.replaceFirst("^\\$", "");
	}

	private static Imports imports(List<Ast> items) {
		Map<String, String> single = new LinkedHashMap<>();
		for (Ast declaration : items) {
			if (!declaration.type().equals("namespace_use_declaration")) {
				continue;
			}
			for (Ast clause : declaration.named("namespace_use_clause")) {
				Ast target = clause.firstNamed("qualified_name", "name");
				if (target == null) {
					continue;
				}
				String full = dotted(target.text());
				String alias = clause.fieldText("alias");
				single.put(alias != null ? alias : last(full), full);
			}
		}
		return new Imports(single, List.of());
	}

	/** The class names a clause lists: {@code extends Base}, {@code implements A, B}, {@code use SomeTrait}. */
	private static List<String> names(Ast clause) {
		List<String> names = new ArrayList<>();
		for (Ast name : clause.named("name", "qualified_name")) {
			String raw = simpleType(dotted(name.text()));
			if (raw != null) {
				names.add(raw);
			}
		}
		return names;
	}

	/** A type as something a variable can be of; null for the types PHP has itself (int, array, ...) and unions. */
	private static String phpType(Ast type) {
		if (type == null || !Set.of("named_type", "optional_type").contains(type.type())) {
			return null;
		}
		String raw = simpleType(dotted(type.text().replaceFirst("^\\?", "")));
		return raw == null || Character.isLowerCase(raw.charAt(0)) && raw.indexOf('.') < 0 ? null : raw;
	}

	/** The classes a declaration mentions: in types, {@code new}, static calls and constants. */
	private static List<String> typeRefs(Ast declaration) {
		List<String> refs = new ArrayList<>();
		for (Ast node : declaration.find("named_type", "object_creation_expression", "scoped_call_expression",
				"scoped_property_access_expression", "class_constant_access_expression", "base_clause",
				"class_interface_clause")) {
			switch (node.type()) {
				case "named_type", "base_clause", "class_interface_clause" -> {
					if (node.type().equals("named_type")) {
						String raw = phpType(node);
						if (raw != null) {
							refs.add(raw);
						}
					}
					else {
						refs.addAll(names(node));
					}
				}
				case "object_creation_expression" -> addName(refs, node.firstNamed("name", "qualified_name"));
				default -> {
					Ast scope = node.field("scope") != null ? node.field("scope") : node.firstNamed("name", "qualified_name");
					addName(refs, scope);
				}
			}
		}
		return refs;
	}

	private static void addName(List<String> refs, Ast name) {
		if (name != null && Set.of("name", "qualified_name").contains(name.type())) {
			String raw = simpleType(dotted(name.text()));
			if (raw != null) {
				refs.add(raw);
			}
		}
	}

	// --- methods and calls ---

	private MethodInfo method(String typeFqn, String typeName, Ast node, List<FieldInfo> fields,
			Set<String> functionNames, String path) {
		Scope scope = new Scope();
		scope.selfName = "this";
		List<String> parameters = new ArrayList<>();
		Ast list = node.field("parameters");
		if (list != null) {
			for (Ast parameter : list.named("simple_parameter", "variadic_parameter", "property_promotion_parameter")) {
				String raw = phpType(parameter.field("type"));
				String name = variable(parameter.fieldText("name"));
				scope.bind(name, raw);
				parameters.add(raw == null ? "?" : raw);
				if (parameter.type().equals("property_promotion_parameter") && raw != null && name != null) {
					fields.add(new FieldInfo(typeFqn, name, raw));
				}
			}
		}
		Ast body = node.field("body");
		List<RawCall> calls = new ArrayList<>();
		if (body != null) {
			bindLocals(body, scope, typeFqn, fields);
			for (Ast call : body.find("member_call_expression", "nullsafe_member_call_expression",
					"scoped_call_expression", "function_call_expression", "object_creation_expression")) {
				RawCall raw = rawCall(call, scope, functionNames);
				if (raw != null) {
					calls.add(raw);
				}
			}
		}
		String name = node.fieldText("name");
		boolean constructor = "__construct".equals(name);
		String returned = null;
		Ast returnType = node.field("return_type");
		if (returnType != null && !constructor) {
			returned = phpType(returnType);
			if (typeName != null && returnType.text().replaceFirst("^\\?", "").matches("self|static")) {
				returned = typeName;
			}
		}
		boolean isStatic = node.named("static_modifier").size() > 0 || typeName == null;
		return new MethodInfo(typeFqn, constructor ? JavaCallExtractor.CONSTRUCTOR : name, parameters, returned,
				isStatic, path, node.startLine(), node.endLine(), calls);
	}

	/** Locals built with {@code new} or a call, and the fields that take a typed parameter or a new object. */
	private void bindLocals(Ast body, Scope scope, String typeFqn, List<FieldInfo> fields) {
		for (Ast assignment : body.find("assignment_expression")) {
			Ast left = assignment.field("left");
			Ast right = assignment.field("right");
			if (left == null || right == null) {
				continue;
			}
			if (left.type().equals("variable_name")) {
				String name = variable(left.text());
				if (right.type().equals("object_creation_expression")) {
					Ast type = right.firstNamed("name", "qualified_name");
					scope.bind(name, type == null ? null : simpleType(dotted(type.text())));
				}
				else if (Set.of("member_call_expression", "scoped_call_expression", "function_call_expression")
					.contains(right.type())) {
					scope.bindResult(name, rawCall(right, scope, Set.of()));
				}
			}
			else if (left.type().equals("member_access_expression") && left.field("object") != null
					&& left.field("object").text().equals("$this") && left.field("name") != null) {
				// $this->repo = $repo; $this->repo = new OwnerRepository();
				String raw = null;
				if (right.type().equals("variable_name") && scope.variables.get(variable(right.text())) instanceof TypeName t) {
					raw = t.raw();
				}
				else if (right.type().equals("object_creation_expression") && right.firstNamed("name", "qualified_name") != null) {
					raw = simpleType(dotted(right.firstNamed("name", "qualified_name").text()));
				}
				if (raw != null) {
					fields.add(new FieldInfo(typeFqn, left.fieldText("name"), raw));
				}
			}
		}
	}

	private RawCall rawCall(Ast call, Scope scope, Set<String> functionNames) {
		int line = call.startLine();
		switch (call.type()) {
			case "member_call_expression", "nullsafe_member_call_expression" -> {
				Ast object = call.field("object");
				Ast name = call.field("name");
				if (object == null || name == null || !name.type().equals("name")) {
					return null;
				}
				return new RawCall(receiver(object, scope), name.text(), -1, line);
			}
			case "scoped_call_expression" -> {
				Ast name = call.field("name");
				Ast scopeNode = call.field("scope");
				if (name == null || scopeNode == null || !name.type().equals("name")) {
					return null;
				}
				return new RawCall(scopeReceiver(scopeNode), name.text(), -1, line);
			}
			case "function_call_expression" -> {
				Ast function = call.field("function");
				String name = function == null ? null : last(dotted(function.text()));
				return name != null && functionNames.contains(name) ? new RawCall(new Self(), name, -1, line) : null;
			}
			case "object_creation_expression" -> {
				Ast type = call.firstNamed("name", "qualified_name", "relative_scope");
				if (type == null) {
					return null;
				}
				return new RawCall(scopeReceiver(type), JavaCallExtractor.CONSTRUCTOR, -1, line);
			}
			default -> {
				return null;
			}
		}
	}

	/** {@code self::}, {@code static::}, {@code parent::} or a class name. */
	private static Receiver scopeReceiver(Ast scope) {
		String text = scope.text();
		if (text.equals("self") || text.equals("static")) {
			return new Self();
		}
		if (text.equals("parent")) {
			return new Super();
		}
		String raw = simpleType(dotted(text));
		return raw == null ? new Unknown() : new TypeName(raw);
	}

	private Receiver receiver(Ast expression, Scope scope) {
		return switch (expression.type()) {
			case "variable_name" -> {
				String name = variable(expression.text());
				if (name.equals("this")) {
					yield new Self();
				}
				Receiver known = scope.variables.get(name);
				yield known != null ? known : new Name(name);
			}
			case "member_access_expression" -> {
				Ast object = expression.field("object");
				yield object != null && object.text().equals("$this") && expression.field("name") != null
						? new Name(expression.fieldText("name")) : new Unknown();
			}
			case "member_call_expression", "nullsafe_member_call_expression", "scoped_call_expression",
					"function_call_expression" -> {
				RawCall raw = rawCall(expression, scope, Set.of());
				yield raw == null ? new Unknown() : new Result(raw);
			}
			case "parenthesized_expression" -> {
				Ast inner = expression.named().isEmpty() ? null : expression.named().get(0);
				yield inner == null ? new Unknown() : receiver(inner, scope);
			}
			case "object_creation_expression" -> {
				Ast type = expression.firstNamed("name", "qualified_name");
				String raw = type == null ? null : simpleType(dotted(type.text()));
				yield raw == null ? new Unknown() : new TypeName(raw);
			}
			default -> new Unknown();
		};
	}

}
