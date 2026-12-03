package dev.codebase.assistant.architecture;

import java.util.List;
import java.util.Set;

import dev.codebase.assistant.architecture.RuleChecker.Layer;
import dev.codebase.assistant.architecture.RuleChecker.Report;
import dev.codebase.assistant.architecture.RuleChecker.RuleResult;
import dev.codebase.assistant.architecture.RuleSet.InvalidRulesException;
import dev.codebase.assistant.architecture.RuleSet.Kind;
import dev.codebase.assistant.graph.GraphRepository.EdgeRow;
import dev.codebase.assistant.graph.GraphRepository.NodeRow;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RuleCheckerTest {

	/** A small shop: web -> service -> repository, an entity, a helper outside every layer, and two shortcuts. */
	private final List<NodeRow> nodes = List.of(node("shop.web.OrderController", "src/shop/web/OrderController.java"),
			node("shop.web.routes", "src/routes/orders.ts"), node("shop.order.OrderService", "src/shop/order/OrderService.java"),
			node("shop.order.OrderRepository", "src/shop/order/OrderRepository.java"),
			node("shop.order.Order", "src/shop/order/Order.java"), node("shop.util.Money", "src/shop/util/Money.java"));

	private final List<EdgeRow> edges = List.of(edge("web.OrderController", "order.OrderService", "uses", 2),
			// Shortcut: the controller skips the service
			edge("web.OrderController", "order.OrderRepository", "uses", 3),
			edge("web.routes", "order.OrderService", "uses", 1),
			edge("order.OrderService", "order.OrderRepository", "uses", 4),
			edge("order.OrderRepository", "order.Order", "uses", 1),
			// The entity knows the service: the worst kind of shortcut
			edge("order.Order", "order.OrderService", "uses", 1), edge("order.OrderService", "util.Money", "uses", 1));

	private static final String RULES = """
			layers:
			  entity: ["@entity"]
			  controller: ["*Controller", "**/routes/**"]
			  service: ["shop.*"]          # a package pattern: every package directly under shop
			  repository: ["*Repository"]
			rules:
			  - controller must not use repository
			  - entity must not use controller, service, repository
			  - service may only use repository, entity
			""";

	@Test
	void typesGetTheFirstLayerThatMatchesByNamePathPackageOrEntity() {
		Report report = RuleChecker.check(RuleSet.parse(RULES), nodes, edges, Set.of("Order"));

		// Order is an entity before it is in package shop.order; OrderRepository is a service by its package, since
		// the service layer comes first; the controllers are matched by name and by path
		assertThat(report.layers()).extracting(Layer::name, Layer::types)
			.containsExactly(org.assertj.core.groups.Tuple.tuple("entity", 1),
					org.assertj.core.groups.Tuple.tuple("controller", 2), org.assertj.core.groups.Tuple.tuple("service", 3),
					org.assertj.core.groups.Tuple.tuple("repository", 0));
		assertThat(report.unassigned()).isZero();
	}

	@Test
	void mustNotUseAndMayOnlyUse() {
		String rules = """
				layers:
				  entity: ["@entity"]
				  controller: ["*Controller", "**/routes/**"]
				  service: ["*Service"]
				  repository: ["*Repository"]
				rules:
				  - controller must not use repository
				  - entity must not use controller, service, repository
				  - service may only use repository, entity
				  - repository must not use controller, service
				""";

		Report report = RuleChecker.check(RuleSet.parse(rules), nodes, edges, Set.of("Order"));

		assertThat(report.unassigned()).isEqualTo(1); // Money
		assertThat(report.rules()).extracting(RuleResult::count).containsExactly(1, 1, 0, 0);
		assertThat(report.rules()).extracting(RuleResult::applies).containsOnly(true);
		RuleResult shortcut = report.rules().get(0);
		assertThat(shortcut.violations()).singleElement().satisfies(v -> {
			assertThat(v.from().name()).isEqualTo("OrderController");
			assertThat(v.to().name()).isEqualTo("OrderRepository");
			assertThat(v.to().layer()).isEqualTo("repository");
			assertThat(v.weight()).isEqualTo(3);
		});
		assertThat(report.rules().get(1).violations()).singleElement()
			.satisfies(v -> assertThat(v.from().name() + " -> " + v.to().name()).isEqualTo("Order -> OrderService"));
		// The service uses Money, which is in no layer: "may only use" leaves such types alone
	}

	@Test
	void aRuleAboutAnEmptyLayerDoesNotApply() {
		String rules = """
				layers:
				  controller: ["*Controller"]
				  service: ["*Service"]
				  gateway: ["*Gateway"]
				rules:
				  - gateway must not use controller
				  - service must not use gateway
				  - controller must not use service, gateway
				  - gateway may only use service
				""";

		Report report = RuleChecker.check(RuleSet.parse(rules), nodes, edges, Set.of());

		// No gateway types: rules about them, from or to, say nothing; one existing target is enough
		assertThat(report.rules()).extracting(RuleResult::applies).containsExactly(false, false, true, false);
	}

	@Test
	void globs() {
		assertThat(RuleChecker.glob("**/controllers/**", '/').matcher("controllers/a.ts").matches()).isTrue();
		assertThat(RuleChecker.glob("**/controllers/**", '/').matcher("src/app/controllers/x/a.ts").matches()).isTrue();
		assertThat(RuleChecker.glob("src/*/a.ts", '/').matcher("src/x/y/a.ts").matches()).isFalse();
		assertThat(RuleChecker.glob("com.shop.*", '.').matcher("com.shop.web").matches()).isTrue();
		assertThat(RuleChecker.glob("com.shop.*", '.').matcher("com.shop.web.api").matches()).isFalse();
		assertThat(RuleChecker.glob("com.shop.**", '.').matcher("com.shop.web.api").matches()).isTrue();
		assertThat(RuleChecker.glob("*Service", '\0').matcher("OrderService").matches()).isTrue();
		assertThat(RuleChecker.glob("*Service", '\0').matcher("OrderServiceImpl").matches()).isFalse();
	}

	@Test
	void parsesRulesAndExplainsMistakes() {
		RuleSet set = RuleSet.parse(RULES);
		assertThat(set.rules()).extracting(RuleSet.Rule::kind)
			.containsExactly(Kind.MUST_NOT_USE, Kind.MUST_NOT_USE, Kind.MAY_ONLY_USE);
		assertThat(set.rules().get(1).targets()).containsExactly("controller", "service", "repository");

		assertThatThrownBy(() -> RuleSet.parse("layers: [")).isInstanceOf(InvalidRulesException.class)
			.hasMessageStartingWith("Not valid YAML");
		assertThatThrownBy(() -> RuleSet.parse("layers:\n  a: ['*A']\nrules:\n  - a must not use b"))
			.hasMessageContaining("there is no layer \"b\"");
		assertThatThrownBy(() -> RuleSet.parse("layers:\n  a: ['*A']\nrules:\n  - a should not touch a"))
			.hasMessageContaining("must not use");
		assertThatThrownBy(() -> RuleSet.parse("layers:\n  a: ['@service']")).hasMessageContaining("@entity");
		assertThatThrownBy(() -> RuleSet.parse("layer:\n  a: ['*A']")).hasMessageContaining("\"layers\"");
		assertThatThrownBy(() -> RuleSet.parse("- a")).hasMessageContaining("top level");
	}

	@Test
	void theDefaultsParseAndOnlyAskForServicesWhereThereAreServices() {
		RuleSet without = RuleSet.parse(RuleSet.defaults(false));
		RuleSet with = RuleSet.parse(RuleSet.defaults(true));

		assertThat(with.rules()).hasSize(without.rules().size() + 1);
		assertThat(with.rules().getLast().text()).isEqualTo("controller must not use repository");
		assertThat(without.rules()).noneMatch(rule -> rule.layer().equals("controller"));
	}

	private static NodeRow node(String fqn, String path) {
		String name = fqn.substring(fqn.lastIndexOf('.') + 1);
		return new NodeRow(fqn, name, fqn.substring(0, fqn.lastIndexOf('.')), "class", path, 1, 10, 1, false);
	}

	private static EdgeRow edge(String from, String to, String kind, int weight) {
		return new EdgeRow("shop." + from, "shop." + to, kind, weight);
	}

}
