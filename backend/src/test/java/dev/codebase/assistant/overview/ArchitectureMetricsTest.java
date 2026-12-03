package dev.codebase.assistant.overview;

import java.util.List;

import dev.codebase.assistant.graph.GraphRepository.EdgeRow;
import dev.codebase.assistant.graph.GraphRepository.NodeRow;
import dev.codebase.assistant.overview.ArchitectureMetrics.Metrics;
import dev.codebase.assistant.overview.ArchitectureMetrics.PackageMetrics;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ArchitectureMetricsTest {

	private static NodeRow node(String pkg, String name, String kind, int methods, int lines) {
		return new NodeRow(pkg + "." + name, name, pkg, kind, pkg.replace('.', '/') + "/" + name + ".java", 1, lines,
				methods, false);
	}

	private static EdgeRow uses(String from, String to) {
		return new EdgeRow(from, to, "uses", 1);
	}

	@Test
	void couplingInstabilityAndCycles() {
		List<NodeRow> nodes = List.of(node("web", "OrderController", "class", 5, 80),
				node("service", "OrderService", "class", 25, 500), node("service", "Orders", "interface", 3, 20),
				node("model", "Order", "class", 2, 30), node("model", "Audit", "class", 1, 10));
		List<EdgeRow> edges = List.of(uses("web.OrderController", "service.OrderService"),
				uses("web.OrderController", "model.Order"), uses("service.OrderService", "service.Orders"),
				uses("service.OrderService", "model.Order"), uses("model.Audit", "service.OrderService"),
				uses("model.Order", "model.Order"));

		Metrics metrics = ArchitectureMetrics.compute(nodes, edges);

		PackageMetrics web = metrics.packages().stream().filter(p -> p.name().equals("web")).findFirst().orElseThrow();
		assertThat(web.ca()).isZero();
		assertThat(web.ce()).isEqualTo(2);
		assertThat(web.instability()).isEqualTo(1.0);
		PackageMetrics service = metrics.packages().stream().filter(p -> p.name().equals("service")).findFirst().orElseThrow();
		assertThat(service.abstractness()).isEqualTo(0.5);

		// model -> service (Audit) and service -> model (Order): a cycle between two packages
		assertThat(metrics.packageCycles()).containsExactly(List.of("model", "service"));
		assertThat(metrics.mostUsed().get(0).name()).isIn("OrderService", "Order");
		assertThat(metrics.mostUsed().get(0).fanIn()).isEqualTo(2);
		assertThat(metrics.largest()).extracting("name").containsExactly("OrderService");
		assertThat(metrics.references()).isEqualTo(5); // the self-reference is not counted
	}

	@Test
	void emptyGraph() {
		Metrics metrics = ArchitectureMetrics.compute(List.of(), List.of());
		assertThat(metrics.packages()).isEmpty();
		assertThat(metrics.packageCycles()).isEmpty();
	}

}
