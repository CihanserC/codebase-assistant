package dev.codebase.assistant.ingestion.chunking;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

/** Picks the right chunker for a file and makes sure no chunk is too large for the embedding model. */
@Component
public class ChunkingService {

	/**
	 * Part of every file's fingerprint: an unchanged file is not embedded again on a re-index, so raise this whenever
	 * a change to a chunker or to the embedded text (see IngestionService.toDocument) should reach indexed files.
	 */
	public static final String VERSION = "1";

	/** ~700 tokens; nomic-embed-text works best well below its 2048-token context. */
	static final int MAX_CHARS = 2500;

	private final List<Chunker> chunkers = List.of(new OpenApiChunker(), new JavaChunker(),
			new DeclarationChunker(), new TreeSitterChunker(), new MarkdownChunker());

	private final Chunker fallback = new PlainTextChunker();

	public List<CodeChunk> chunk(String path, String content) {
		for (Chunker chunker : chunkers) {
			if (chunker.supports(path, content)) {
				List<CodeChunk> chunks = chunker.chunk(path, content);
				if (!chunks.isEmpty()) {
					return splitLarge(chunks);
				}
			}
		}
		return splitLarge(fallback.chunk(path, content));
	}

	/** The chunk, or its parts when it is too large for the embedding model. */
	public List<CodeChunk> fit(CodeChunk chunk) {
		return splitLarge(List.of(chunk));
	}

	private static List<CodeChunk> splitLarge(List<CodeChunk> chunks) {
		List<CodeChunk> result = new ArrayList<>();
		for (CodeChunk chunk : chunks) {
			if (chunk.content().length() <= MAX_CHARS) {
				result.add(chunk);
			}
			else {
				result.addAll(split(chunk));
			}
		}
		return result;
	}

	/** Cuts a large chunk on line boundaries into parts of at most MAX_CHARS. */
	private static List<CodeChunk> split(CodeChunk chunk) {
		String[] lines = Lines.split(chunk.content());
		List<CodeChunk> parts = new ArrayList<>();
		StringBuilder current = new StringBuilder();
		int partStart = 0;
		for (int i = 0; i < lines.length; i++) {
			String line = lines[i].length() > MAX_CHARS ? lines[i].substring(0, MAX_CHARS) : lines[i];
			if (current.length() + line.length() + 1 > MAX_CHARS && current.length() > 0) {
				parts.add(part(chunk, parts.size() + 1, partStart, i - 1, current.toString()));
				current.setLength(0);
				partStart = i;
			}
			current.append(line).append('\n');
		}
		if (!current.toString().isBlank()) {
			parts.add(part(chunk, parts.size() + 1, partStart, lines.length - 1, current.toString()));
		}
		return parts;
	}

	private static CodeChunk part(CodeChunk chunk, int number, int fromIndex, int toIndex, String text) {
		String symbol = (chunk.symbol() == null ? "" : chunk.symbol() + " ") + "(part " + number + ")";
		Integer start = chunk.startLine() == null ? null : chunk.startLine() + fromIndex;
		Integer end = chunk.startLine() == null ? null : chunk.startLine() + toIndex;
		return new CodeChunk(chunk.path(), chunk.type(), symbol, start, end, text.stripTrailing());
	}

}
