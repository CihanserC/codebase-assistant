package dev.codebase.assistant.syntax;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
import dev.codebase.assistant.syntax.Reading.Member;
import org.treesitter.TSLanguage;
import org.treesitter.TreeSitterRust;

/**
 * Rust. A file is a module, named after its path below {@code src} ("src/service/owner.rs" is {@code service.owner},
 * a {@code mod.rs} stands for its folder); the types of a module are named after it, and {@code use} paths are read
 * relative to the crate ({@code crate::}, {@code self::}, {@code super::}). An {@code impl} block gives its methods
 * to the type, {@code impl Trait for Type} makes the type implement the trait, and a trait's supertraits are its
 * "extends". The functions of a file form one "module" node.
 */
final class RustReader extends ReaderBase {

	private static TSLanguage grammar;

	/** Types that hold one value: a call on the field is a call on what it holds. */
	private static final Pattern WRAPPER = Pattern
		.compile("^(?:Option|Box|Arc|Rc|RefCell|Mutex|RwLock|Cell|Result)\\s*<(.*)>$", Pattern.DOTALL);

	@Override
	public String label() {
		return "rust";
	}

	@Override
	public boolean supports(String path) {
		return path.endsWith(".rs");
	}

	@Override
	public synchronized TSLanguage grammar() {
		if (grammar == null) {
			grammar = new TreeSitterRust();
		}
		return grammar;
	}

	/** Where a file sits in its crate. */
	private record Location(String crate, String module) {

		String fqn(String name) {
			return module.isEmpty() ? name : module + "." + name;
		}

		/** "crate" for the root of a crate with no folder name to call it by. */
		String moduleFqn() {
			return module.isEmpty() ? (crate.isEmpty() ? "crate" : crate) : module;
		}

	}

	static Location locate(String path) {
		String[] segments = path.replaceAll("\\.rs$", "").split("/");
		int src = -1;
		for (int i = 0; i < segments.length - 1; i++) {
			if (segments[i].equals("src")) {
				src = i;
			}
		}
		String crate = src <= 0 ? "" : String.join(".", List.of(segments).subList(0, src));
		List<String> rest = new ArrayList<>(List.of(segments).subList(src + 1, segments.length));
		String file = rest.get(rest.size() - 1);
		if (file.equals("mod") || rest.size() == 1 && (file.equals("lib") || file.equals("main"))) {
			rest.remove(rest.size() - 1);
		}
		String module = String.join(".", rest);
		return new Location(crate, crate.isEmpty() ? module : module.isEmpty() ? crate : crate + "." + module);
	}

	/** A type declaration, and the impl blocks of the file that give it methods. */
	private record Declared(String name, String kind, Ast node, List<String> supertraits) {
	}

