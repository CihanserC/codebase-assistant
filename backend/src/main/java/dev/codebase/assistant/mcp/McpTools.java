package dev.codebase.assistant.mcp;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

import dev.codebase.assistant.architecture.ArchitectureController;
import dev.codebase.assistant.architecture.ArchitectureController.ArchitectureView;
import dev.codebase.assistant.calls.CallController;
import dev.codebase.assistant.calls.CallTrees.Impact;
import dev.codebase.assistant.calls.CallTrees.MethodRef;
import dev.codebase.assistant.changes.ChangeController;
import dev.codebase.assistant.changes.ChangeService.ChangeReport;
import dev.codebase.assistant.chat.ChatService;
import dev.codebase.assistant.chat.ChatService.SourceRef;
import dev.codebase.assistant.chat.HybridRetriever;
import dev.codebase.assistant.chat.PromptGuard;
import dev.codebase.assistant.graph.GraphController;
import dev.codebase.assistant.graph.GraphController.GraphNode;
import dev.codebase.assistant.history.HistoryController;
import dev.codebase.assistant.history.HistoryController.HotspotView;
import dev.codebase.assistant.overview.ArchitectureMetrics.TypeMetrics;
import dev.codebase.assistant.overview.Overview;
import dev.codebase.assistant.overview.OverviewController;
import dev.codebase.assistant.overview.OverviewController.OverviewView;
import dev.codebase.assistant.source.RepoSource;
import dev.codebase.assistant.source.SourceRepository;
import dev.codebase.assistant.source.SourceStatus;
import dev.codebase.assistant.tour.TourBuilder.Tour;
import dev.codebase.assistant.tour.TourController;
import org.eclipse.jgit.api.errors.GitAPIException;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/**
 * The tools an MCP client (Claude Code, Claude Desktop, Cursor, ...) can call. They read the index and the graphs the
 * REST API reads; none of them asks the chat model, so the client's own model does the reasoning and the code stays
 * between this machine and that client. Every tool takes a repository by name or id (see list_repositories).
 */
@Component
public class McpTools {

	/** A snippet is cut here: the client can read the file for the rest. */
	static final int SNIPPET_CHARS = 1500;

	public record Repository(long id, String name, String location, String status, int files, int chunks,
			String commit, boolean graph) {
	}

	public record Hit(String path, String symbol, Integer startLine, Integer endLine, Double score, String match,
			String snippet) {
	}

	public record Endpoint(String method, String path, String handler, String file, int line) {
	}

	public record Entity(String name, String table, String path, List<String> fields, List<String> relations) {
	}

	public record OverviewSummary(String repository, List<String> languages, List<String> frameworks,
			List<String> entryPoints, List<Endpoint> endpoints, List<Entity> dataModel, List<String> mostUsedTypes,
			List<List<String>> packageCycles, int types, String readme) {
	}

	private final SourceRepository sources;

	private final HybridRetriever retriever;

	private final OverviewController overviews;

	private final CallController calls;

	private final ArchitectureController architecture;

	private final GraphController graph;

	private final HistoryController history;

	private final TourController tours;

	private final ChangeController changes;

	public McpTools(SourceRepository sources, HybridRetriever retriever, OverviewController overviews,
			CallController calls, ArchitectureController architecture, GraphController graph,
			HistoryController history, TourController tours, ChangeController changes) {
		this.sources = sources;
		this.retriever = retriever;
		this.overviews = overviews;
		this.calls = calls;
		this.architecture = architecture;
		this.graph = graph;
		this.history = history;
		this.tours = tours;
		this.changes = changes;
	}

	@McpTool(name = "list_repositories", description = "List the indexed code repositories with their id, name, status and size. Call this first: "
			+ "the other tools take a repository by name or id.")
	public List<Repository> listRepositories() {
		return sources.findAll()
			.stream()
			.map(s -> new Repository(s.id(), s.name(), s.location(), s.status().name(), s.fileCount(), s.chunkCount(),
					s.commitSha(), s.graphBuiltAt() != null))
			.toList();
	}

	@McpTool(name = "search_code", description = "Search the code of a repository (or of all of them) by meaning and by identifier: finds "
			+ "where something is implemented. Returns file paths, symbols, line ranges and snippets, best first. "
			+ "Name identifiers exactly (processCreationForm, owner_id) to find their definition.")
	public List<Hit> searchCode(
			@McpToolParam(description = "What to look for: a question or identifiers") String query,
			@McpToolParam(description = "Repository name or id; leave out to search all", required = false) String repository) {
		Long id = repository == null || repository.isBlank() ? null : source(repository).id();
		return retriever.search(PromptGuard.clean(query), id, true)
			.stream()
			.map(hit -> {
				SourceRef ref = ChatService.toSourceRefs(List.of(hit)).get(0);
				String snippet = ref.snippet() == null ? "" : ref.snippet();
				return new Hit(ref.path(), ref.symbol(), ref.startLine(), ref.endLine(), ref.score(), ref.match(),
						snippet.length() > SNIPPET_CHARS ? snippet.substring(0, SNIPPET_CHARS) + " …" : snippet);
			})
			.toList();
	}

