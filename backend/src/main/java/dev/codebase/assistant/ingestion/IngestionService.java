package dev.codebase.assistant.ingestion;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import dev.codebase.assistant.graph.CallGraphBuilder;
import dev.codebase.assistant.graph.CallGraphBuilder.CallGraph;
import dev.codebase.assistant.graph.CallRepository;
import dev.codebase.assistant.graph.GraphBuilder;
import dev.codebase.assistant.graph.GraphBuilder.Graph;
import dev.codebase.assistant.graph.GraphRepository;
import dev.codebase.assistant.graph.GraphExtractors;
import dev.codebase.assistant.graph.JavaCallExtractor;
import org.eclipse.jgit.api.errors.GitAPIException;
import dev.codebase.assistant.ingestion.RepoLoader.FileList;
import dev.codebase.assistant.ingestion.RepoLoader.Workspace;
import dev.codebase.assistant.ingestion.chunking.ChunkingService;
import dev.codebase.assistant.ingestion.chunking.CodeChunk;
import dev.codebase.assistant.calls.CallTrees;
import dev.codebase.assistant.calls.TextCallExtractor;
import dev.codebase.assistant.overview.EndpointChains;
import dev.codebase.assistant.overview.Overview;
import dev.codebase.assistant.overview.Overview.Endpoint;
import dev.codebase.assistant.overview.OverviewAnalyzer;
import dev.codebase.assistant.overview.OverviewRepository;
import dev.codebase.assistant.source.RepoSource;
import dev.codebase.assistant.syntax.TreeSitter;
import dev.codebase.assistant.source.SourceRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

/**
 * The "indexing" half of RAG: files -> chunks -> embeddings -> pgvector.
 */
@Service
public class IngestionService {

	private static final Logger log = LoggerFactory.getLogger(IngestionService.class);

	/** How many chunks are embedded and saved together. */
	private static final int BATCH_SIZE = 32;

	private final SourceRepository sources;

	private final RepoLoader loader;

	private final ChunkingService chunking;

	private final VectorStore vectorStore;

	private final ChunkRepository chunks;

	private final GraphRepository graphs;

	private final OverviewRepository overviews;

	private final GraphExtractors graphExtractors = new GraphExtractors();

	private final JavaCallExtractor callExtractor = new JavaCallExtractor();

	private final TextCallExtractor textCallExtractor = new TextCallExtractor();

	private final CallRepository callGraphs;

	private final MeterRegistry meters;

	private final int maxFiles;

	private final long maxFileBytes;

	/** Part of every file's fingerprint: other vectors cannot be reused when the embedding model changes. */
	private final String embeddingModel;

	public IngestionService(SourceRepository sources, RepoLoader loader, ChunkingService chunking,
			VectorStore vectorStore, ChunkRepository chunks, GraphRepository graphs, CallRepository callGraphs,
			OverviewRepository overviews, MeterRegistry meters,
			@Value("${assistant.ingestion.max-files}") int maxFiles,
			@Value("${assistant.ingestion.max-file-bytes}") long maxFileBytes,
			@Value("${spring.ai.ollama.embedding.model:}") String embeddingModel) {
		this.sources = sources;
		this.loader = loader;
		this.chunking = chunking;
		this.vectorStore = vectorStore;
		this.chunks = chunks;
		this.graphs = graphs;
		this.callGraphs = callGraphs;
		this.overviews = overviews;
		this.meters = meters;
		this.maxFiles = maxFiles;
		this.maxFileBytes = maxFileBytes;
		this.embeddingModel = embeddingModel;
	}

	@EventListener(ApplicationReadyEvent.class)
	public void failInterruptedJobs() {
		int count = sources.failInterrupted();
		if (count > 0) {
			log.warn("Marked {} unfinished indexing job(s) as failed", count);
		}
		try {
			chunks.createSourceIndex();
			int stale = chunks.deleteStaleRuns();
			if (stale > 0) {
				log.info("Removed {} chunks of interrupted indexing runs", stale);
			}
		}
		catch (RuntimeException ex) {
			log.warn("Could not clean up the chunks of interrupted indexing runs: {}", ex.getMessage());
		}
	}

