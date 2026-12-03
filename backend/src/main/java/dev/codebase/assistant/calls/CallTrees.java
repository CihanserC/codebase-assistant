package dev.codebase.assistant.calls;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import dev.codebase.assistant.graph.CallGraphBuilder.Call;
import dev.codebase.assistant.graph.CallGraphBuilder.CallGraph;
import dev.codebase.assistant.graph.CallGraphBuilder.Method;
import dev.codebase.assistant.graph.CallGraphBuilder.MethodOverride;
import dev.codebase.assistant.graph.CallGraphBuilder.Request;
import dev.codebase.assistant.graph.HttpRequests;
import dev.codebase.assistant.graph.JavaCallExtractor;
import dev.codebase.assistant.overview.Overview.Endpoint;

/**
 * Questions about one method of a call graph: who calls it (and who calls those), what it calls, and what a change
 * to it reaches: the HTTP endpoints and the tests whose calls lead to it. A call to an interface method counts as a
 * call to every implementation, since the code graph cannot tell which one runs.
 */
public class CallTrees {

	/** A method as a list or a tree shows it. */
	public record MethodRef(String id, String type, String name, String signature, String path, int line,
			boolean declared, boolean test) {
	}

	/**
	 * One method of a tree.
	 *
	 * @param via "root", "calls" (it calls its parent, or its parent calls it), or "implemented-by" (an
	 * implementation of its parent, an interface method)
	 * @param through for a caller that calls an interface method this one implements: that interface's name
	 * @param callLine the line of the call, in the calling method's file; count is how often it calls
	 * @param repeated already shown with its own branch in this tree, not expanded again
	 */
	public record Step(MethodRef method, String via, String through, int callLine, int count, boolean repeated,
			List<Step> children) {
	}

	public record AffectedEndpoint(String method, String path, String handler, String file, int line) {
	}

	/**
	 * A test that reaches an affected endpoint with an HTTP request (MockMvc and the like) rather than a call.
	 *
	 * @param test the id of the test method that sends it
	 * @param line the line of the request in the test's file
	 */
	public record TestRequest(String test, String method, String path, int line) {
	}

	/**
	 * @param endpoints the HTTP endpoints whose handlers' calls lead to the method
	 * @param tests the test methods whose calls lead to it, or whose requests reach one of those endpoints
	 * @param requests the requests by which tests reach those endpoints
	 */
	public record Impact(MethodRef method, Step callers, Step callees, List<AffectedEndpoint> endpoints,
			List<MethodRef> tests, List<TestRequest> requests) {
	}

	static final int MAX_DEPTH = 6;

	static final int MAX_CHILDREN = 30;

	/** How far the endpoints and tests reached by a change are searched, whatever the trees show. */
	static final int REACH_DEPTH = 10;

	private final Map<String, Method> methods = new LinkedHashMap<>();

	private final Map<String, List<Call>> callersOf = new HashMap<>();

	private final Map<String, List<Call>> calleesOf = new HashMap<>();

	/** Interface or superclass method -> the methods that override it. */
	private final Map<String, List<String>> implementations = new HashMap<>();

	/** Method -> the interface or superclass methods it overrides. */
	private final Map<String, List<String>> overridden = new HashMap<>();

	private final List<Request> requests;

	public CallTrees(CallGraph graph) {
		this.requests = graph.requests() == null ? List.of() : graph.requests();
		graph.methods().forEach(method -> methods.put(method.id(), method));
		for (Call call : graph.calls()) {
			callersOf.computeIfAbsent(call.callee(), key -> new ArrayList<>()).add(call);
			calleesOf.computeIfAbsent(call.caller(), key -> new ArrayList<>()).add(call);
		}
		for (MethodOverride override : graph.overrides()) {
			implementations.computeIfAbsent(override.overridden(), key -> new ArrayList<>()).add(override.method());
			overridden.computeIfAbsent(override.method(), key -> new ArrayList<>()).add(override.overridden());
		}
	}

	public boolean contains(String id) {
		return methods.containsKey(id);
	}

