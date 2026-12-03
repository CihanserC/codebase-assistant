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
import dev.codebase.assistant.graph.JavaCallExtractor.TypeName;
import dev.codebase.assistant.graph.JavaCallExtractor.Unknown;
import dev.codebase.assistant.graph.JavaGraphExtractor.TypeInfo;
import dev.codebase.assistant.syntax.Reading.Block;
import dev.codebase.assistant.syntax.Reading.Member;
import org.treesitter.TSLanguage;
import org.treesitter.TreeSitterRuby;

/**
 * Ruby. Classes and modules are named after the modules they are nested in ({@code Shop::Owner} is
 * {@code Shop.Owner}); a constant is looked up in the modules around it before the top level, which is what
 * {@code enclosing} expresses. A module that only holds other classes is a namespace, not a node. Ruby has no declared
 * types, so what a variable is comes from {@code Const.new} and from the class method it is assigned a call to:
 * {@code @repo = OwnerRepository.new} types the field {@code @repo}. A {@code mixin} (include, extend) is a supertype.
 */
final class RubyReader extends ReaderBase {

	private static TSLanguage grammar;

	/** Calls without a receiver that are the language's or a framework's own: no method of the code. */
	private static final Set<String> KEYWORDS = Set.of("puts", "print", "p", "pp", "raise", "require", "require_relative",
			"load", "include", "extend", "prepend", "attr_reader", "attr_writer", "attr_accessor", "private", "public",
			"protected", "module_function", "private_constant", "loop", "lambda", "proc", "block_given?", "format",
			"sprintf", "catch", "throw", "fail", "abort", "exit", "sleep", "rand", "srand", "binding");

	@Override
	public String label() {
		return "ruby";
	}

	@Override
	public boolean supports(String path) {
		return path.endsWith(".rb") || path.endsWith(".rake");
	}

