package dev.codebase.assistant.calls;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.codebase.assistant.calls.CallTrees.Impact;
import dev.codebase.assistant.calls.CallTrees.MethodRef;
import dev.codebase.assistant.graph.CallGraphBuilder;
import dev.codebase.assistant.graph.CallGraphBuilder.CallGraph;
import dev.codebase.assistant.graph.CallGraphBuilder.Request;
import dev.codebase.assistant.graph.GraphBuilder;
import dev.codebase.assistant.graph.JavaCallExtractor;
import dev.codebase.assistant.graph.JavaGraphExtractor;
import dev.codebase.assistant.overview.Overview.Endpoint;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A controller test that drives the controller through MockMvc never calls its handler methods; its requests tie it
 * to the endpoints, so a change to what a handler calls still reaches it.
 */
class TestRequestImpactTest {

	private static final String CONTROLLER = "src/main/java/shop/OwnerController.java";

	private static final String TEST = "src/test/java/shop/OwnerControllerTests.java";

	private static final Map<String, String> FILES = new LinkedHashMap<>();

	static {
		FILES.put(CONTROLLER, """
				package shop;

				class OwnerController {
					private final OwnerRepository owners;

					String processCreationForm(Owner owner) {
						owners.save(owner);
						return "redirect:/owners/" + owner.getId();
					}

					String showOwner(int ownerId) {
						return "owners/ownerDetails";
					}

					String initCreationForm() {
						return "owners/createOrUpdateOwnerForm";
					}
				}
				""");
		FILES.put("src/main/java/shop/OwnerRepository.java", """
				package shop;

				interface OwnerRepository {
					void save(Owner owner);
				}
				""");
		FILES.put("src/main/java/shop/Owner.java", """
				package shop;

				class Owner {
					Integer getId() { return 1; }
				}
				""");
		FILES.put(TEST, """
				package shop;

				class OwnerControllerTests {
					private MockMvc mockMvc;

					void testProcessCreationFormSuccess() throws Exception {
						mockMvc.perform(post("/owners/new").param("firstName", "Joe"))
							.andExpect(status().is3xxRedirection());
					}

					void testInitCreationForm() throws Exception {
						mockMvc.perform(get("/owners/new")).andExpect(status().isOk());
					}

					void testShowOwner() throws Exception {
						expectDetails("/owners/" + 1);
					}

					void testShowOwnerTwice() throws Exception {
						testShowOwner();
					}

					private void expectDetails(String path) throws Exception {
						mockMvc.perform(get(path));
					}
				}
				""");
	}

	private final List<Endpoint> endpoints = List.of(
			new Endpoint("GET", "/owners/new", "OwnerController#initCreationForm", "spring", CONTROLLER, 16),
			new Endpoint("POST", "/owners/new", "OwnerController#processCreationForm", "spring", CONTROLLER, 6),
			new Endpoint("GET", "/owners/{ownerId}", "OwnerController#showOwner", "spring", CONTROLLER, 11));

	private static CallGraph build() {
		GraphBuilder types = new GraphBuilder();
		JavaGraphExtractor typeExtractor = new JavaGraphExtractor();
		FILES.forEach((path, content) -> types.add(typeExtractor.extract(path, content)));
		types.build();
		CallGraphBuilder calls = new CallGraphBuilder(types);
		JavaCallExtractor callExtractor = new JavaCallExtractor();
		FILES.forEach((path, content) -> calls.add(callExtractor.extract(path, content), content));
		return calls.build();
	}

	private final CallGraph graph = build();

	@Test
	void theRequestsOfTestMethodsAreRead() {
		assertThat(graph.requests()).extracting(r -> r.caller().replaceFirst("^shop\\.", "") + " " + r.method() + " "
				+ r.path() + " :" + r.line())
			.containsExactlyInAnyOrder(
					"OwnerControllerTests#testProcessCreationFormSuccess() POST /owners/new :7",
					"OwnerControllerTests#testInitCreationForm() GET /owners/new :12");
		// Only test files are read: a controller that builds "redirect:/owners/..." sends no request
		assertThat(graph.requests()).extracting(Request::caller).noneMatch(caller -> caller.contains("OwnerController#"));
	}

	@Test
	void aChangeBehindAHandlerReachesTheTestsThatRequestItsEndpoint() {
		Impact impact = new CallTrees(graph).impact("shop.OwnerRepository#save(Owner)", 3, false, endpoints);

		assertThat(impact.endpoints()).extracting(e -> e.method() + " " + e.path()).containsExactly("POST /owners/new");
		// GET /owners/new has the same path but another method: its test is not reached
		assertThat(impact.tests()).extracting(MethodRef::name).containsExactly("testProcessCreationFormSuccess");
		assertThat(impact.requests()).singleElement().satisfies(request -> {
			assertThat(request.test()).isEqualTo("shop.OwnerControllerTests#testProcessCreationFormSuccess()");
			assertThat(request.method() + " " + request.path()).isEqualTo("POST /owners/new");
			assertThat(request.line()).isEqualTo(7);
		});
	}

	@Test
	void aRequestGoesToTheEndpointItFitsBest() {
		// "/owners/" + id: an owner's page, not GET /owners/new
		CallGraph showsOwner = new CallGraph(graph.methods(), graph.calls(), graph.overrides(),
				List.of(new Request("shop.OwnerControllerTests#testShowOwner()", "GET", "/owners/{}", 17)));
		CallTrees trees = new CallTrees(showsOwner);

		// A test that calls the requesting test is reached too
		assertThat(trees.impact("shop.OwnerController#showOwner(int)", 3, false, endpoints).tests())
			.extracting(MethodRef::name)
			.containsExactly("testShowOwner", "testShowOwnerTwice");
		assertThat(trees.impact("shop.OwnerController#initCreationForm()", 3, false, endpoints).tests()).isEmpty();
	}

	@Test
	void aRequestThatFitsTwoEndpointsEquallyCountsForNeither() {
		List<Endpoint> twoWays = List.of(
				new Endpoint("GET", "/owners/{ownerId}", "OwnerController#showOwner", "spring", CONTROLLER, 11),
				new Endpoint("GET", "/owners/{name}", "OwnerController#initCreationForm", "spring", CONTROLLER, 16));
		CallGraph ambiguous = new CallGraph(graph.methods(), graph.calls(), graph.overrides(),
				List.of(new Request("shop.OwnerControllerTests#testShowOwner()", "GET", "/owners/1", 17)));

		assertThat(new CallTrees(ambiguous).impact("shop.OwnerController#showOwner(int)", 3, false, twoWays).tests())
			.isEmpty();
	}

}