	@Override
	public Reading read(String path, Ast root) {
		Location location = locate(path);
		Imports imports = imports(root, location);
		List<Declared> declared = new ArrayList<>();
		List<Ast> impls = new ArrayList<>();
		List<Ast> functions = new ArrayList<>();
		for (Ast item : root.named()) {
			switch (item.type()) {
				case "struct_item", "enum_item", "union_item" -> declared.add(new Declared(item.fieldText("name"),
						item.type().equals("enum_item") ? "enum" : "class", item, List.of()));
				case "trait_item" -> declared.add(new Declared(item.fieldText("name"), "interface", item,
						bounds(item.field("bounds"))));
				case "impl_item" -> impls.add(item);
				case "function_item" -> functions.add(item);
				default -> {
				}
			}
		}

		Map<String, List<Ast>> implsOf = new LinkedHashMap<>();
		Map<String, List<String>> traitsOf = new HashMap<>();
		for (Ast impl : impls) {
			String target = implTarget(impl);
			if (target == null) {
				continue;
			}
			implsOf.computeIfAbsent(target, key -> new ArrayList<>()).add(impl);
			String trait = impl.field("trait") == null ? null : simpleType(impl.field("trait").text());
			if (trait != null) {
				traitsOf.computeIfAbsent(target, key -> new ArrayList<>()).add(trait);
			}
		}

		List<TypeInfo> types = new ArrayList<>();
		List<FieldInfo> fields = new ArrayList<>();
		List<MethodInfo> infos = new ArrayList<>();
		List<Block> blocks = new ArrayList<>();
		List<String> enclosing = List.of(location.moduleFqn());
		String packageName = location.module();

		for (Declared type : declared) {
			String fqn = location.fqn(type.name());
			Ast item = type.node();
			Ast body = item.field("body");
			if (item.type().equals("struct_item") && body != null) {
				for (Ast field : body.find("field_declaration")) {
					String raw = rustType(field.field("type"));
					if (raw != null && field.field("name") != null) {
						fields.add(new FieldInfo(fqn, field.fieldText("name"), raw));
					}
				}
			}
			List<Ast> own = implsOf.getOrDefault(type.name(), List.of());
			List<String> refs = typeRefs(item);
			int methods = 0;
			for (Ast impl : own) {
				refs.addAll(typeRefs(impl));
				Ast block = impl.field("body");
				methods += block == null ? 0 : block.named("function_item").size();
			}
			if (type.kind().equals("interface")) {
				Ast block = body;
				methods += block == null ? 0 : block.named("function_item", "function_signature_item").size();
			}
			Map<String, Integer> uses = count(refs, Set.of(type.name(), "Self"));
			type.supertraits().forEach(uses::remove);
			traitsOf.getOrDefault(type.name(), List.of()).forEach(uses::remove);
			types.add(type(fqn, type.name(), packageName, type.kind(), path, item, methods, type.supertraits(),
					traitsOf.getOrDefault(type.name(), List.of()), uses, enclosing, imports));
			blocks.add(new Block(type.name(), item.startLine(), item.endLine(), traitMembers(type)));
			if (type.kind().equals("interface") && body != null) {
				for (Ast function : body.named("function_item", "function_signature_item")) {
					infos.add(method(fqn, function, type.name(), location, imports, path));
				}
			}
		}

		for (Ast impl : impls) {
			String target = implTarget(impl);
			Ast body = impl.field("body");
			if (target == null || body == null) {
				continue;
			}
			List<Member> members = new ArrayList<>();
			for (Ast function : body.named("function_item")) {
				infos.add(method(location.fqn(target), function, target, location, imports, path));
				members.add(new Member(function.fieldText("name"), function.startLine(), function.endLine()));
			}
			String trait = impl.field("trait") == null ? null : simpleType(impl.field("trait").text());
			blocks.add(new Block(trait == null ? "impl " + target : "impl " + last(trait) + " for " + target,
					impl.startLine(), impl.endLine(), members));
		}

		if (!functions.isEmpty()) {
			List<String> refs = new ArrayList<>();
			functions.forEach(function -> refs.addAll(typeRefs(function)));
			String module = location.moduleFqn();
			types.add(new TypeInfo(module, last(module), location.module(), "module", path,
					functions.get(0).startLine(), root.endLine(), functions.size(), List.of(), List.of(),
					count(refs, Set.of("Self")), List.of(), imports));
		}
		for (Ast function : functions) {
			infos.add(method(location.moduleFqn(), function, null, location, imports, path));
			blocks.add(new Block(function.fieldText("name"), function.startLine(), function.endLine(), List.of()));
		}
		blocks.sort((a, b) -> Integer.compare(a.startLine(), b.startLine()));
		return new Reading(types, new FileCalls(infos, fields), blocks);
	}

	private static String packageParent(String module) {
		int dot = module.lastIndexOf('.');
		return dot < 0 ? "" : module.substring(0, dot);
	}

	private static List<Member> traitMembers(Declared type) {
		Ast body = type.node().field("body");
		if (!type.kind().equals("interface") || body == null) {
			return List.of();
		}
		return body.named("function_item").stream()
			.map(f -> new Member(f.fieldText("name"), f.startLine(), f.endLine()))
			.toList();
	}

	/** The type an impl block is for, without its type parameters: "Repo<T>" is "Repo". */
	private static String implTarget(Ast impl) {
		String raw = impl.field("type") == null ? null : simpleType(impl.field("type").text());
		return raw == null ? null : last(raw);
	}

	/** The supertraits of a trait: {@code trait A: B + C}. */
	private static List<String> bounds(Ast bounds) {
		List<String> result = new ArrayList<>();
		if (bounds != null) {
			for (Ast bound : bounds.named()) {
				String raw = simpleType(bound.text());
				if (raw != null) {
					result.add(raw);
				}
			}
		}
		return result;
	}

	// --- imports ---

	private static Imports imports(Ast root, Location location) {
		Map<String, String> single = new LinkedHashMap<>();
		List<String> wildcards = new ArrayList<>();
		for (Ast use : root.named("use_declaration")) {
			Ast argument = use.field("argument");
			if (argument != null) {
				bind(argument, List.of(), location, single, wildcards);
			}
		}
		return new Imports(single, wildcards);
	}

