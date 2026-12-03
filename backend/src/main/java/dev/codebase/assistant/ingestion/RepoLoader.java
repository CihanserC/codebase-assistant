package dev.codebase.assistant.ingestion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;

import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;

/** Makes a repository available on disk (cloning it if needed) and lists the files worth indexing. */
@Component
public class RepoLoader {

	private static final Set<String> IGNORED_DIRS = Set.of(".git", ".idea", ".vscode", ".mvn", ".gradle",
			"node_modules", "target", "build", "dist", "out", "coverage", "vendor", "__pycache__", ".next");

	private static final Set<String> IGNORED_FILES = Set.of("package-lock.json", "yarn.lock", "pnpm-lock.yaml",
			"cargo.lock", "poetry.lock", "composer.lock", "gemfile.lock");

	private static final Set<String> EXTENSIONS = Set.of("java", "kt", "kts", "groovy", "gradle", "scala", "xml",
			"properties", "yaml", "yml", "json", "toml", "sql", "md", "markdown", "txt", "ts", "tsx", "mts", "cts", "js",
			"jsx", "mjs", "cjs", "vue", "svelte", "py", "go", "rs", "php", "rb", "swift", "cs", "c", "h", "cpp", "cc",
			"hpp", "html", "css", "scss", "sh", "prisma");

	/** Build and container files that have no extension. */
	private static final Set<String> KNOWN_NAMES = Set.of("dockerfile", "makefile", "gemfile", "rakefile", "procfile");

	/**
	 * A folder on disk; temporary folders (fresh clones) are deleted on close.
	 *
	 * @param commitSha the checked-out commit, or null for a folder that is not a Git repository
	 */
	public record Workspace(Path root, boolean temporary, String commitSha) implements AutoCloseable {

		@Override
		public void close() {
			if (temporary) {
				try {
					FileSystemUtils.deleteRecursively(root);
				}
				catch (IOException ignored) {
					// best effort: Windows sometimes keeps Git pack files locked for a moment
				}
			}
		}

	}

	public Workspace open(String location) throws IOException, GitAPIException {
		if (isGitUrl(location)) {
			Path dir = Files.createTempDirectory("codebase-assistant-");
			// depth 1: we only need the latest version, not the whole history
			try (Git git = Git.cloneRepository().setURI(location).setDirectory(dir.toFile()).setDepth(1).call()) {
				return new Workspace(dir, true, headOf(git.getRepository()));
			}
			catch (GitAPIException | RuntimeException ex) {
				FileSystemUtils.deleteRecursively(dir);
				throw ex;
			}
		}
		Path dir = Path.of(location);
		if (!Files.isDirectory(dir)) {
			throw new IllegalArgumentException("Folder not found: " + location);
		}
		return new Workspace(dir, false, localHead(dir));
	}

	/** The files to index, and how many indexable files were left out because of the limit. */
	public record FileList(List<Path> files, int skipped) {
	}

	/**
	 * The indexable files, in a fixed order (sorted by path, files of a folder before its subfolders), so the same
	 * repository always gives the same files when it is larger than the limit.
	 */
	public FileList listFiles(Path root, int maxFiles, long maxFileBytes) throws IOException {
		List<Path> files = new ArrayList<>();
		int[] skipped = { 0 };
		walk(root, maxFiles, maxFileBytes, files, skipped);
		return new FileList(files, skipped[0]);
	}

	private static void walk(Path dir, int maxFiles, long maxFileBytes, List<Path> files, int[] skipped)
			throws IOException {
		List<Path> entries;
		try (Stream<Path> list = Files.list(dir)) {
			entries = list.sorted().toList();
		}
		List<Path> subdirs = new ArrayList<>();
		for (Path entry : entries) {
			if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
				if (!IGNORED_DIRS.contains(entry.getFileName().toString())) {
					subdirs.add(entry);
				}
			}
			else if (Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)
					&& isIndexable(entry.getFileName().toString()) && Files.size(entry) <= maxFileBytes) {
				if (files.size() < maxFiles) {
					files.add(entry);
				}
				else {
					skipped[0]++;
				}
			}
		}
		for (Path subdir : subdirs) {
			walk(subdir, maxFiles, maxFileBytes, files, skipped);
		}
	}

	/** The commit of a local folder that is the root of a Git repository; null otherwise or when unreadable. */
	private static String localHead(Path dir) {
		if (!Files.exists(dir.resolve(".git"))) {
			return null;
		}
		try (Git git = Git.open(dir.toFile())) {
			return headOf(git.getRepository());
		}
		catch (IOException | RuntimeException ex) {
			return null;
		}
	}

	private static String headOf(Repository repository) {
		try {
			ObjectId head = repository.resolve("HEAD");
			return head == null ? null : head.getName();
		}
		catch (IOException ex) {
			return null;
		}
	}

	/** Whether indexing leaves out folders of this name (dependencies, build output, IDE settings). */
	public static boolean isIgnoredDir(String name) {
		return IGNORED_DIRS.contains(name);
	}

	public static boolean isGitUrl(String location) {
		return location.startsWith("https://") || location.startsWith("http://") || location.startsWith("git@");
	}

	/** Whether a file of this name is indexed (by its extension or a known name, without lock files). */
	public static boolean isIndexable(String fileName) {
		String name = fileName.toLowerCase(Locale.ROOT);
		if (IGNORED_FILES.contains(name)) {
			return false;
		}
		if (KNOWN_NAMES.contains(name)) {
			return true;
		}
		int dot = name.lastIndexOf('.');
		return dot > 0 && EXTENSIONS.contains(name.substring(dot + 1));
	}

}
