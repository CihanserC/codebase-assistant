package dev.codebase.assistant.graph;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
import dev.codebase.assistant.graph.JavaGraphExtractor.TypeInfo;

/**
 * Turns the raw calls of every file into calls between methods of the repository. A call's receiver is resolved to
 * a type with the code graph's name resolution (imports, package, nesting); the method is looked up by name and
 * number of arguments in that type and its supertypes. A method a repository type inherits from a library
 * ({@code OwnerRepository.save}, from Spring Data) becomes a method of that type that is not declared in the source.
 * Calls on library types (String, List) are dropped. Overloads with the same number of arguments are not told apart.
 */
public class CallGraphBuilder {

	/**
	 * A method or constructor (name {@link JavaCallExtractor#CONSTRUCTOR}).
	 *
	 * @param id "org.shop.OwnerController#processCreationForm(Owner, BindingResult)"
	 * @param declared false for a method a repository type inherits from a library; it has no lines
	 */
	public record Method(String id, String typeFqn, String name, String signature, String path, int startLine,
			int endLine, boolean declared, boolean test) {
	}

	/** @param line the first line of the caller that makes the call; count is how many times it does */
	public record Call(String caller, String callee, int line, int count) {
	}

	/** {@code method} overrides or implements {@code overridden}, declared in a supertype. */
	public record MethodOverride(String method, String overridden) {
	}

	/**
	 * An HTTP request a test method sends to the application (MockMvc and the like): it reaches an endpoint without
	 * calling its handler. {@code path} is as written, with {@code {}} for what was concatenated in.
	 *
	 * @param line the line of the request, in the caller's file
	 */
	public record Request(String caller, String method, String path, int line) {
	}

	public record CallGraph(List<Method> methods, List<Call> calls, List<MethodOverride> overrides,
			List<Request> requests) {

		public CallGraph(List<Method> methods, List<Call> calls, List<MethodOverride> overrides) {
			this(methods, calls, overrides, List.of());
		}

	}

	private record RawRequest(MethodInfo caller, String method, String path, int line) {
	}

	private final List<RawRequest> requests = new ArrayList<>();

	private final GraphBuilder types;

	private final List<MethodInfo> infos = new ArrayList<>();

	private final Map<String, List<MethodInfo>> declared = new HashMap<>();

	private final Map<String, Map<String, String>> fields = new HashMap<>();

	private final Map<String, List<String>> supertypes = new HashMap<>();

	private final Map<MethodInfo, String> ids = new IdentityHashMap<>();

	/** @param types a graph builder whose {@link GraphBuilder#build()} has run, for its name resolution */
	public CallGraphBuilder(GraphBuilder types) {
		this.types = types;
	}

	/** A type of each file: for the imports of a top-level function whose module has no node of its own. */
	private Map<String, TypeInfo> typeByPath;

	/** The type a method is declared in, or for a top-level function a type of its file: where names resolve. */
	private TypeInfo context(MethodInfo method) {
		TypeInfo type = types.type(method.typeFqn());
		if (type != null) {
			return type;
		}
		if (typeByPath == null) {
			typeByPath = new HashMap<>();
			types.all().forEach(info -> typeByPath.putIfAbsent(info.path(), info));
		}
		return typeByPath.get(method.path());
	}

	public void add(FileCalls file) {
		for (MethodInfo method : file.methods()) {
			// A method of a type, or a top-level function of a file the graph knows (TypeScript, Python, Kotlin)
			if (context(method) != null) {
				infos.add(method);
				declared.computeIfAbsent(method.typeFqn(), key -> new ArrayList<>()).add(method);
			}
		}
		for (FieldInfo field : file.fields()) {
			fields.computeIfAbsent(field.typeFqn(), key -> new HashMap<>()).putIfAbsent(field.name(), field.rawType());
		}
	}