	private static void bind(Ast node, List<String> prefix, Location location, Map<String, String> single,
			List<String> wildcards) {
		switch (node.type()) {
			case "scoped_use_list" -> {
				List<String> path = join(prefix, node.field("path"));
				Ast list = node.field("list");
				if (list != null) {
					list.named().forEach(child -> bind(child, path, location, single, wildcards));
				}
			}
			case "use_list" -> node.named().forEach(child -> bind(child, prefix, location, single, wildcards));
			case "scoped_identifier", "identifier" -> {
				List<String> path = join(prefix, node);
				single.put(path.get(path.size() - 1), resolve(path, location));
			}
			case "self" -> {
				if (!prefix.isEmpty()) {
					single.put(prefix.get(prefix.size() - 1), resolve(prefix, location));
				}
			}
			case "use_as_clause" -> {
				List<String> path = join(prefix, node.field("path"));
				String alias = node.fieldText("alias");
				if (alias != null) {
					single.put(alias, resolve(path, location));
				}
			}
			case "use_wildcard" -> {
				Ast path = node.firstNamed("scoped_identifier", "identifier", "crate", "self", "super");
				wildcards.add(resolve(join(prefix, path), location));
			}
			default -> {
			}
		}
	}

	private static List<String> join(List<String> prefix, Ast path) {
		List<String> segments = new ArrayList<>(prefix);
		if (path != null) {
			for (String segment : path.text().split("::")) {
				if (!segment.isBlank()) {
					segments.add(segment.strip());
				}
			}
		}
		return segments;
	}

	/**
	 * A {@code use} path as the name it has in the repository: {@code crate::}, {@code self::} and {@code super::}
	 * are relative to this file's crate and module; any other path is another crate's (or the standard library's), of
	 * which only the tails that could be a folder of this repository are kept.
	 */
	private static String resolve(List<String> path, Location location) {
		if (path.isEmpty()) {
			return location.module();
		}
		String first = path.get(0);
		List<String> rest = path.subList(1, path.size());
		switch (first) {
			case "crate" -> {
				return qualify(location.crate(), rest);
			}
			case "self" -> {
				return qualify(location.module(), rest);
			}
			case "super" -> {
				String module = location.module();
				List<String> remaining = new ArrayList<>(path);
				while (!remaining.isEmpty() && remaining.get(0).equals("super")) {
					module = packageParent(module);
					remaining.remove(0);
				}
				return qualify(module, remaining);
			}
			default -> {
				return tails(path, 2).isEmpty() ? String.join(".", path) : tails(path, 2);
			}
		}
	}

	private static String qualify(String base, List<String> rest) {
		String tail = String.join(".", rest);
		return base.isEmpty() ? tail : tail.isEmpty() ? base : base + "." + tail;
	}

	// --- types ---

	/** A type as something a variable can be of: references, smart pointers and Option are looked through. */
	static String rustType(Ast node) {
		if (node == null) {
			return null;
		}
		String text = node.text().strip().replaceAll("&\\s*(?:'\\w+\\s+)?(?:mut\\s+)?", "").replaceAll("^dyn\\s+", "");
		for (int depth = 0; depth < 4; depth++) {
			Matcher wrapper = WRAPPER.matcher(text);
			if (!wrapper.matches()) {
				break;
			}
			text = firstArgument(wrapper.group(1)).strip().replaceAll("&\\s*(?:'\\w+\\s+)?(?:mut\\s+)?", "");
		}
		return simpleType(text);
	}

	private static String firstArgument(String arguments) {
		int depth = 0;
		for (int i = 0; i < arguments.length(); i++) {
			char c = arguments.charAt(i);
			if (c == '<' || c == '(') {
				depth++;
			}
			else if (c == '>' || c == ')') {
				depth--;
			}
			else if (c == ',' && depth == 0) {
				return arguments.substring(0, i);
			}
		}
		return arguments;
	}

	/** The types a declaration mentions, including the path in {@code Type::new()}. */
	private static List<String> typeRefs(Ast declaration) {
		List<String> refs = new ArrayList<>();
		int skipUntil = -1;
		for (Ast node : declaration.find("type_identifier", "scoped_type_identifier", "scoped_identifier")) {
			if (node.startByte() < skipUntil) {
				continue;
			}
			switch (node.type()) {
				case "scoped_type_identifier" -> {
					skipUntil = node.endByte();
					String name = simpleType(node.text());
					if (name != null) {
						refs.add(withoutCratePrefix(name));
					}
				}
				case "type_identifier" -> refs.add(node.text());
				default -> {
					// "OwnerRepository::new" or "crate::repository::OwnerRepository::new": the path names a type
					// when its last segment is capitalized
					Ast path = node.field("path");
					String name = path == null ? null : simpleType(path.text());
					if (name != null && Character.isUpperCase(last(name).charAt(0))) {
						refs.add(withoutCratePrefix(name));
					}
				}
			}
		}
		return refs;
	}

	private static String withoutCratePrefix(String name) {
		return name.replaceFirst("^(?:crate|self|super)\\.", "");
	}

	// --- methods and calls ---

