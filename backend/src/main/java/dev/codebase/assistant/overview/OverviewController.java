package dev.codebase.assistant.overview;

import java.time.OffsetDateTime;

import dev.codebase.assistant.graph.GraphRepository;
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
	 */
	public record OverviewView(Overview overview, OffsetDateTime builtAt, Metrics metrics) {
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
		Metrics metrics = ArchitectureMetrics.compute(graphs.nodes(id, false), graphs.edges(id, false));
		return new OverviewView(stored == null ? null : stored.overview(), stored == null ? null : stored.builtAt(),
				metrics);
	}

}