	/**
	 * Adds a file, and for a test file the HTTP requests its methods send, read from its text. A request inside a
	 * method nested in another (a lambda's class) counts for the innermost one.
	 */
	public void add(FileCalls file, String content) {
		add(file);
		if (content == null || file.methods().isEmpty() || !GraphBuilder.isTestPath(file.methods().get(0).path())) {
			return;
		}
		List<Integer> lineStarts = new ArrayList<>(List.of(0));
		for (int i = 0; i < content.length(); i++) {
			if (content.charAt(i) == '\n') {
				lineStarts.add(i + 1);
			}
		}
		Map<Integer, MethodInfo> byLine = new HashMap<>();
		for (MethodInfo method : file.methods()) {
			if (context(method) == null || method.startLine() < 1 || method.endLine() < method.startLine()) {
				continue;
			}
			int from = lineStarts.get(Math.min(method.startLine(), lineStarts.size()) - 1);
			int to = method.endLine() < lineStarts.size() ? lineStarts.get(method.endLine()) : content.length();
			for (HttpRequests.Found found : HttpRequests.find(content.subSequence(from, to))) {
				int line = lineOf(lineStarts, from + found.offset());
				MethodInfo inner = byLine.get(line);
				if (inner == null || inner.endLine() - inner.startLine() > method.endLine() - method.startLine()) {
					byLine.put(line, method);
					requests.removeIf(request -> request.line() == line && request.caller() == inner);
					requests.add(new RawRequest(method, found.method(), found.path(), line));
				}
			}
		}
	}

	private static int lineOf(List<Integer> lineStarts, int offset) {
		int low = 0;
		int high = lineStarts.size() - 1;
		while (low < high) {
			int middle = (low + high + 1) >>> 1;
			if (lineStarts.get(middle) <= offset) {
				low = middle;
			}
			else {
				high = middle - 1;
			}
		}
		return low + 1;
	}

	public CallGraph build() {
		Map<String, Method> methods = new LinkedHashMap<>();
		for (MethodInfo info : infos) {
			String id = id(info);
			methods.putIfAbsent(id, new Method(id, info.typeFqn(), info.name(), signature(info), info.path(),
					info.startLine(), info.endLine(), true, GraphBuilder.isTestPath(info.path())));
		}
		Map<String, int[]> calls = new LinkedHashMap<>();
		for (MethodInfo caller : infos) {
			for (RawCall raw : caller.calls()) {
				Method callee = resolveCall(raw, caller, methods);
				if (callee != null) {
					calls.merge(id(caller) + "\n" + callee.id(), new int[] { raw.line(), 1 },
							(a, b) -> new int[] { Math.min(a[0], b[0]), a[1] + b[1] });
				}
			}
		}
		List<Call> callList = new ArrayList<>();
		calls.forEach((key, value) -> {
			int newline = key.indexOf('\n');
			callList.add(new Call(key.substring(0, newline), key.substring(newline + 1), value[0], value[1]));
		});
		Set<Request> requestList = new LinkedHashSet<>();
		for (RawRequest request : requests) {
			requestList.add(new Request(id(request.caller()), request.method(), request.path(), request.line()));
		}
		return new CallGraph(List.copyOf(methods.values()), callList, overrides(), List.copyOf(requestList));
	}

	/** What a call reaches: a declared method, or a type whose inherited or implicit method (or constructor) it is. */
	private record Target(MethodInfo method, String type, boolean constructor) {
	}

	/** The method a call reaches, or null when its receiver is not a type of the repository. */
	private Method resolveCall(RawCall call, MethodInfo caller, Map<String, Method> methods) {
		Target target = target(call, caller, 0);
		if (target == null) {
			return null;
		}
		if (target.method() != null) {
			return methods.get(id(target.method()));
		}
		return synthetic(target.type(), target.constructor() ? JavaCallExtractor.CONSTRUCTOR : call.name(),
				call.arguments(), methods);
	}

	private Target target(RawCall call, MethodInfo caller, int depth) {
		String type = receiverType(call.receiver(), caller, depth);
		if (type == null) {
			return null;
		}
		boolean constructor = call.name().equals(JavaCallExtractor.CONSTRUCTOR);
		MethodInfo method = constructor ? findIn(type, call) : find(type, call);
		if (method == null && call.receiver() instanceof Self) {
			// An unqualified call from a nested type can reach a method of the type it is nested in, and from a
			// class of TypeScript or Python a function of its own module (the last enclosing scope)
			TypeInfo info = types.type(caller.typeFqn());
			for (String outer : info == null ? List.<String>of() : info.enclosingFqns()) {
				method = find(outer, call);
				if (method != null) {
					break;
				}
			}
			if (method == null && !constructor) {
				return imported(call, caller);
			}
		}
		if (method != null) {
			return new Target(method, method.typeFqn(), constructor);
		}
		if (call.receiver() instanceof Self && !constructor) {
			// A method of this type's library supertype (or of a lambda's interface): nothing to show
			return null;
		}
		return new Target(null, type, constructor);
	}

