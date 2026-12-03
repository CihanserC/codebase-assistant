package dev.codebase.assistant.overview;

import java.time.OffsetDateTime;
import java.util.List;

import dev.codebase.assistant.graph.GraphRepository;
import dev.codebase.assistant.graph.GraphRepository.EdgeRow;
import dev.codebase.assistant.graph.GraphRepository.NodeRow;
import dev.codebase.assistant.overview.EndpointChains.Step;
import dev.codebase.assistant.overview.ArchitectureMetrics.Metrics;
import dev.codebase.assistant.overview.OverviewRepository.Stored;
import dev.codebase.assistant.source.SourceRepository;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** The overview of one repository: what it is made of, and structure metrics of its code graph. */
@RestController
@RequestMapping("/api/sources/{id}/overview")
public class OverviewController {

	/**
	 * @param overview null for a repository indexed before overviews existed (a graph rebuild creates it)
	 * @param metrics computed from the code graph, without tests
	 * @param chains what each endpoint goes through, in the order of the overview's endpoints; null where the
	 * handler's type is not in the code graph
	 */
	public record OverviewView(Overview overview, OffsetDateTime builtAt, Metrics metrics, List<Step> chains) {
	}

	private final OverviewRepository overviews;

	private final GraphRepository graphs;

	private final SourceRepository sources;

	public OverviewController(OverviewRepository overviews, GraphRepository graphs, SourceRepository sources) {
		this.overviews = overviews;
		this.graphs = graphs;
		this.sources = sources;
	}

	@GetMapping
	public OverviewView overview(@PathVariable long id) {
		if (sources.findById(id).isEmpty()) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Source " + id + " not found");
		}
		Stored stored = overviews.find(id).orElse(null);
		List<NodeRow> nodes = graphs.nodes(id, false);
		List<EdgeRow> edges = graphs.edges(id, false);
		Metrics metrics = ArchitectureMetrics.compute(nodes, edges);
		if (stored == null) {
			return new OverviewView(null, null, metrics, List.of());
		}
		Overview overview = stored.overview();
		return new OverviewView(overview, stored.builtAt(), metrics, EndpointChains.of(overview, nodes, edges));
	}

}