	/**
	 * Runs in a background thread; progress is written to the repo_source table. The new chunks are written next to
	 * the previous ones, which stay searchable until the new index is complete; a failed run removes only its own.
	 * Files whose fingerprint is the same as in the previous run are not embedded again: their chunks are copied.
	 */
	@Async
	public void ingest(long sourceId) {
		RepoSource source = sources.findById(sourceId).orElseThrow();
		String run = UUID.randomUUID().toString();
		String previousRun = source.indexRun();
		long started = System.currentTimeMillis();
		try (Workspace workspace = loader.open(source.location(), source.ref(), sources.accessToken(source.id()))) {
			FileList list = loader.listFiles(workspace.root(), maxFiles, maxFileBytes);
			List<Path> files = list.files();
			sources.markStarted(sourceId, workspace.commitSha(), files.size(), list.skipped());
			if (list.skipped() > 0) {
				log.warn("{} has more than {} indexable files: {} were left out", source.name(), maxFiles,
						list.skipped());
			}
			log.info("Indexing {} ({} files)", source.name(), files.size());
			// Parsing is cheap and embedding is slow, so the graph and the overview are ready long before the chunks
			buildGraph(sourceId, workspace.root(), files);
			Overview overview = buildOverview(sourceId, workspace.root(), files);

			Map<String, String> previousHashes = previousRun == null ? Map.of()
					: chunks.fileHashes(sourceId, previousRun);
			List<Document> batch = new ArrayList<>();
			int chunkCount = 0;
			int reusedFiles = 0;
			int reusedChunks = 0;
			if (overview != null) {
				// One more chunk that answers "what is this project?", "which endpoints?", "what is the data model?"
				for (CodeChunk chunk : chunking.fit(new CodeChunk(OVERVIEW_PATH, "overview", "Repository overview", null,
						null, OverviewAnalyzer.describe(source.name(), overview, endpointRoutes(sourceId, overview))))) {
					batch.add(toDocument(source, run, chunk, null));
				}
			}
			for (Path file : files) {
				String content = readText(file);
				if (content == null || content.isBlank()) {
					continue;
				}
				String path = relativePath(workspace.root(), file);
				String hash = fingerprint(path, content);
				if (hash.equals(previousHashes.get(path))) {
					int copied = chunks.copyFile(sourceId, previousRun, path, hash, run);
					if (copied > 0) {
						reusedFiles++;
						reusedChunks += copied;
						chunkCount += copied;
						continue;
					}
				}
				for (CodeChunk chunk : chunking.chunk(path, content)) {
					batch.add(toDocument(source, run, chunk, hash));
					if (batch.size() == BATCH_SIZE) {
						vectorStore.add(batch); // calls the embedding model, then inserts into pgvector
						chunkCount += batch.size();
						batch = new ArrayList<>();
						sources.updateProgress(sourceId, files.size(), chunkCount);
					}
				}
			}
			if (!batch.isEmpty()) {
				vectorStore.add(batch);
				chunkCount += batch.size();
			}
			sources.markReady(sourceId, run, files.size(), chunkCount);
			int removed = chunks.deleteOtherRuns(sourceId, run);
			record("ready", started);
			// How much of the index a run had to embed, and how much the incremental index spared
			meters.counter("assistant.indexing.chunks", "kind", "embedded").increment(chunkCount - reusedChunks);
			meters.counter("assistant.indexing.chunks", "kind", "reused").increment(reusedChunks);
			log.info("Indexed {}: {} files, {} chunks in {} s ({} unchanged files with {} chunks reused, {} old chunks "
					+ "removed)", source.name(), files.size(), chunkCount, (System.currentTimeMillis() - started) / 1000,
					reusedFiles, reusedChunks, removed);
		}
		catch (Exception ex) {
			log.error("Indexing {} failed", source.name(), ex);
			record("failed", started);
			try {
				chunks.deleteRun(sourceId, run);
			}
			catch (RuntimeException cleanup) {
				log.warn("Could not remove the chunks of the failed run: {}", cleanup.getMessage());
			}
			// The previous index (if any) is still live, so its numbers are shown
			sources.markFailed(sourceId, ex.getMessage(), source.fileCount(), source.chunkCount(), source.commitSha());
		}
	}