	/**
	 * Methods whose name, or "Type.name", contains the query, case-insensitively: exact names first, then methods
	 * declared in the source, then the rest; tests only when asked for.
	 */
	public List<MethodRef> search(String query, int limit, boolean includeTests) {
		String needle = query.trim().toLowerCase(Locale.ROOT);
		if (needle.isEmpty()) {
			return List.of();
		}
		return methods.values()
			.stream()
			.filter(method -> includeTests || !method.test())
			.filter(method -> (typeName(method) + "." + displayName(method)).toLowerCase(Locale.ROOT).contains(needle))
			.sorted(Comparator.<Method>comparingInt(method -> displayName(method).equalsIgnoreCase(needle) ? 0 : 1)
				.thenComparing(method -> !method.declared())
				.thenComparing(method -> displayName(method).length())
				.thenComparing(Method::id))
			.limit(limit)
			.map(CallTrees::ref)
			.toList();
	}

	public Impact impact(String id, int depth, boolean includeTests, List<Endpoint> endpoints) {
		int limit = Math.max(1, Math.min(MAX_DEPTH, depth));
		Method method = methods.get(id);
		Step callers = callers(method, "root", null, 0, 0, limit, includeTests, new HashSet<>(), new LinkedHashSet<>());
		Step callees = callees(method, "root", 0, 0, limit, includeTests, m -> false, new HashSet<>(),
				new LinkedHashSet<>());

		// What the change reaches: the method itself (a handler is its own endpoint) and every method whose calls
		// lead here
		Set<String> reached = reachingCallers(id);
		Set<String> withItself = new LinkedHashSet<>(List.of(id));
		withItself.addAll(reached);
		List<AffectedEndpoint> affected = new ArrayList<>();
		Set<Endpoint> affectedEndpoints = new HashSet<>();
		for (Endpoint endpoint : endpoints) {
			for (String caller : withItself) {
				if (isHandler(methods.get(caller), endpoint)) {
					affected.add(new AffectedEndpoint(endpoint.method(), endpoint.path(), endpoint.handler(),
							endpoint.file(), endpoint.line()));
					affectedEndpoints.add(endpoint);
					break;
				}
			}
		}

		// Tests that send a request to an affected endpoint (MockMvc), and the tests that call those
		Set<String> testIds = new LinkedHashSet<>(reached);
		List<TestRequest> testRequests = new ArrayList<>();
		if (!affectedEndpoints.isEmpty()) {
			for (Request request : requests) {
				Endpoint endpoint = endpointOf(request, endpoints);
				if (endpoint != null && affectedEndpoints.contains(endpoint) && methods.containsKey(request.caller())) {
					testRequests.add(new TestRequest(request.caller(), endpoint.method(), endpoint.path(),
							request.line()));
					testIds.add(request.caller());
					testIds.addAll(reachingCallers(request.caller()));
				}
			}
		}
		List<MethodRef> tests = testIds.stream()
			.map(methods::get)
			.filter(m -> m != null && m.test())
			.sorted(Comparator.comparing(Method::id))
			.map(CallTrees::ref)
			.toList();
		testRequests.sort(Comparator.comparing(TestRequest::test).thenComparingInt(TestRequest::line));
		return new Impact(ref(method), callers, callees, affected, tests, List.copyOf(testRequests));
	}

	/**
	 * The endpoint a request goes to: of those whose method and path fit, the closest fit; null when none fits, or
	 * when two fit equally well.
	 */
	static Endpoint endpointOf(Request request, List<Endpoint> endpoints) {
		Endpoint best = null;
		int bestFit = -1;
		boolean tie = false;
		for (Endpoint endpoint : endpoints) {
			if (endpoint.path() == null || !HttpRequests.sameMethod(endpoint.method(), request.method())) {
				continue;
			}
			int fit = HttpRequests.fit(endpoint.path(), request.path());
			if (fit > bestFit) {
				best = endpoint;
				bestFit = fit;
				tie = false;
			}
			else if (fit == bestFit && fit >= 0 && !endpoint.path().equals(best.path())) {
				tie = true;
			}
		}
		return tie ? null : best;
	}