	/**
	 * An unqualified call that is not a method of the caller: a function imported from another module
	 * ({@code from shop.services import create_owner}, {@code import { createOwner } from './owners'}), or a class
	 * called to construct it ({@code Owner(...)} in Kotlin and Python).
	 */
	private Target imported(RawCall call, MethodInfo caller) {
		TypeInfo context = context(caller);
		if (context == null) {
			return null;
		}
		String imported = context.imports().single().get(call.name());
		for (String alternative : imported == null ? new String[0] : imported.split("\\|")) {
			int dot = alternative.lastIndexOf('.');
			if (dot > 0) {
				// The exported name, which an "import { a as b }" renames locally
				RawCall exported = new RawCall(call.receiver(), alternative.substring(dot + 1), call.arguments(),
						call.line());
				MethodInfo function = findIn(alternative.substring(0, dot), exported);
				if (function == null && isModule(alternative)) {
					// A file named like the function it holds: useCarMaterials.ts, whose module is useCarMaterials
					function = findIn(alternative, exported);
				}
				if (function != null) {
					return new Target(function, function.typeFqn(), false);
				}
			}
			if (types.type(alternative) != null && !isModule(alternative)) {
				return constructorOf(alternative, call);
			}
		}
		if (Character.isUpperCase(call.name().charAt(0))) {
			String type = types.resolve(context, call.name());
			if (type != null) {
				return constructorOf(type, call);
			}
		}
		return null;
	}

	private boolean isModule(String fqn) {
		TypeInfo info = types.type(fqn);
		return info != null && "module".equals(info.kind());
	}

	private Target constructorOf(String type, RawCall call) {
		RawCall constructor = new RawCall(call.receiver(), JavaCallExtractor.CONSTRUCTOR, call.arguments(),
				call.line());
		return new Target(findIn(type, constructor), type, true);
	}

	/** A method of a repository type that its source does not declare: inherited from a library, or implicit. */
	private Method synthetic(String type, String name, int arguments, Map<String, Method> methods) {
		TypeInfo info = types.type(type);
		if (info == null || "module".equals(info.kind())) {
			// A module inherits nothing and constructs nothing: its functions are all declared. A call on it that
			// is none of them (a store's getState, a constant's map) is on a value it exports, not on the module
			return null;
		}
		String signature = name + "(" + (arguments < 0 ? "…" : String.join(", ",
				java.util.Collections.nCopies(arguments, "?"))) + ")";
		String id = type + "#" + signature;
		return methods.computeIfAbsent(id, key -> new Method(key, type, name, signature, info.path(), 0, 0, false,
				GraphBuilder.isTestPath(info.path())));
	}

	/** The repository type a receiver stands for; null when it is a library type or cannot be told. */
	private String receiverType(Receiver receiver, MethodInfo caller, int depth) {
		TypeInfo context = context(caller);
		if (context == null || depth > 8) {
			return null;
		}
		return switch (receiver) {
			case Self ignored -> caller.typeFqn();
			case Super ignored -> superclass(caller.typeFqn());
			case TypeName name -> types.resolve(context, name.raw());
			case Name name -> {
				String field = fieldType(caller.typeFqn(), name.name());
				yield field != null ? field : typeOrModule(context, name.name());
			}
			case Result result -> {
				// The value of another call: what its method returns, or what its constructor makes
				Target target = target(result.call(), caller, depth + 1);
				if (target == null) {
					yield null;
				}
				if (target.constructor()) {
					yield isModule(target.type()) ? null : target.type();
				}
				MethodInfo method = target.method();
				TypeInfo methodContext = method == null ? null : context(method);
				yield method == null || method.returnType() == null || methodContext == null ? null
						: types.resolve(methodContext, method.returnType());
			}
			default -> null;
		};
	}

