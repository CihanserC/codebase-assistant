package dev.codebase.assistant.ingestion.chunking;

import java.util.Arrays;

final class Lines {

	private Lines() {
	}

	static String[] split(String content) {
		return content.split("\\R", -1);
	}

	/** Lines from {@code start} to {@code end} (1-based, inclusive). */
	static String slice(String[] lines, int start, int end) {
		return String.join("\n", Arrays.copyOfRange(lines, start - 1, Math.min(end, lines.length)));
	}

}
