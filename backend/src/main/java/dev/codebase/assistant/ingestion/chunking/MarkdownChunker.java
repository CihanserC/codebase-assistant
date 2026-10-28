package dev.codebase.assistant.ingestion.chunking;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** One chunk per heading section; the symbol is the heading path, e.g. "Setup > Docker". */
public class MarkdownChunker implements Chunker {

	private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.+?)\\s*#*\\s*$");

	@Override
	public boolean supports(String path, String content) {
		return path.endsWith(".md") || path.endsWith(".markdown");
	}

	@Override
	public List<CodeChunk> chunk(String path, String content) {
		String[] lines = Lines.split(content);
		String[] headings = new String[6];
		List<CodeChunk> chunks = new ArrayList<>();
		int sectionStart = 1;
		boolean inCodeBlock = false;

		for (int i = 0; i < lines.length; i++) {
			if (lines[i].trim().startsWith("```")) {
				inCodeBlock = !inCodeBlock; // a "# comment" inside a code block is not a heading
			}
			Matcher heading = inCodeBlock ? null : HEADING.matcher(lines[i]);
			if (heading != null && heading.matches()) {
				addSection(chunks, path, lines, sectionStart, i, headings);
				int level = heading.group(1).length();
				headings[level - 1] = heading.group(2);
				Arrays.fill(headings, level, headings.length, null);
				sectionStart = i + 1;
			}
		}
		addSection(chunks, path, lines, sectionStart, lines.length, headings);
		return chunks;
	}

	private static void addSection(List<CodeChunk> chunks, String path, String[] lines, int start, int end,
			String[] headings) {
		if (end < start) {
			return;
		}
		String text = Lines.slice(lines, start, end);
		if (text.isBlank()) {
			return;
		}
		String symbol = Arrays.stream(headings).filter(Objects::nonNull).collect(Collectors.joining(" > "));
		chunks.add(new CodeChunk(path, "markdown", symbol.isEmpty() ? null : symbol, start, end, text));
	}

}