	/** How long a run took, by how it ended (see /actuator/prometheus: assistant_indexing_duration_seconds). */
	private void record(String outcome, long startedMillis) {
		Timer.builder("assistant.indexing.duration")
			.tag("outcome", outcome)
			.publishPercentileHistogram()
			.register(meters)
			.record(System.currentTimeMillis() - startedMillis, TimeUnit.MILLISECONDS);
	}

	/** What a graph holds, for the response of a rebuild. */
	public record GraphSummary(int types, int references) {
	}

	/**
	 * Builds the code graph again from the files, without touching the chunks and their embeddings (which take
	 * most of the time of an indexing). For a repository that was indexed before the graph supported its language.
	 */
	public GraphSummary rebuildGraph(long sourceId) throws IOException, GitAPIException {
		RepoSource source = sources.findById(sourceId).orElseThrow();
		try (Workspace workspace = loader.open(source.location(), source.ref(), sources.accessToken(source.id()))) {
			List<Path> files = loader.listFiles(workspace.root(), maxFiles, maxFileBytes).files();
			Graph graph = buildGraph(sourceId, workspace.root(), files);
			buildOverview(sourceId, workspace.root(), files);
			return graph == null ? new GraphSummary(0, 0) : new GraphSummary(graph.nodes().size(), graph.edges().size());
		}
	}

	/** A broken graph must not fail the indexing, so errors are only logged. Returns null when it failed. */
	private Graph buildGraph(long sourceId, Path root, List<Path> files) {
		try {
			GraphBuilder builder = new GraphBuilder();
			for (Path file : files) {
				String path = relativePath(root, file);
				if (graphExtractors.supports(path)) {
					String content = readText(file);
					if (content != null) {
						builder.add(graphExtractors.extract(path, content));
					}
				}
			}
			Graph graph = builder.build();
			graphs.replace(sourceId, graph);
			buildCalls(sourceId, root, files, builder);
			sources.markGraphBuilt(sourceId);
			log.info("Code graph: {} types, {} edges", graph.nodes().size(), graph.edges().size());
			return graph;
		}
		catch (RuntimeException ex) {
			log.warn("Building the code graph failed", ex);
			return null;
		}
	}

	/** The calls between methods (Java through its AST, the other languages from their text); like the graph, a failure
	 * is logged and leaves no calls. */
	private void buildCalls(long sourceId, Path root, List<Path> files, GraphBuilder types) {
		try {
			CallGraphBuilder builder = new CallGraphBuilder(types);
			for (Path file : files) {
				String path = relativePath(root, file);
				boolean java = path.endsWith(".java");
				if (java || textCallExtractor.supports(path) || TreeSitter.supports(path)) {
					String content = readText(file);
					if (content != null) {
						// The other languages need the file's types, which the graph's reader gives again
						builder.add(java ? callExtractor.extract(path, content)
								: TreeSitter.supports(path) ? TreeSitter.read(path, content).calls()
								: textCallExtractor.extract(path, content, graphExtractors.extract(path, content)),
								content);
					}
				}
			}
			CallGraph graph = builder.build();
			callGraphs.replace(sourceId, graph);
			log.info("Call graph: {} methods, {} calls", graph.methods().size(), graph.calls().size());
		}
		catch (RuntimeException ex) {
			log.warn("Building the call graph failed", ex);
		}
	}

	/** From the graph just stored; null (endpoints without chains) when it cannot be read. */
	private List<List<String>> endpointRoutes(long sourceId, Overview overview) {
		try {
			List<Endpoint> endpoints = overview.endpoints();
			// Method by method where the call graph knows the handler (Java), else type by type
			List<CallTrees.Step> methodRoutes = new CallTrees(callGraphs.load(sourceId)).routes(endpoints);
			List<EndpointChains.Step> typeChains = EndpointChains.of(overview, graphs.nodes(sourceId, false),
					graphs.edges(sourceId, false));
			List<List<String>> routes = new ArrayList<>();
			for (int i = 0; i < endpoints.size(); i++) {
				CallTrees.Step route = methodRoutes.get(i);
				EndpointChains.Step chain = typeChains.get(i);
				routes.add(route != null && !route.children().isEmpty()
						? CallTrees.describeRoute(endpoints.get(i), route, ROUTE_LINES)
						: chain != null ? EndpointChains.describe(endpoints.get(i), chain, ROUTE_LINES) : null);
			}
			return routes;
		}
		catch (RuntimeException ex) {
			log.warn("Could not trace the endpoints through the code: {}", ex.getMessage());
			return null;
		}
	}

