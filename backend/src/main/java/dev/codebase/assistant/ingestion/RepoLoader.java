package dev.codebase.assistant.ingestion;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;

import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;

/** Makes a repository available on disk (cloning it if needed) and lists the files worth indexing. */
@Component
public class RepoLoader {

	private static final Set<String> IGNORED_DIRS = Set.of(".git", ".idea", ".vscode", ".mvn", ".gradle",
			"node_modules", "target", "build", "dist", "out", "coverage", "vendor", "__pycache__", ".next");

	private static final Set<String> IGNORED_FILES = Set.of("package-lock.json", "yarn.lock", "pnpm-lock.yaml");

	private static final Set<String> EXTENSIONS = Set.of("java", "kt", "groovy", "gradle", "xml", "properties",
			"yaml", "yml", "json", "sql", "md", "markdown", "txt", "ts", "tsx", "js", "jsx", "py", "go", "cs", "html",
			"css", "sh");

	/** A folder on disk; temporary folders (fresh clones) are deleted on close. */
	public record Workspace(Path root, boolean temporary) implements AutoCloseable {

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
				return new Workspace(dir, true);
			}
		}
		Path dir = Path.of(location);
		if (!Files.isDirectory(dir)) {
			throw new IllegalArgumentException("Folder not found: " + location);
		}
		return new Workspace(dir, false);
	}

	public List<Path> listFiles(Path root, int maxFiles, long maxFileBytes) throws IOException {
		List<Path> files = new ArrayList<>();
		Files.walkFileTree(root, new SimpleFileVisitor<>() {

			@Override
			public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
				boolean ignored = !dir.equals(root) && IGNORED_DIRS.contains(dir.getFileName().toString());
				return ignored ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
				if (attrs.size() <= maxFileBytes && isIndexable(file.getFileName().toString())) {
					files.add(file);
				}
				return files.size() >= maxFiles ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
			}

		});
		return files;
	}

	static boolean isGitUrl(String location) {
		return location.startsWith("https://") || location.startsWith("http://") || location.startsWith("git@");
	}

	private static boolean isIndexable(String fileName) {
		String name = fileName.toLowerCase(Locale.ROOT);
		if (IGNORED_FILES.contains(name)) {
			return false;
		}
		if (name.equals("dockerfile")) {
			return true;
		}
		int dot = name.lastIndexOf('.');
		return dot > 0 && EXTENSIONS.contains(name.substring(dot + 1));
	}

}
