package dev.codebase.assistant.ingestion.chunking;

import java.util.ArrayList;
import java.util.List;

import dev.codebase.assistant.syntax.Reading;
import dev.codebase.assistant.syntax.Reading.Block;
import dev.codebase.assistant.syntax.Reading.Member;
import dev.codebase.assistant.syntax.TreeSitter;

/**
 * Chunks Go, Rust, PHP, Ruby and Swift files by what their syntax tree declares: one chunk per type that fits, an
 * outline plus one chunk per member for a type that does not, one per function; the lines in between (imports,
 * constants, package clauses) are chunks of their own, so nothing of the file is lost.
 */
public class TreeSitterChunker implements Chunker {

	@Override
	public boolean supports(String path, String content) {
		return TreeSitter.supports(path);
	}

	@Override
	public List<CodeChunk> chunk(String path, String content) {
		Reading reading = TreeSitter.read(path, content);
		if (reading.blocks().isEmpty()) {
			return List.of(); // unreadable or without declarations: plain windows
		}
		String label = TreeSitter.language(path);
		String[] lines = Lines.split(content);
		boolean[] covered = new boolean[lines.length + 2];
		List<CodeChunk> chunks = new ArrayList<>();

		for (Block block : reading.blocks()) {
			int end = Math.min(block.endLine(), lines.length);
			int start = withLeadingComments(lines, block.startLine(), covered);
			if (start > end) {
				continue;
			}
			mark(covered, start, end);
			String text = Lines.slice(lines, start, end);
			if (text.length() <= ChunkingService.MAX_CHARS || block.members().isEmpty()) {
				chunks.add(new CodeChunk(path, label, block.name(), start, end, text));
				continue;
			}
			chunks.add(new CodeChunk(path, label, block.name() + " (outline)", start, end,
					outline(lines, start, end, block.members())));
			for (Member member : block.members()) {
				int memberStart = withLeadingComments(lines, member.startLine(), new boolean[lines.length + 2]);
				memberStart = Math.max(memberStart, block.startLine());
				chunks.add(new CodeChunk(path, label, block.name() + "#" + member.name(), memberStart,
						Math.min(member.endLine(), lines.length), Lines.slice(lines, memberStart,
								Math.min(member.endLine(), lines.length))));
			}
		}

		// What no declaration holds: imports, package clauses, constants
		int line = 1;
		while (line <= lines.length) {
			if (covered[line]) {
				line++;
				continue;
			}
			int from = line;
			while (line <= lines.length && !covered[line]) {
				line++;
			}
			int to = line - 1;
			while (from <= to && lines[from - 1].isBlank()) {
				from++;
			}
			while (to >= from && lines[to - 1].isBlank()) {
				to--;
			}
			if (from <= to) {
				chunks.add(new CodeChunk(path, label, null, from, to, Lines.slice(lines, from, to)));
			}
		}
		chunks.sort((a, b) -> Integer.compare(a.startLine(), b.startLine()));
		return chunks;
	}

	/** The comment and attribute lines right above a declaration belong to it. */
	private static int withLeadingComments(String[] lines, int start, boolean[] covered) {
		int first = start;
		while (first > 1 && !covered[first - 1] && isComment(lines[first - 2])) {
			first--;
		}
		return first;
	}

	private static boolean isComment(String line) {
		String text = line.strip();
		return text.startsWith("//") || text.startsWith("#") || text.startsWith("/*") || text.startsWith("*")
				|| text.startsWith("@");
	}

	private static void mark(boolean[] covered, int start, int end) {
		for (int line = start; line <= end && line < covered.length; line++) {
			covered[line] = true;
		}
	}

	/** A type without the bodies of its members: its first line, and the first line of each member. */
	private static String outline(String[] lines, int start, int end, List<Member> members) {
		StringBuilder text = new StringBuilder();
		int line = start;
		for (Member member : members) {
			for (; line < member.startLine() && line <= end; line++) {
				text.append(lines[line - 1]).append('\n');
			}
			text.append(lines[member.startLine() - 1]).append(" …\n");
			line = Math.max(line, member.endLine() + 1);
		}
		for (; line <= end; line++) {
			text.append(lines[line - 1]).append('\n');
		}
		return text.toString().stripTrailing();
	}

}