	@McpTool(name = "get_overview", description = "What a repository is made of: languages, frameworks, entry points, HTTP endpoints, the data "
			+ "model (entities and relations), the most used types and package cycles, and the start of its README.")
	public OverviewSummary getOverview(@McpToolParam(description = "Repository name or id") String repository) {
		RepoSource source = source(repository);
		OverviewView view = overviews.overview(source.id());
		Overview overview = view.overview();
		if (overview == null) {
			throw new IllegalStateException(source.name() + " has no overview yet; re-index it");
		}
		String readme = overview.readme() == null ? null : overview.readme().strip();
		return new OverviewSummary(source.name(),
				overview.languages().stream().map(l -> l.name() + " (" + l.files() + " files)").toList(),
				overview.frameworks(),
				overview.entryPoints().stream().map(e -> e.name() + " — " + e.path() + ":" + e.line()).toList(),
				overview.endpoints()
					.stream()
					.map(e -> new Endpoint(e.method(), e.path(), e.handler(), e.file(), e.line()))
					.toList(),
				overview.entities()
					.stream()
					.map(e -> new Entity(e.name(), e.table(), e.path(),
							e.fields().stream().map(f -> f.name() + ": " + f.type()).toList(),
							e.relations().stream().map(r -> r.kind() + " " + r.target()).toList()))
					.toList(),
				view.metrics().mostUsed().stream().map(TypeMetrics::name).toList(), view.metrics().packageCycles(),
				view.metrics().types(), readme == null ? null : readme.substring(0, Math.min(1200, readme.length())));
	}

	@McpTool(name = "find_methods", description = "Find methods of a repository's call graph by name or Type.name. Returns their ids, which "
			+ "impact_of_change takes. Supports Java, Kotlin, C#, TypeScript, JavaScript and Python.")
	public List<MethodRef> findMethods(@McpToolParam(description = "Repository name or id") String repository,
			@McpToolParam(description = "Part of a method name, or Type.name") String query) {
		return calls.methods(source(repository).id(), query, 15, false);
	}

	@McpTool(name = "impact_of_change", description = "What a change to a method reaches: who calls it and what it calls (as trees), the HTTP "
			+ "endpoints and the tests whose calls lead to it. Use before changing or removing a method.")
	public Impact impactOfChange(@McpToolParam(description = "Repository name or id") String repository,
			@McpToolParam(description = "A method id from find_methods") String methodId,
			@McpToolParam(description = "How many calls deep the trees go, 1 to 6; default 3", required = false) Integer depth) {
		return calls.impact(source(repository).id(), methodId, depth == null ? 3 : depth, false);
	}

	@McpTool(name = "types_in_file", description = "The types declared in a file (name, kind, package, line range), from the code graph.")
	public List<GraphNode> typesInFile(@McpToolParam(description = "Repository name or id") String repository,
			@McpToolParam(description = "Path of the file in the repository") String path) {
		return graph.locate(source(repository).id(), path);
	}

	@McpTool(name = "check_architecture", description = "Check the architecture rules of a repository (layers such as controller, service, repository "
			+ "and rules like 'controller must not use repository'): which rules hold and which references break them.")
	public ArchitectureView checkArchitecture(@McpToolParam(description = "Repository name or id") String repository) {
		return architecture.get(source(repository).id());
	}

	@McpTool(name = "find_hotspots", description = "Hotspots: files that are both complex and often changed, from the Git history, with commits, "
			+ "authors and the most complex method. Reads the history if it was not read yet (can take a minute for a "
			+ "large Git URL).")
	public HotspotView findHotspots(@McpToolParam(description = "Repository name or id") String repository)
			throws IOException, GitAPIException {
		RepoSource source = source(repository);
		HotspotView stored = history.get(source.id());
		return stored.report() != null ? stored : history.analyze(source.id(), 0);
	}

	@McpTool(name = "guided_tour", description = "A guided tour for someone new to the repository: what it is, where it starts, how the code is "
			+ "laid out, the types everything depends on, one request followed through the code, the data model, the "
			+ "tests and the hotspots.")
	public Tour guidedTour(@McpToolParam(description = "Repository name or id") String repository) {
		return tours.tour(source(repository).id());
	}

	@McpTool(name = "compare_changes", description = "What a branch, tag, commit or pull request (#12) changes compared with where it branched "
			+ "off: changed methods and what they reach (endpoints, tests, dependent packages), architecture rules it "
			+ "breaks or repairs, package cycles it closes. Needs no indexing of the branch.")
	public ChangeReport compareChanges(@McpToolParam(description = "Repository name or id") String repository,
			@McpToolParam(description = "Branch, tag, commit or #pull-request to review") String head,
			@McpToolParam(description = "What to compare with; the default branch when left out", required = false) String base)
			throws IOException, GitAPIException {
		return changes.compare(source(repository).id(), base, head);
	}

	/** By id, or by name (case-insensitive); the error names the repositories there are. */
	public RepoSource source(String repository) {
		String wanted = repository == null ? "" : repository.strip();
		Optional<RepoSource> found = wanted.matches("\\d+") ? sources.findById(Long.parseLong(wanted))
				: sources.findAll().stream().filter(s -> s.name().equalsIgnoreCase(wanted)).findFirst();
		RepoSource source = found.orElseThrow(() -> new IllegalArgumentException("No repository \"" + wanted
				+ "\". Indexed: " + sources.findAll()
					.stream()
					.map(s -> s.name() + " (id " + s.id() + ")")
					.collect(Collectors.joining(", "))));
		if (source.status() != SourceStatus.READY) {
			throw new IllegalStateException(source.name() + " is " + source.status().name().toLowerCase(Locale.ROOT)
					+ ", not ready");
		}
		return source;
	}

}