	/** Steps after the handler method that a route shows: controller -> service -> repository. */
	static final int ROUTE_DEPTH = 3;

	/** Getters, setters and Object's methods: every route has them, and they tell nothing about its way. */
	private static final Pattern ACCESSOR = Pattern.compile("(?:get|set|is|has)[A-Z]\\w*|toString|equals|hashCode");

	/**
	 * The route of each endpoint method by method: what its handler method calls, and so on, without accessors and
	 * tests. Null for an endpoint whose handler is not a method of the call graph (another language, an inline
	 * handler). In the order of the endpoints.
	 */
	public List<Step> routes(List<Endpoint> endpoints) {
		Map<String, List<Method>> byPath = new HashMap<>();
		methods.values().forEach(method -> byPath.computeIfAbsent(method.path(), key -> new ArrayList<>()).add(method));
		List<Step> routes = new ArrayList<>();
		for (Endpoint endpoint : endpoints) {
			Method handler = byPath.getOrDefault(endpoint.file(), List.of())
				.stream()
				.filter(method -> isHandler(method, endpoint))
				.findFirst()
				.orElse(null);
			routes.add(handler == null ? null
					: callees(handler, "root", 0, 0, ROUTE_DEPTH, false, CallTrees::isAccessor, new HashSet<>(),
							new LinkedHashSet<>()));
		}
		return routes;
	}

	static boolean isAccessor(Method method) {
		return ACCESSOR.matcher(method.name()).matches();
	}

	/**
	 * "POST /owners/new -> OwnerController.processCreationForm -> OwnerRepository.save", one line per path through
	 * the route, at most maxLines.
	 */
	public static List<String> describeRoute(Endpoint endpoint, Step route, int maxLines) {
		List<String> lines = new ArrayList<>();
		walk(route, endpoint.method() + " " + endpoint.path() + " -> " + label(route.method()), lines, maxLines);
		return lines;
	}

	private static void walk(Step step, String prefix, List<String> lines, int maxLines) {
		if (lines.size() >= maxLines) {
			return;
		}
		if (step.children().isEmpty()) {
			lines.add(prefix);
			return;
		}
		for (Step child : step.children()) {
			walk(child, prefix + " -> " + label(child.method()), lines, maxLines);
		}
	}

	private static String label(MethodRef method) {
		return method.name().startsWith("new ") ? method.name() : method.type() + "." + method.name();
	}

	private Step callers(Method method, String via, String through, int line, int count, int depthLeft,
			boolean includeTests, Set<String> expanded, Set<String> onPath) {
		boolean repeated = !via.equals("root") && expanded.contains(method.id());
		List<Step> children = new ArrayList<>();
		if (!repeated && depthLeft > 0) {
			expanded.add(method.id());
			onPath.add(method.id());
			for (Incoming incoming : incoming(method.id())) {
				Method caller = methods.get(incoming.call().caller());
				if (caller == null || onPath.contains(caller.id()) || (!includeTests && caller.test())) {
					continue;
				}
				if (children.size() == MAX_CHILDREN) {
					break;
				}
				children.add(callers(caller, "calls", incoming.through(), incoming.call().line(),
						incoming.call().count(), depthLeft - 1, includeTests, expanded, onPath));
			}
			onPath.remove(method.id());
		}
		return new Step(ref(method), via, through, line, count, repeated, children);
	}

	/** Calls to the method, and to the interface or superclass methods it implements. */
	private List<Incoming> incoming(String id) {
		List<Incoming> result = new ArrayList<>();
		callersOf.getOrDefault(id, List.of()).forEach(call -> result.add(new Incoming(call, null)));
		for (String parent : overridden.getOrDefault(id, List.of())) {
			Method declaring = methods.get(parent);
			String through = declaring == null ? null : typeName(declaring);
			callersOf.getOrDefault(parent, List.of()).forEach(call -> result.add(new Incoming(call, through)));
		}
		result.sort(Comparator.comparing((Incoming incoming) -> isTest(incoming.call().caller()))
			.thenComparing(incoming -> incoming.call().caller()));
		return result;
	}