	/**
	 * A name used as a receiver that is no variable: a type (static call), or a module imported under a name
	 * ({@code import shop.services as services}, {@code import * as api from './api'}), also one without a node.
	 */
	private String typeOrModule(TypeInfo context, String name) {
		String type = types.resolve(context, name);
		if (type != null) {
			return type;
		}
		String imported = context.imports().single().get(name);
		for (String alternative : imported == null ? new String[0] : imported.split("\\|")) {
			if (declared.containsKey(alternative)) {
				return alternative;
			}
		}
		return null;
	}

	/** A field of the type or of a supertype, as a repository type. */
	private String fieldType(String typeFqn, String name) {
		for (String type : withSupertypes(typeFqn)) {
			String raw = fields.getOrDefault(type, Map.of()).get(name);
			if (raw != null) {
				return types.resolve(types.type(type), raw);
			}
		}
		return null;
	}

	/** The method in the type or its nearest supertype that declares it. */
	private MethodInfo find(String typeFqn, RawCall call) {
		for (String type : withSupertypes(typeFqn)) {
			MethodInfo found = findIn(type, call);
			if (found != null) {
				return found;
			}
		}
		return null;
	}

	private MethodInfo findIn(String typeFqn, RawCall call) {
		for (MethodInfo method : declared.getOrDefault(typeFqn, List.of())) {
			if (method.name().equals(call.name())
					&& (call.arguments() < 0 || method.parameterTypes().size() == call.arguments())) {
				return method;
			}
		}
		return null;
	}

	/** The type and its supertypes in the repository, nearest first. */
	private List<String> withSupertypes(String typeFqn) {
		List<String> result = new ArrayList<>();
		Set<String> seen = new LinkedHashSet<>();
		Deque<String> queue = new ArrayDeque<>(List.of(typeFqn));
		while (!queue.isEmpty()) {
			String type = queue.poll();
			if (seen.add(type)) {
				result.add(type);
				queue.addAll(supertypes(type));
			}
		}
		return result;
	}

	private List<String> supertypes(String typeFqn) {
		return supertypes.computeIfAbsent(typeFqn, key -> {
			TypeInfo info = types.type(key);
			if (info == null) {
				return List.of();
			}
			List<String> result = new ArrayList<>();
			for (String raw : info.extendsNames()) {
				addIfKnown(result, types.resolve(info, raw));
			}
			for (String raw : info.implementsNames()) {
				addIfKnown(result, types.resolve(info, raw));
			}
			return result;
		});
	}

	private String superclass(String typeFqn) {
		TypeInfo info = types.type(typeFqn);
		if (info == null || info.extendsNames().isEmpty()) {
			return null;
		}
		return types.resolve(info, info.extendsNames().get(0));
	}

	private static void addIfKnown(List<String> list, String fqn) {
		if (fqn != null && !list.contains(fqn)) {
			list.add(fqn);
		}
	}

	/** Each declared method that overrides or implements one of a supertype, by name and number of parameters. */
	private List<MethodOverride> overrides() {
		// A set: overloads that the source cannot tell apart share an id, and so would share an override
		Set<MethodOverride> result = new LinkedHashSet<>();
		for (MethodInfo method : infos) {
			if (method.isStatic() || method.name().equals(JavaCallExtractor.CONSTRUCTOR)) {
				continue;
			}
			RawCall same = new RawCall(new Self(), method.name(), method.parameterTypes().size(), 0);
			List<String> chain = withSupertypes(method.typeFqn());
			for (String type : chain.subList(1, chain.size())) {
				MethodInfo overridden = findIn(type, same);
				if (overridden != null) {
					result.add(new MethodOverride(id(method), id(overridden)));
				}
			}
		}
		return List.copyOf(result);
	}

	private String id(MethodInfo method) {
		return ids.computeIfAbsent(method, m -> m.typeFqn() + "#" + signature(m));
	}

	private static String signature(MethodInfo method) {
		return method.name() + "(" + String.join(", ", method.parameterTypes()) + ")";
	}

}
