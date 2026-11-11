package dev.codebase.assistant.graph;

import java.util.List;

import dev.codebase.assistant.graph.GraphRepository.NodeRow;
import dev.codebase.assistant.ingestion.IngestionService;
import dev.codebase.assistant.ingestion.IngestionService.GraphSummary;
import dev.codebase.assistant.source.RepoSource;
import dev.codebase.assistant.source.SourceRepository;
import dev.codebase.assistant.source.SourceStatus;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * The code graph of one source, either as all its types with the references between them, or as its packages with
 * the dependencies between them (summed over the type-level edges).
 */
@RestController
@RequestMapping("/api/sources/{id}/graph")
public class GraphController {

	public enum Mode {

		/** Every type and every extends / implements / uses edge. */
		TYPES,

		/** One node per package; edges are the summed type-level references between packages. */
		PACKAGES

	}

	/**
	 * @param id the fully qualified type name, or the package name in package mode ("" is the default package)
	 * @param kind "package", "class", "interface", "enum", "record", "annotation", or "module" for a file without
	 * types (a script, a set of functions, a component)
	 * @param size number of types for a package, number of methods for a type
	 * @param test true for a type under src/test
	 */
	public record GraphNode(String id, String label, String kind, String packageName, String path, Integer startLine,
			Integer endLine, int size, boolean test) {
	}

	/** kind is "extends", "implements" or "uses" between types, "depends" between packages. */
	public record GraphEdge(String from, String to, String kind, int weight) {
	}

	public record GraphView(Mode mode, List<GraphNode> nodes, List<GraphEdge> edges) {
	}

	private final GraphRepository graphs;

	private final SourceRepository sources;

	private final IngestionService ingestion;

	public GraphController(GraphRepository graphs, SourceRepository sources, IngestionService ingestion) {
		this.graphs = graphs;
		this.sources = sources;
		this.ingestion = ingestion;
	}

	/**
	 * Builds the graph again from the files, without re-embedding anything: for a repository that was indexed before
	 * the graph supported its language. Takes seconds (a Git source is cloned again).
	 */
	@PostMapping("/rebuild")
	public GraphSummary rebuild(@PathVariable long id) {
		RepoSource source = sources.findById(id)
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Source " + id + " not found"));
		if (source.status() == SourceStatus.INDEXING || source.status() == SourceStatus.PENDING) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "Source is being indexed");
		}
		try {
			return ingestion.rebuildGraph(id);
		}
		catch (Exception ex) {
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not read the repository: " + ex.getMessage());
		}
	}

	/** Test types (under src/test) are left out unless "tests=true". */
	@GetMapping
	public GraphView graph(@PathVariable long id, @RequestParam(defaultValue = "types") String mode,
			@RequestParam(defaultValue = "false") boolean tests) {
		requireSource(id);
		return switch (parseMode(mode)) {
			case TYPES -> typeView(id, tests);
			case PACKAGES -> packageView(id, tests);
		};
	}

	/** The types declared in a file, so a cited snippet can be shown in the graph. */
	@GetMapping("/locate")
	public List<GraphNode> locate(@PathVariable long id, @RequestParam String path) {
		requireSource(id);
		return graphs.nodesInFile(id, path).stream().map(GraphController::toNode).toList();
	}

	private GraphView typeView(long id, boolean tests) {
		List<GraphNode> nodes = graphs.nodes(id, tests).stream().map(GraphController::toNode).toList();
		List<GraphEdge> edges = graphs.edges(id, tests)
			.stream()
			.map(row -> new GraphEdge(row.fromFqn(), row.toFqn(), row.kind(), row.weight()))
			.toList();
		return new GraphView(Mode.TYPES, nodes, edges);
	}

	private GraphView packageView(long id, boolean tests) {
		List<GraphNode> nodes = graphs.packages(id, tests)
			.stream()
			.map(row -> new GraphNode(row.packageName(), row.packageName(), "package", row.packageName(), null, null,
					null, row.typeCount(), false))
			.toList();
		List<GraphEdge> edges = graphs.packageEdges(id, tests)
			.stream()
			.map(row -> new GraphEdge(row.fromPackage(), row.toPackage(), "depends", row.weight()))
			.toList();
		return new GraphView(Mode.PACKAGES, nodes, edges);
	}

	private static GraphNode toNode(NodeRow row) {
		return new GraphNode(row.fqn(), row.name(), row.kind(), row.packageName(), row.path(), row.startLine(),
				row.endLine(), row.methodCount(), row.test());
	}

	private static Mode parseMode(String mode) {
		try {
			return Mode.valueOf(mode.toUpperCase(java.util.Locale.ROOT));
		}
		catch (IllegalArgumentException ex) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "mode must be 'types' or 'packages'");
		}
	}

	private void requireSource(long id) {
		if (sources.findById(id).isEmpty()) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Source " + id + " not found");
		}
	}

}
