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

	public record CallGraph(List<Method> methods, List<Call> calls, List<MethodOverride> overrides) {
	}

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

	public void add(FileCalls file) {
		for (MethodInfo method : file.methods()) {
			if (types.type(method.typeFqn()) != null) {
				infos.add(method);
				declared.computeIfAbsent(method.typeFqn(), key -> new ArrayList<>()).add(method);
			}
		}
		for (FieldInfo field : file.fields()) {
			fields.computeIfAbsent(field.typeFqn(), key -> new HashMap<>()).putIfAbsent(field.name(), field.rawType());
		}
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
		return new CallGraph(List.copyOf(methods.values()), callList, overrides());
	}

	/** The method a call reaches, or null when its receiver is not a type of the repository. */
	private Method resolveCall(RawCall call, MethodInfo caller, Map<String, Method> methods) {
		String type = receiverType(call.receiver(), caller, 0);
		if (type == null) {
			return null;
		}
		boolean constructor = call.name().equals(JavaCallExtractor.CONSTRUCTOR);
		MethodInfo target = constructor ? findIn(type, call) : find(type, call);
		if (target == null && call.receiver() instanceof Self) {
			// An unqualified call from a nested type can reach a method of the type it is nested in
			TypeInfo info = types.type(caller.typeFqn());
			for (String outer : info == null ? List.<String>of() : info.enclosingFqns()) {
				target = find(outer, call);
				if (target != null) {
					break;
				}
			}
		}
		if (target != null) {
			return methods.get(id(target));
		}
		if (call.receiver() instanceof Self && !constructor) {
			// A method of this type's library supertype (or of a lambda's interface): nothing to show
			return null;
		}
		String signature = call.name() + "(" + (call.arguments() < 0 ? "…" : String.join(", ",
				java.util.Collections.nCopies(call.arguments(), "?"))) + ")";
		String id = type + "#" + signature;
		TypeInfo info = types.type(type);
		return methods.computeIfAbsent(id, key -> new Method(key, type, call.name(), signature, info.path(), 0, 0, false,
				GraphBuilder.isTestPath(info.path())));
	}

	/** The repository type a receiver stands for; null when it is a library type or cannot be told. */
	private String receiverType(Receiver receiver, MethodInfo caller, int depth) {
		TypeInfo context = types.type(caller.typeFqn());
		return switch (receiver) {
			case Self ignored -> caller.typeFqn();
			case Super ignored -> superclass(caller.typeFqn());
			case TypeName name -> types.resolve(context, name.raw());
			case Name name -> {
				String field = fieldType(caller.typeFqn(), name.name());
				yield field != null ? field : Character.isUpperCase(name.name().charAt(0))
						? types.resolve(context, name.name()) : null;
			}
			case Result result -> {
				if (depth > 8) {
					yield null;
				}
				String type = receiverType(result.call().receiver(), caller, depth + 1);
				MethodInfo target = type == null ? null : find(type, result.call());
				yield target == null || target.returnType() == null ? null
						: types.resolve(types.type(target.typeFqn()), target.returnType());
			}
			default -> null;
		};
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
		List<MethodOverride> result = new ArrayList<>();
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
		return result;
	}

	private String id(MethodInfo method) {
		return ids.computeIfAbsent(method, m -> m.typeFqn() + "#" + signature(m));
	}

	private static String signature(MethodInfo method) {
		return method.name() + "(" + String.join(", ", method.parameterTypes()) + ")";
	}

}