	private MethodInfo method(String typeFqn, Ast function, String typeName, Location location, Imports imports,
			String path) {
		Scope scope = new Scope();
		List<String> parameters = new ArrayList<>();
		boolean hasSelf = false;
		Ast list = function.field("parameters");
		if (list != null) {
			for (Ast parameter : list.named()) {
				if (parameter.type().equals("self_parameter")) {
					hasSelf = true;
				}
				else if (parameter.type().equals("parameter")) {
					Ast pattern = parameter.field("pattern");
					String raw = rustType(parameter.field("type"));
					if (pattern != null) {
						scope.bind(pattern.text().replaceFirst("^mut\\s+", ""), raw);
					}
					parameters.add(raw == null ? "?" : raw);
				}
			}
		}
		Ast body = function.field("body");
		List<RawCall> calls = new ArrayList<>();
		if (body != null) {
			bindLocals(body, scope, location);
			for (Ast call : body.find("call_expression")) {
				RawCall raw = rawCall(call, scope, location);
				if (raw != null) {
					calls.add(raw);
				}
			}
		}
		String returned = rustType(function.field("return_type"));
		if (returned != null && typeName != null && returned.equals("Self")) {
			returned = typeName;
		}
		return new MethodInfo(typeFqn, function.fieldText("name"), parameters, returned, !hasSelf, path,
				function.startLine(), function.endLine(), calls);
	}

	private void bindLocals(Ast body, Scope scope, Location location) {
		for (Ast let : body.find("let_declaration")) {
			Ast pattern = let.field("pattern");
			if (pattern == null) {
				continue;
			}
			String name = pattern.text().replaceFirst("^mut\\s+", "");
			if (!name.matches("[A-Za-z_]\\w*")) {
				continue;
			}
			Ast type = let.field("type");
			if (type != null) {
				scope.bind(name, rustType(type));
				continue;
			}
			Ast value = unwrap(let.field("value"));
			if (value == null) {
				continue;
			}
			if (value.type().equals("struct_expression") && value.field("name") != null) {
				scope.bind(name, simpleType(value.field("name").text()));
			}
			else if (value.type().equals("call_expression")) {
				scope.bindResult(name, rawCall(value, scope, location));
			}
		}
	}

	/** The expression without the {@code ?}, {@code .await} and parentheses around it. */
	private static Ast unwrap(Ast expression) {
		Ast current = expression;
		while (current != null && Set.of("try_expression", "await_expression", "parenthesized_expression",
				"reference_expression").contains(current.type())) {
			current = current.named().isEmpty() ? null : current.named().get(0);
		}
		return current;
	}

	private RawCall rawCall(Ast call, Scope scope, Location location) {
		Ast function = call.field("function");
		if (function != null && function.type().equals("generic_function")) {
			function = function.field("function");
		}
		if (function == null) {
			return null;
		}
		int arguments = arguments(call.field("arguments"), true);
		int line = call.startLine();
		switch (function.type()) {
			case "identifier" -> {
				return new RawCall(new Self(), function.text(), arguments, line);
			}
			case "field_expression" -> {
				Ast value = function.field("value");
				return value == null ? null
						: new RawCall(receiver(value, scope, location), function.fieldText("field"), arguments, line);
			}
			case "scoped_identifier" -> {
				String path = function.field("path") == null ? "" : function.field("path").text();
				String name = function.fieldText("name");
				if (path.equals("Self")) {
					return new RawCall(new Self(), name, arguments, line);
				}
				String raw = simpleType(path);
				if (raw == null) {
					return null;
				}
				// A type (Owner::new) or a module (service::create): both are looked up as names of the repository
				List<String> segments = List.of(raw.split("\\."));
				boolean absolute = Set.of("crate", "self", "super").contains(segments.get(0));
				return new RawCall(new TypeName(absolute ? resolve(segments, location) : raw), name, arguments, line);
			}
			default -> {
				return null;
			}
		}
	}

	private Receiver receiver(Ast expression, Scope scope, Location location) {
		return switch (expression.type()) {
			case "self" -> new Self();
			case "identifier" -> {
				Receiver known = scope.variables.get(expression.text());
				yield known != null ? known : new Name(expression.text());
			}
			case "field_expression" -> {
				Ast value = expression.field("value");
				yield value != null && value.type().equals("self") ? new Name(expression.fieldText("field"))
						: new Unknown();
			}
			case "call_expression" -> {
				RawCall raw = rawCall(expression, scope, location);
				yield raw == null ? new Unknown() : new Result(raw);
			}
			case "try_expression", "await_expression", "parenthesized_expression", "reference_expression" -> {
				Ast inner = unwrap(expression);
				yield inner == null ? new Unknown() : receiver(inner, scope, location);
			}
			case "struct_expression" -> {
				String raw = expression.field("name") == null ? null : simpleType(expression.field("name").text());
				yield raw == null ? new Unknown() : new TypeName(raw);
			}
			default -> new Unknown();
		};
	}

}