	private record Incoming(Call call, String through) {
	}

	private Step callees(Method method, String via, int line, int count, int depthLeft, boolean includeTests,
			Predicate<Method> hide, Set<String> expanded, Set<String> onPath) {
		boolean repeated = !via.equals("root") && expanded.contains(method.id());
		List<Step> children = new ArrayList<>();
		if (!repeated && depthLeft > 0) {
			expanded.add(method.id());
			onPath.add(method.id());
			// An interface method does nothing itself: its implementations are the next step, at the same depth
			for (String implementation : implementations.getOrDefault(method.id(), List.of())) {
				Method target = methods.get(implementation);
				if (target != null && !onPath.contains(target.id()) && (includeTests || !target.test())
						&& children.size() < MAX_CHILDREN) {
					children.add(callees(target, "implemented-by", 0, 0, depthLeft, includeTests, hide, expanded,
							onPath));
				}
			}
			List<Call> calls = new ArrayList<>(calleesOf.getOrDefault(method.id(), List.of()));
			calls.sort(Comparator.comparingInt(Call::line));
			for (Call call : calls) {
				Method callee = methods.get(call.callee());
				if (callee == null || onPath.contains(callee.id()) || (!includeTests && callee.test()) || hide.test(callee)) {
					continue;
				}
				if (children.size() == MAX_CHILDREN) {
					break;
				}
				children.add(callees(callee, "calls", call.line(), call.count(), depthLeft - 1, includeTests, hide,
						expanded, onPath));
			}
			onPath.remove(method.id());
		}
		return new Step(ref(method), via, null, line, count, repeated, children);
	}

	/** Every method whose calls lead to this one, through interfaces too, up to {@link #REACH_DEPTH} calls away. */
	private Set<String> reachingCallers(String id) {
		Set<String> reached = new LinkedHashSet<>();
		Deque<String[]> queue = new ArrayDeque<>();
		queue.add(new String[] { id, "0" });
		Set<String> seen = new HashSet<>(Set.of(id));
		while (!queue.isEmpty()) {
			String[] next = queue.poll();
			int distance = Integer.parseInt(next[1]);
			if (distance == REACH_DEPTH) {
				continue;
			}
			for (Incoming incoming : incoming(next[0])) {
				String caller = incoming.call().caller();
				if (seen.add(caller)) {
					reached.add(caller);
					queue.add(new String[] { caller, String.valueOf(distance + 1) });
				}
			}
		}
		return reached;
	}

	/** An endpoint whose handler ("OwnerController#processCreationForm") is this method, in the endpoint's file. */
	private static boolean isHandler(Method method, Endpoint endpoint) {
		if (method == null || !method.path().equals(endpoint.file())) {
			return false;
		}
		int hash = endpoint.handler().indexOf('#');
		return hash > 0 && endpoint.handler().substring(0, hash).equals(typeName(method))
				&& endpoint.handler().substring(hash + 1).equals(method.name());
	}

	private boolean isTest(String id) {
		Method method = methods.get(id);
		return method != null && method.test();
	}

	static MethodRef ref(Method method) {
		return new MethodRef(method.id(), typeName(method), displayName(method), displaySignature(method),
				method.path(), method.startLine(), method.declared(), method.test());
	}

	/** "org.shop.Owner" -> "Owner", "org.shop.Owner.Kind" -> "Kind". */
	static String typeName(Method method) {
		String fqn = method.typeFqn();
		return fqn.substring(fqn.lastIndexOf('.') + 1);
	}

	/** A constructor is shown as "new Owner". */
	static String displayName(Method method) {
		return method.name().equals(JavaCallExtractor.CONSTRUCTOR) ? "new " + typeName(method) : method.name();
	}

	private static String displaySignature(Method method) {
		return method.name().equals(JavaCallExtractor.CONSTRUCTOR)
				? method.signature().replace(JavaCallExtractor.CONSTRUCTOR, "new " + typeName(method))
				: method.signature();
	}

}