	/** Lines per endpoint in the overview chunk: one per path of its route. */
	private static final int ROUTE_LINES = 3;

	/** The path of the overview chunk; not a file, so the UI shows no file link for it. */
	public static final String OVERVIEW_PATH = "(repository overview)";

	/** Like the graph, a broken overview must not fail the indexing. Returns null when it failed. */
	private Overview buildOverview(long sourceId, Path root, List<Path> files) {
		try {
			OverviewAnalyzer analyzer = new OverviewAnalyzer();
			for (Path file : files) {
				String content = readText(file);
				if (content != null) {
					analyzer.add(relativePath(root, file), content);
				}
			}
			Overview overview = analyzer.build();
			overviews.save(sourceId, overview);
			log.info("Overview: {} endpoints, {} entities, frameworks {}", overview.endpoints().size(),
					overview.entities().size(), overview.frameworks());
			return overview;
		}
		catch (RuntimeException ex) {
			log.warn("Building the overview failed", ex);
			return null;
		}
	}

	private static String relativePath(Path root, Path file) {
		return root.relativize(file).toString().replace('\\', '/');
	}

	public void deleteChunks(long sourceId) {
		chunks.deleteAll(sourceId);
	}

	/**
	 * The embedded text starts with a small header (file + symbol). This "contextual" header helps retrieval:
	 * a method body alone often doesn't mention the class or file it belongs to.
	 */
	static Document toDocument(RepoSource source, String run, CodeChunk chunk, String fileHash) {
		StringBuilder text = new StringBuilder("File: ").append(chunk.path()).append('\n');
		if (chunk.symbol() != null) {
			text.append("Symbol: ").append(chunk.symbol()).append('\n');
		}
		text.append('\n').append(chunk.content());

		Map<String, Object> metadata = new HashMap<>();
		metadata.put("sourceId", String.valueOf(source.id()));
		metadata.put("sourceName", source.name());
		metadata.put("indexRun", run);
		metadata.put("path", chunk.path());
		metadata.put("type", chunk.type());
		if (fileHash != null) {
			metadata.put("fileHash", fileHash);
		}
		if (chunk.symbol() != null) {
			metadata.put("symbol", chunk.symbol());
		}
		if (chunk.startLine() != null) {
			metadata.put("startLine", chunk.startLine());
			metadata.put("endLine", chunk.endLine());
		}
		return new Document(text.toString(), metadata);
	}

	/**
	 * What decides whether a file's chunks can be reused: its content, how it is chunked and which model embeds it.
	 * The path is not part of it; a renamed file is embedded again, since its path is in the embedded text.
	 */
	String fingerprint(String content) {
		return fingerprint("", content);
	}

	/** The same, for a file: the languages read with tree-sitter are chunked by their own version. */
	String fingerprint(String path, String content) {
		try {
			MessageDigest sha = MessageDigest.getInstance("SHA-256");
			String version = ChunkingService.VERSION + (TreeSitter.supports(path) ? TreeSitter.VERSION : "");
			sha.update((version + "\n" + embeddingModel + "\n").getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(sha.digest(content.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 is not available", ex);
		}
	}

	/** Returns null for binary or non-UTF-8 files. */
	private static String readText(Path file) {
		try {
			String content = Files.readString(file, StandardCharsets.UTF_8);
			return content.indexOf('\0') >= 0 ? null : content;
		}
		catch (CharacterCodingException ex) {
			return null;
		}
		catch (IOException ex) {
			log.warn("Could not read {}: {}", file, ex.getMessage());
			return null;
		}
	}

}
