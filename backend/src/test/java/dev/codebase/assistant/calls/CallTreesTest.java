package dev.codebase.assistant.calls;

import java.util.List;

import dev.codebase.assistant.calls.CallTrees.Impact;
import dev.codebase.assistant.calls.CallTrees.MethodRef;
import dev.codebase.assistant.calls.CallTrees.Step;
import dev.codebase.assistant.graph.CallGraphBuilder.Call;
import dev.codebase.assistant.graph.CallGraphBuilder.CallGraph;
import dev.codebase.assistant.graph.CallGraphBuilder.Method;
import dev.codebase.assistant.graph.CallGraphBuilder.MethodOverride;
import dev.codebase.assistant.overview.Overview.Endpoint;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CallTreesTest {

	private static final String CONTROLLER = "src/web/OwnerController.java";

	/**
	 * OwnerController#create -> OwnerService#register (an interface) <- DefaultOwnerService#register ->
	 * OwnerRepository#save (inherited from a library); OwnerController#list -> OwnerRepository#save too; a test calls
	 * create; and a recursive helper calls itself.
	 */
	private final CallTrees trees = new CallTrees(new CallGraph(
			List.of(method("web.OwnerController", "create(Owner)", CONTROLLER, false),
					method("web.OwnerController", "list()", CONTROLLER, false),
					method("owner.OwnerService", "register(Owner)", "src/owner/OwnerService.java", false),
					method("owner.DefaultOwnerService", "register(Owner)", "src/owner/DefaultOwnerService.java", false),
					new Method("owner.OwnerRepository#save(?)", "owner.OwnerRepository", "save", "save(?)",
							"src/owner/OwnerRepository.java", 0, 0, false, false),
					method("owner.DefaultOwnerService", "walk(int)", "src/owner/DefaultOwnerService.java", false),
					method("web.OwnerControllerTest", "creates()", "src/test/OwnerControllerTest.java", true)),
			List.of(call("web.OwnerController#create(Owner)", "owner.OwnerService#register(Owner)", 21),
					call("owner.DefaultOwnerService#register(Owner)", "owner.OwnerRepository#save(?)", 8),
					call("owner.DefaultOwnerService#register(Owner)", "owner.DefaultOwnerService#walk(int)", 9),
					call("owner.DefaultOwnerService#walk(int)", "owner.DefaultOwnerService#walk(int)", 12),
					call("web.OwnerController#list()", "owner.OwnerRepository#save(?)", 30),
					call("web.OwnerControllerTest#creates()", "web.OwnerController#create(Owner)", 5)),
			List.of(new MethodOverride("owner.DefaultOwnerService#register(Owner)", "owner.OwnerService#register(Owner)"))));

	private final List<Endpoint> endpoints = List.of(
			new Endpoint("POST", "/owners/new", "OwnerController#create", "spring", CONTROLLER, 20),
			new Endpoint("GET", "/owners", "OwnerController#list", "spring", CONTROLLER, 29),
			// Same name, another file: not this handler
			new Endpoint("GET", "/other", "OwnerController#list", "spring", "src/other/OwnerController.java", 3));

	@Test
	void callersComeThroughTheInterfaceTheMethodImplements() {
		Impact impact = trees.impact("owner.DefaultOwnerService#register(Owner)", 3, false, endpoints);

		Step create = impact.callers().children().get(0);
		assertThat(impact.callers().children()).hasSize(1);
		assertThat(create.method().name()).isEqualTo("create");
		assertThat(create.through()).isEqualTo("OwnerService");
		assertThat(create.callLine()).isEqualTo(21);
		// The test is left out unless asked for
		assertThat(create.children()).isEmpty();
		assertThat(trees.impact("owner.DefaultOwnerService#register(Owner)", 3, true, endpoints).callers().children()
			.get(0).children()).extracting(step -> step.method().name()).containsExactly("creates");
	}

	@Test
	void aChangeReachesTheEndpointsAndTestsWhoseCallsLeadToIt() {
		Impact impact = trees.impact("owner.OwnerRepository#save(?)", 1, false, endpoints);

		// The trees stop at depth 1, the reach does not
		assertThat(impact.endpoints()).extracting(e -> e.method() + " " + e.path())
			.containsExactlyInAnyOrder("POST /owners/new", "GET /owners");
		assertThat(impact.tests()).extracting(MethodRef::name).containsExactly("creates");
		assertThat(impact.method().declared()).isFalse();
	}

	@Test
	void aHandlerReachesItsOwnEndpoint() {
		Impact impact = trees.impact("web.OwnerController#create(Owner)", 3, false, endpoints);

		assertThat(impact.endpoints()).extracting(e -> e.method() + " " + e.path()).containsExactly("POST /owners/new");
		assertThat(impact.tests()).extracting(MethodRef::name).containsExactly("creates");
	}

	@Test
	void anEndpointsRouteFollowsItsHandlerMethodWithoutAccessors() {
		CallTrees withGetter = new CallTrees(new CallGraph(
				List.of(method("web.OwnerController", "create(Owner)", CONTROLLER, false),
						method("owner.Owner", "getName()", "src/owner/Owner.java", false),
						method("owner.OwnerService", "register(Owner)", "src/owner/OwnerService.java", false),
						method("owner.DefaultOwnerService", "register(Owner)", "src/owner/DefaultOwnerService.java", false),
						new Method("owner.OwnerRepository#save(?)", "owner.OwnerRepository", "save", "save(?)",
								"src/owner/OwnerRepository.java", 0, 0, false, false)),
				List.of(call("web.OwnerController#create(Owner)", "owner.Owner#getName()", 20),
						call("web.OwnerController#create(Owner)", "owner.OwnerService#register(Owner)", 21),
						call("owner.DefaultOwnerService#register(Owner)", "owner.OwnerRepository#save(?)", 8)),
				List.of(new MethodOverride("owner.DefaultOwnerService#register(Owner)",
						"owner.OwnerService#register(Owner)"))));

		List<Step> routes = withGetter.routes(endpoints);

		// The handler of GET /owners (list) is not in this graph; the other file's handler neither
		assertThat(routes).hasSize(3);
		assertThat(routes.get(1)).isNull();
		assertThat(routes.get(2)).isNull();
		Step create = routes.get(0);
		assertThat(create.method().name()).isEqualTo("create");
		assertThat(CallTrees.describeRoute(endpoints.get(0), create, 5)).containsExactly(
				"POST /owners/new -> OwnerController.create -> OwnerService.register -> DefaultOwnerService.register"
						+ " -> OwnerRepository.save");
	}

	@Test
	void calleesGoFromAnInterfaceToItsImplementations() {
		Impact impact = trees.impact("web.OwnerController#create(Owner)", 4, false, endpoints);

		Step register = impact.callees().children().get(0);
		assertThat(register.method().type()).isEqualTo("OwnerService");
		Step implementation = register.children().get(0);
		assertThat(implementation.via()).isEqualTo("implemented-by");
		assertThat(implementation.method().type()).isEqualTo("DefaultOwnerService");
		assertThat(implementation.children()).extracting(step -> step.method().name()).containsExactly("save", "walk");
		// A method calling itself is not followed into itself
		assertThat(implementation.children().get(1).children()).isEmpty();
	}

	@Test
	void aMethodReachedTwiceIsExpandedOnce() {
		CallTrees shared = new CallTrees(new CallGraph(
				List.of(method("a.A", "top()", "A.java", false), method("a.A", "left()", "A.java", false),
						method("a.A", "right()", "A.java", false), method("a.A", "shared()", "A.java", false),
						method("a.A", "leaf()", "A.java", false)),
				List.of(call("a.A#top()", "a.A#left()", 1), call("a.A#top()", "a.A#right()", 2),
						call("a.A#left()", "a.A#shared()", 3), call("a.A#right()", "a.A#shared()", 4),
						call("a.A#shared()", "a.A#leaf()", 5)),
				List.of()));

		Step top = shared.impact("a.A#top()", 5, false, List.of()).callees();

		Step first = top.children().get(0).children().get(0);
		Step second = top.children().get(1).children().get(0);
		assertThat(first.repeated()).isFalse();
		assertThat(first.children()).hasSize(1);
		assertThat(second.repeated()).isTrue();
		assertThat(second.children()).isEmpty();
	}

	@Test
	void searchFindsByNameOrTypeDotName() {
		assertThat(trees.search("register", 10, false)).extracting(MethodRef::type)
			.containsExactlyInAnyOrder("OwnerService", "DefaultOwnerService");
		assertThat(trees.search("ownerrepository.sa", 10, false)).extracting(MethodRef::id)
			.containsExactly("owner.OwnerRepository#save(?)");
		assertThat(trees.search("creates", 10, false)).isEmpty();
		assertThat(trees.search("creates", 10, true)).hasSize(1);
	}

	private static Method method(String type, String signature, String path, boolean test) {
		String name = signature.substring(0, signature.indexOf('('));
		return new Method(type + "#" + signature, type, name, signature, path, 10, 20, true, test);
	}

	private static Call call(String caller, String callee, int line) {
		return new Call(caller, callee, line, 1);
	}

}
