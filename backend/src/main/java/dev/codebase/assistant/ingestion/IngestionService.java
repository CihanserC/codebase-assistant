package dev.codebase.assistant.ingestion;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dev.codebase.assistant.graph.GraphBuilder;
import dev.codebase.assistant.graph.GraphBuilder.Graph;
import dev.codebase.assistant.graph.GraphRepository;
import dev.codebase.assistant.graph.GraphExtractors;
import org.eclipse.jgit.api.errors.GitAPIException;
import dev.codebase.assistant.ingestion.RepoLoader.Workspace;
import dev.codebase.assistant.ingestion.chunking.ChunkingService;
import dev.codebase.assistant.ingestion.chunking.CodeChunk;
import dev.codebase.assistant.source.RepoSource;
import dev.codebase.assistant.source.SourceRepository;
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

	private final GraphRepository graphs;

	private final GraphExtractors graphExtractors = new GraphExtractors();

	private final int maxFiles;

	private final long maxFileBytes;

	public IngestionService(SourceRepository sources, RepoLoader loader, ChunkingService chunking,
			VectorStore vectorStore, GraphRepository graphs, @Value("${assistant.ingestion.max-files}") int maxFiles,
			@Value("${assistant.ingestion.max-file-bytes}") long maxFileBytes) {
		this.sources = sources;
		this.loader = loader;
		this.chunking = chunking;
		this.vectorStore = vectorStore;
		this.graphs = graphs;
		this.maxFiles = maxFiles;
		this.maxFileBytes = maxFileBytes;
	}

	@EventListener(ApplicationReadyEvent.class)
	public void failInterruptedJobs() {
		int count = sources.failInterrupted();
		if (count > 0) {
			log.warn("Marked {} unfinished indexing job(s) as failed", count);
		}
	}

	/** Runs in a background thread; progress is written to the repo_source table. */
	@Async
	public void ingest(long sourceId) {
		RepoSource source = sources.findById(sourceId).orElseThrow();
		long started = System.currentTimeMillis();
		try (Workspace workspace = loader.open(source.location())) {
			deleteChunks(sourceId); // re-indexing replaces the old chunks
			List<Path> files = loader.listFiles(workspace.root(), maxFiles, maxFileBytes);
			log.info("Indexing {} ({} files)", source.name(), files.size());
			// Parsing is cheap and embedding is slow, so the graph is ready long before the chunks are
			buildGraph(sourceId, workspace.root(), files);

			List<Document> batch = new ArrayList<>();
			int chunkCount = 0;
			for (Path file : files) {
				String content = readText(file);
				if (content == null || content.isBlank()) {
					continue;
				}
				String path = relativePath(workspace.root(), file);
				for (CodeChunk chunk : chunking.chunk(path, content)) {
					batch.add(toDocument(source, chunk));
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
			sources.markReady(sourceId, files.size(), chunkCount);
			log.info("Indexed {}: {} files, {} chunks in {} s", source.name(), files.size(), chunkCount,
					(System.currentTimeMillis() - started) / 1000);
		}
		catch (Exception ex) {
			log.error("Indexing {} failed", source.name(), ex);
			sources.markFailed(sourceId, ex.getMessage());
		}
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
		try (Workspace workspace = loader.open(source.location())) {
			List<Path> files = loader.listFiles(workspace.root(), maxFiles, maxFileBytes);
			Graph graph = buildGraph(sourceId, workspace.root(), files);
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
			log.info("Code graph: {} types, {} edges", graph.nodes().size(), graph.edges().size());
			return graph;
		}
		catch (RuntimeException ex) {
			log.warn("Building the code graph failed", ex);
			return null;
		}
	}

	private static String relativePath(Path root, Path file) {
		return root.relativize(file).toString().replace('\\', '/');
	}

	public void deleteChunks(long sourceId) {
		vectorStore.delete("sourceId == '" + sourceId + "'");
	}

	/**
	 * The embedded text starts with a small header (file + symbol). This "contextual" header helps retrieval:
	 * a method body alone often doesn't mention the class or file it belongs to.
	 */
	static Document toDocument(RepoSource source, CodeChunk chunk) {
		StringBuilder text = new StringBuilder("File: ").append(chunk.path()).append('\n');
		if (chunk.symbol() != null) {
			text.append("Symbol: ").append(chunk.symbol()).append('\n');
		}
		text.append('\n').append(chunk.content());

		Map<String, Object> metadata = new HashMap<>();
		metadata.put("sourceId", String.valueOf(source.id()));
		metadata.put("sourceName", source.name());
		metadata.put("path", chunk.path());
		metadata.put("type", chunk.type());
		if (chunk.symbol() != null) {
			metadata.put("symbol", chunk.symbol());
		}
		if (chunk.startLine() != null) {
			metadata.put("startLine", chunk.startLine());
			metadata.put("endLine", chunk.endLine());
		}
		return new Document(text.toString(), metadata);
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
