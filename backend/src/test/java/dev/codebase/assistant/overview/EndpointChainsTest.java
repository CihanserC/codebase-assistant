package dev.codebase.assistant.overview;

import java.util.List;
import java.util.Set;

import dev.codebase.assistant.graph.GraphRepository.EdgeRow;
import dev.codebase.assistant.graph.GraphRepository.NodeRow;
import dev.codebase.assistant.overview.EndpointChains.Step;
import dev.codebase.assistant.overview.Overview.Endpoint;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EndpointChainsTest {

	private static final String CONTROLLER = "src/shop/OwnerController.java";

	/**
	 * OwnerController uses OwnerRepository (twice), OwnerService (an interface), PetTypeRepository and the enum
	 * Status; OwnerServiceImpl implements OwnerService and uses OwnerRepository, which uses the entity Owner.
	 */
	private final EndpointChains chains = new EndpointChains(
			List.of(node("OwnerController", "class", CONTROLLER), node("OwnerService", "interface"),
					node("OwnerServiceImpl", "class"), node("OwnerRepository", "interface"),
					node("PetTypeRepository", "interface"), node("Owner", "class"), node("Status", "enum")),
			List.of(uses("OwnerController", "OwnerRepository", 2), uses("OwnerController", "OwnerService", 1),
					uses("OwnerController", "PetTypeRepository", 1), uses("OwnerController", "Status", 3),
					new EdgeRow("shop.OwnerServiceImpl", "shop.OwnerService", "implements", 1),
					uses("OwnerServiceImpl", "OwnerRepository", 1), uses("OwnerRepository", "Owner", 1),
					// A cycle back to the controller is not followed
					uses("Owner", "OwnerController", 1)),
			Set.of("Owner"));

	@Test
	void withoutTheHandlersUsesEveryDependencyOfItsTypeIsAStep() {
		Step chain = chains.of(List.of(endpoint(null))).get(0);

		assertThat(chain.name()).isEqualTo("OwnerController");
		assertThat(chain.via()).isEqualTo("handler");
		// By weight; the enum is a value, not a step
		assertThat(chain.children()).extracting(Step::name)
			.containsExactly("OwnerRepository", "OwnerService", "PetTypeRepository");
		Step repository = chain.children().get(0);
		assertThat(repository.children()).singleElement().satisfies(owner -> {
			assertThat(owner.name()).isEqualTo("Owner");
			assertThat(owner.entity()).isTrue();
			assertThat(owner.children()).isEmpty();
		});
		// The interface leads to its implementation, which reaches the repository already shown above
		Step service = chain.children().get(1);
		assertThat(service.children()).singleElement().satisfies(impl -> {
			assertThat(impl.name()).isEqualTo("OwnerServiceImpl");
			assertThat(impl.via()).isEqualTo("implemented-by");
			assertThat(impl.children()).singleElement().satisfies(again -> {
				assertThat(again.name()).isEqualTo("OwnerRepository");
				assertThat(again.repeated()).isTrue();
				assertThat(again.children()).isEmpty();
			});
		});
	}

	@Test
	void theHandlersOwnUsesNarrowTheFirstStep() {
		Step chain = chains.of(List.of(endpoint(List.of("Owner", "OwnerService", "BindingResult")))).get(0);

		// The implementation does not count as a step: the repository and the entity behind it are still reached
		assertThat(EndpointChains.describe(endpoint(null), chain, 10))
			.containsExactly("POST /owners/new -> OwnerController#processCreationForm -> OwnerService -> OwnerServiceImpl"
					+ " -> OwnerRepository -> Owner");
	}

	@Test
	void aHandlerOutsideTheGraphHasNoChain() {
		Endpoint inline = new Endpoint("GET", "/health", "server.js", "express", "server.js", 3);

		assertThat(chains.of(List.of(inline))).containsExactly((Step) null);
	}

	@Test
	void describeListsOnePathPerLine() {
		Step chain = chains.of(List.of(endpoint(null))).get(0);

		assertThat(EndpointChains.describe(endpoint(null), chain, 2)).containsExactly(
				"POST /owners/new -> OwnerController#processCreationForm -> OwnerRepository -> Owner",
				"POST /owners/new -> OwnerController#processCreationForm -> OwnerService -> OwnerServiceImpl -> OwnerRepository");
	}

	private static Endpoint endpoint(List<String> uses) {
		return new Endpoint("POST", "/owners/new", "OwnerController#processCreationForm", "spring", CONTROLLER, 20,
				uses);
	}

	private static NodeRow node(String name, String kind) {
		return node(name, kind, "src/shop/" + name + ".java");
	}

	private static NodeRow node(String name, String kind, String path) {
		return new NodeRow("shop." + name, name, "shop", kind, path, 1, 10, 1, false);
	}

	private static EdgeRow uses(String from, String to, int weight) {
		return new EdgeRow("shop." + from, "shop." + to, "uses", weight);
	}

}
