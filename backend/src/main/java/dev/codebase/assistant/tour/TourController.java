package dev.codebase.assistant.tour;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dev.codebase.assistant.calls.CallTrees;
import dev.codebase.assistant.graph.CallRepository;
import dev.codebase.assistant.graph.GraphRepository;
import dev.codebase.assistant.graph.GraphRepository.EdgeRow;
import dev.codebase.assistant.graph.GraphRepository.NodeRow;
import dev.codebase.assistant.history.HotspotService;
import dev.codebase.assistant.overview.ArchitectureMetrics;
import dev.codebase.assistant.overview.Overview;
import dev.codebase.assistant.overview.OverviewRepository;
import dev.codebase.assistant.source.RepoSource;
import dev.codebase.assistant.source.SourceRepository;
import dev.codebase.assistant.summary.SummaryService;
import dev.codebase.assistant.tour.TourBuilder.Facts;
import dev.codebase.assistant.tour.TourBuilder.Tour;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** The guided tour of a repository, and the same as an onboarding guide in Markdown. Built when asked for. */
@RestController
@RequestMapping("/api/sources/{id}/tour")
public class TourController {

	private final SourceRepository sources;

	private final OverviewRepository overviews;

	private final GraphRepository graphs;

	private final CallRepository calls;

	private final SummaryService summaries;

	private final HotspotService hotspots;

	public TourController(SourceRepository sources, OverviewRepository overviews, GraphRepository graphs,
			CallRepository calls, SummaryService summaries, HotspotService hotspots) {
		this.sources = sources;
		this.overviews = overviews;
		this.graphs = graphs;
		this.calls = calls;
		this.summaries = summaries;
		this.hotspots = hotspots;
	}

	@GetMapping
	public Tour tour(@PathVariable long id) {
		return build(requireSource(id));
	}

	@GetMapping(value = "/guide.md", produces = "text/markdown")
	public ResponseEntity<String> guide(@PathVariable long id) {
		RepoSource source = requireSource(id);
		String markdown = TourBuilder.markdown(build(source), source.location(), source.commitSha());
		String file = source.name().replaceAll("[^A-Za-z0-9._-]+", "-") + "-onboarding.md";
		return ResponseEntity.ok()
			.contentType(new MediaType("text", "markdown", java.nio.charset.StandardCharsets.UTF_8))
			.header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file).build().toString())
			.body(markdown);
	}

	private Tour build(RepoSource source) {
		long id = source.id();
		Overview overview = overviews.find(id).map(OverviewRepository.Stored::overview).orElse(null);
		List<NodeRow> nodes = graphs.nodes(id, false);
		List<EdgeRow> edges = graphs.edges(id, false);
		List<NodeRow> all = graphs.nodes(id, true);
		List<NodeRow> tests = all.stream().filter(NodeRow::test).toList();
		List<EdgeRow> allEdges = tests.isEmpty() ? edges : graphs.edges(id, true);
		Map<String, String> written = new HashMap<>();
		summaries.stored(id).forEach((name, stored) -> written.put(name, stored.summary()));
		return TourBuilder.build(new Facts(source.name(), overview, nodes, edges, tests, allEdges,
				ArchitectureMetrics.compute(nodes, edges), new CallTrees(calls.load(id)), written,
				hotspots.find(id).map(HotspotService.Stored::report).orElse(null)));
	}

	private RepoSource requireSource(long id) {
		return sources.findById(id)
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Source " + id + " not found"));
	}

}
