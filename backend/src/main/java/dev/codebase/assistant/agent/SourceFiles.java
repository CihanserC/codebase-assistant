package dev.codebase.assistant.agent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import dev.codebase.assistant.history.GitFiles;
import dev.codebase.assistant.history.GitRepositories;
import dev.codebase.assistant.ingestion.RepoLoader;
import dev.codebase.assistant.source.RepoSource;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Reads a file of an indexed repository, for the agent and the MCP tools: from the commit that was indexed for a Git
 * URL (through the cached mirror, so a private repository works too), from disk for a local folder. Only files that
 * indexing reads, and nothing outside the repository: a path with ".." or one that a link leads out of the folder is
 * refused.
 */
@Component
public class SourceFiles {

	/** The most lines one read returns; the caller asks for the next range. */
	public static final int MAX_LINES = 250;

	/**
	 * A part of a file.
	 *
	 * @param text the lines as they are in the file (without numbers)
	 * @param totalLines how many lines the file has
	 */
	public record Slice(String path, int startLine, int endLine, int totalLines, String text) {

		/** The lines with their numbers, which a model can cite: "12| code". */
		public String numbered() {
			StringBuilder out = new StringBuilder();
			String[] lines = text.split("\n", -1);
			for (int i = 0; i < lines.length; i++) {
				out.append(startLine + i).append("| ").append(lines[i]).append('\n');
			}
			return out.toString().stripTrailing();
		}

	}

	private final GitRepositories git;

	private final long maxFileBytes;

	public SourceFiles(GitRepositories git, @Value("${assistant.ingestion.max-file-bytes}") long maxFileBytes) {
		this.git = git;
		this.maxFileBytes = maxFileBytes;
	}

	/**
	 * @param from the first line (1-based); the start of the file when null
	 * @param to the last line; at most {@link #MAX_LINES} lines are returned whatever it is
	 * @throws IllegalArgumentException with what to do instead, for a file that cannot be read
	 */
	public Slice read(RepoSource source, String path, Integer from, Integer to) throws IOException, GitAPIException {
		String clean = normalize(path);
		String content = RepoLoader.isGitUrl(source.location()) ? fromGit(source, clean) : fromDisk(source, clean);
		String[] lines = content.split("\\R", -1);
		int total = lines.length > 0 && lines[lines.length - 1].isEmpty() ? lines.length - 1 : lines.length;
		int start = Math.max(1, from == null ? 1 : from);
		if (start > total) {
			throw new IllegalArgumentException(clean + " has " + total + " lines; there is nothing from line " + start);
		}
		int end = Math.min(total, Math.min(to == null ? Integer.MAX_VALUE : Math.max(start, to), start + MAX_LINES - 1));
		return new Slice(clean, start, end, total, String.join("\n", List.of(lines).subList(start - 1, end)));
	}

	/** Slashes only, no leading slash, no "." or ".." segments. */
	static String normalize(String path) {
		if (path == null || path.isBlank()) {
			throw new IllegalArgumentException("Give the path of a file in the repository");
		}
		String clean = path.strip().replace('\\', '/').replaceFirst("^/+", "");
		List<String> segments = new ArrayList<>();
		for (String segment : clean.split("/")) {
			if (segment.equals("..")) {
				throw new IllegalArgumentException("A path cannot leave the repository: " + path);
			}
			if (!segment.isEmpty() && !segment.equals(".")) {
				segments.add(segment);
			}
		}
		if (segments.isEmpty()) {
			throw new IllegalArgumentException("Give the path of a file in the repository");
		}
		return String.join("/", segments);
	}

	private String fromGit(RepoSource source, String path) throws IOException, GitAPIException {
		try (Repository repository = git.open(source); RevWalk walk = new RevWalk(repository)) {
			ObjectId commit = source.commitSha() != null ? ObjectId.fromString(source.commitSha())
					: git.resolve(repository, source, null);
			var tree = walk.parseCommit(commit).getTree();
			try (TreeWalk entry = TreeWalk.forPath(repository, path, tree)) {
				if (entry == null || entry.isSubtree()) {
					throw missing(source, path);
				}
				if (!readable(path)) {
					throw new IllegalArgumentException(path + " is not a file that is indexed (binary, a lock file, or "
							+ "of a kind that is not read)");
				}
				var loader = repository.open(entry.getObjectId(0));
				if (loader.getSize() > maxFileBytes) {
					throw new IllegalArgumentException(path + " is larger than the " + maxFileBytes + " bytes that are indexed");
				}
				String text = GitFiles.text(loader.getBytes());
				if (text == null) {
					throw new IllegalArgumentException(path + " is not a text file");
				}
				return text;
			}
		}
	}

	private String fromDisk(RepoSource source, String path) throws IOException {
		Path root = Path.of(source.location()).toRealPath();
		Path file = root.resolve(path).normalize();
		if (!file.startsWith(root) || !Files.isRegularFile(file)) {
			throw missing(source, path);
		}
		// A link inside the folder may lead outside it
		if (!file.toRealPath().startsWith(root)) {
			throw new IllegalArgumentException("A path cannot leave the repository: " + path);
		}
		if (!readable(path)) {
			throw new IllegalArgumentException(path + " is not a file that is indexed (binary, a lock file, or of a "
					+ "kind that is not read)");
		}
		if (Files.size(file) > maxFileBytes) {
			throw new IllegalArgumentException(path + " is larger than the " + maxFileBytes + " bytes that are indexed");
		}
		String text = GitFiles.text(Files.readAllBytes(file));
		if (text == null) {
			throw new IllegalArgumentException(path + " is not a text file");
		}
		return text;
	}

	/** Not in a folder indexing skips, and a name indexing reads. */
	private static boolean readable(String path) {
		for (String segment : path.split("/")) {
			if (RepoLoader.isIgnoredDir(segment)) {
				return false;
			}
		}
		return RepoLoader.isIndexable(path.substring(path.lastIndexOf('/') + 1));
	}

	private static IllegalArgumentException missing(RepoSource source, String path) {
		return new IllegalArgumentException("No file " + path + " in " + source.name() + ". Use a path from a search "
				+ "result, relative to the root of the repository");
	}

}