	@Override
	public synchronized TSLanguage grammar() {
		if (grammar == null) {
			grammar = new TreeSitterRuby();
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

	@Override
	public Reading read(String path, Ast root) {
		Collected collected = new Collected();
		List<Ast> functions = new ArrayList<>();
		scan(root, List.of(), path, collected, functions);
		if (!functions.isEmpty()) {
			String module = Code.dottedPath(path);
			List<String> refs = new ArrayList<>();
			functions.forEach(f -> refs.addAll(constants(f)));
			collected.types.add(new TypeInfo(module, Code.lastSegment(module), "", "module", path,
					functions.get(0).startLine(), root.endLine(), functions.size(), List.of(), List.of(),
					count(refs, Set.of()), List.of(), NO_IMPORTS));
			for (Ast function : functions) {
				collected.methods.add(method(module, function, path, collected.fields));
				collected.blocks.add(new Block(function.fieldText("name"), function.startLine(), function.endLine(),
						List.of()));
			}
		}
		collected.blocks.sort((a, b) -> Integer.compare(a.startLine(), b.startLine()));
		return new Reading(collected.types, new FileCalls(collected.methods, collected.fields), collected.blocks);
	}

	/** The classes and modules directly inside a container, and the functions defined at the top of the file. */
	private void scan(Ast container, List<String> nesting, String path, Collected out, List<Ast> topLevel) {
		for (Ast item : children(container)) {
			if (item.type().equals("method") && nesting.isEmpty()) {
				topLevel.add(item);
			}
			if (!item.type().equals("class") && !item.type().equals("module")) {
				continue;
			}
			Ast nameNode = item.field("name");
			if (nameNode == null) {
				continue;
			}
			List<String> nested = new ArrayList<>(nesting);
			nested.addAll(List.of(simpleType(nameNode.text()) == null ? new String[0] : simpleType(nameNode.text()).split("\\.")));
			String name = last(String.join(".", nested));
			String fqn = String.join(".", nested);
			boolean isClass = item.type().equals("class");

			List<Ast> methods = new ArrayList<>();
			List<String> mixins = new ArrayList<>();
			boolean hasChildren = false;
			for (Ast member : children(item)) {
				switch (member.type()) {
					case "method", "singleton_method" -> methods.add(member);
					case "class", "module" -> hasChildren = true;
					case "call" -> {
						String method = member.fieldText("method");
						if (member.field("receiver") == null && Set.of("include", "extend", "prepend").contains(method)
								&& member.field("arguments") != null) {
							for (Ast argument : member.field("arguments").named("constant", "scope_resolution")) {
								String raw = simpleType(argument.text());
								if (raw != null) {
									mixins.add(raw);
								}
							}
						}
					}
					default -> {
					}
				}
			}
			scan(item, nested, path, out, new ArrayList<>());

			boolean namespace = !isClass && methods.isEmpty() && mixins.isEmpty();
			if (namespace && hasChildren || namespace && children(item).isEmpty()) {
				continue; // only a name for what is inside it
			}
			String superclass = null;
			Ast superNode = item.field("superclass");
			if (superNode != null) {
				superclass = simpleType(superNode.text().replaceFirst("^<\\s*", ""));
			}
			List<String> enclosing = new ArrayList<>();
			for (int i = nested.size() - 1; i > 0; i--) {
				enclosing.add(String.join(".", nested.subList(0, i)));
			}
			String packageName = nested.size() > 1 ? String.join(".", nested.subList(0, nested.size() - 1)) : "";
			List<String> extendsNames = superclass == null ? List.of() : List.of(superclass);
			Map<String, Integer> uses = count(constants(item), Set.copyOf(List.of(name, fqn)));
			extendsNames.forEach(uses::remove);
			mixins.forEach(uses::remove);

			for (Ast method : methods) {
				out.methods.add(method(fqn, method, path, out.fields));
			}
			out.types.add(type(fqn, name, packageName, isClass ? "class" : "module", path, item, methods.size(),
					extendsNames, mixins, uses, enclosing, NO_IMPORTS));
			if (!(hasChildren && methods.isEmpty())) {
				out.blocks.add(new Block(name, item.startLine(), item.endLine(), methods.stream()
					.map(m -> new Member(m.fieldText("name"), m.startLine(), m.endLine()))
					.toList()));
			}
		}
	}

	/** The statements of a class, module or file body (the body is a node of its own in some positions). */
	private static List<Ast> children(Ast container) {
		Ast body = container.type().equals("program") ? container : container.field("body");
		if (body == null) {
			return List.of();
		}
		return body.type().equals("body_statement") || body.type().equals("program") ? body.named() : List.of(body);
	}

	/** The constants a declaration refers to, "Shop::Owner" as one name. */
	private static List<String> constants(Ast declaration) {
		List<String> names = new ArrayList<>();
		int skipUntil = -1;
		for (Ast node : declaration.find("constant", "scope_resolution")) {
			if (node.startByte() < skipUntil) {
				continue;
			}
			if (node.type().equals("scope_resolution")) {
				skipUntil = node.endByte();
			}
			String raw = simpleType(node.text());
			if (raw != null) {
				names.add(raw);
			}
		}
		return names;
	}

	private MethodInfo method(String typeFqn, Ast node, String path, List<FieldInfo> fields) {
		String name = node.fieldText("name");
		Scope scope = new Scope();
		List<String> parameters = new ArrayList<>();
		Ast list = node.field("parameters");
		if (list != null) {
			list.named().forEach(parameter -> parameters.add("?"));
		}
		Ast body = node.field("body");
		List<RawCall> calls = new ArrayList<>();
		if (body != null) {
			bindAssignments(body, scope, typeFqn, fields);
			for (Ast call : body.find("call")) {
				RawCall raw = rawCall(call, scope);
				if (raw != null) {
					calls.add(raw);
				}
			}
		}
		boolean constructor = "initialize".equals(name);
		return new MethodInfo(typeFqn, constructor ? JavaCallExtractor.CONSTRUCTOR : name, parameters, null,
				node.type().equals("singleton_method") || typeFqn.equals(Code.dottedPath(path)), path,
				node.startLine(), node.endLine(), calls);
	}

	/** {@code x = Owner.new}, {@code x = repo.find(1)}, {@code @repo = OwnerRepository.new}. */
	private void bindAssignments(Ast body, Scope scope, String typeFqn, List<FieldInfo> fields) {
		for (Ast assignment : body.find("assignment", "operator_assignment")) {
			Ast left = assignment.field("left");
			Ast right = assignment.field("right");
			if (left == null || right == null || !right.type().equals("call")) {
				continue;
			}
			String constructed = constructed(right);
			if (left.type().equals("instance_variable") && constructed != null) {
				fields.add(new FieldInfo(typeFqn, left.text(), constructed));
			}
			else if (left.type().equals("identifier")) {
				if (constructed != null) {
					scope.bind(left.text(), constructed);
				}
				else {
					scope.bindResult(left.text(), rawCall(right, scope));
				}
			}
		}
	}

	/** The class of {@code Owner.new(...)}; null for any other call. */
	private static String constructed(Ast call) {
		Ast receiver = call.field("receiver");
		if ("new".equals(call.fieldText("method")) && receiver != null
				&& Set.of("constant", "scope_resolution").contains(receiver.type())) {
			return simpleType(receiver.text());
		}
		return null;
	}

	private RawCall rawCall(Ast call, Scope scope) {
		String name = call.fieldText("method");
		if (name == null) {
			return null;
		}
		int line = call.startLine();
		String constructed = constructed(call);
		if (constructed != null) {
			return new RawCall(new TypeName(constructed), JavaCallExtractor.CONSTRUCTOR, -1, line);
		}
		Ast receiver = call.field("receiver");
		if (receiver == null) {
			return KEYWORDS.contains(name) ? null : new RawCall(new Self(), name, -1, line);
		}
		return new RawCall(receiver(receiver, scope), name, -1, line);
	}

	private Receiver receiver(Ast expression, Scope scope) {
		return switch (expression.type()) {
			case "self" -> new Self();
			case "constant", "scope_resolution" -> {
				String raw = simpleType(expression.text());
				yield raw == null ? new Unknown() : new TypeName(raw);
			}
			case "instance_variable" -> new Name(expression.text());
			case "identifier" -> {
				Receiver known = scope.variables.get(expression.text());
				yield known != null ? known : new Name(expression.text());
			}
			case "call" -> {
				RawCall raw = rawCall(expression, scope);
				yield raw == null ? new Unknown() : new Result(raw);
			}
			case "parenthesized_statements" -> {
				Ast inner = expression.named().isEmpty() ? null : expression.named().get(0);
				yield inner == null ? new Unknown() : receiver(inner, scope);
			}
			default -> new Unknown();
		};
	}

}
