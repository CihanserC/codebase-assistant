package dev.codebase.assistant.ingestion.chunking;

import java.util.ArrayList;
import java.util.List;

/** Fallback for any other file: overlapping windows of lines. */
public class PlainTextChunker implements Chunker {

	private static final int WINDOW_LINES = 60;

	private static final int OVERLAP_LINES = 10;

	@Override
	public boolean supports(String path, String content) {
		return true;
	}

	@Override
	public List<CodeChunk> chunk(String path, String content) {
		String[] lines = Lines.split(content);
		List<CodeChunk> chunks = new ArrayList<>();
		for (int start = 1; start <= lines.length; start += WINDOW_LINES - OVERLAP_LINES) {
			int end = Math.min(start + WINDOW_LINES - 1, lines.length);
			String text = Lines.slice(lines, start, end);
			if (!text.isBlank()) {
				chunks.add(new CodeChunk(path, "text", null, start, end, text));
			}
			if (end == lines.length) {
				break;
			}
		}
		return chunks;
	}

}
