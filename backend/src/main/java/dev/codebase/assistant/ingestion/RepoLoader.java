package dev.codebase.assistant.ingestion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;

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

	/** A repository that cannot be read: it is private, or the token is refused, or the branch does not exist. */
	public static class RepoAccessException extends RuntimeException {

		public RepoAccessException(String message, Throwable cause) {
			super(message, cause);
		}

	}

	/** The branches and tags of a remote repository; defaultBranch is null when the remote does not say. */
	public record RemoteRefs(String defaultBranch, List<String> branches, List<String> tags) {
	}

	public Workspace open(String location) throws IOException, GitAPIException {
		return open(location, null, null);
	}

	/**
	 * @param ref the branch or tag to check out of a Git URL; null for its default branch
	 * @param token an access token for a private https repository; null for a public one
	 */
	public Workspace open(String location, String ref, String token) throws IOException, GitAPIException {
		if (isGitUrl(location)) {
			Path dir = Files.createTempDirectory("codebase-assistant-");
			// depth 1: we only need the latest version, not the whole history
			var clone = Git.cloneRepository().setURI(location).setDirectory(dir.toFile()).setDepth(1);
			if (ref != null && !ref.isBlank()) {
				clone.setBranch(ref.strip());
			}
			CredentialsProvider credentials = credentials(location, token);
			if (credentials != null) {
				clone.setCredentialsProvider(credentials);
			}
			try (Git git = clone.call()) {
				return new Workspace(dir, true, headOf(git.getRepository()));
			}
			catch (GitAPIException | RuntimeException ex) {
				FileSystemUtils.deleteRecursively(dir);
				throw explain(ex, location, ref, token != null);
			}
		}
		if (ref != null && !ref.isBlank()) {
			throw new IllegalArgumentException("A branch or tag can only be chosen for a Git URL: a local folder is "
					+ "indexed as it is on disk");
		}
		Path dir = Path.of(location);
		if (!Files.isDirectory(dir)) {
			throw new IllegalArgumentException("Folder not found: " + location);
		}
		return new Workspace(dir, false, localHead(dir));
	}

	/** The branches and tags of a remote repository, without cloning it (git ls-remote). */
	public RemoteRefs remoteRefs(String location, String token) throws GitAPIException {
		if (!isGitUrl(location)) {
			throw new IllegalArgumentException("Branches and tags can only be listed for a Git URL");
		}
		var command = Git.lsRemoteRepository().setRemote(location);
		CredentialsProvider credentials = credentials(location, token);
		if (credentials != null) {
			command.setCredentialsProvider(credentials);
		}
		try {
			String defaultBranch = null;
			ObjectId head = null;
			Map<String, ObjectId> heads = new LinkedHashMap<>();
			List<String> branches = new ArrayList<>();
			List<String> tags = new ArrayList<>();
			for (Ref ref : command.call()) {
				String name = ref.getName();
				if (name.equals(Constants.HEAD)) {
					head = ref.getObjectId();
					if (ref.isSymbolic()) {
						defaultBranch = Repository.shortenRefName(ref.getTarget().getName());
					}
				}
				else if (name.startsWith(Constants.R_HEADS)) {
					branches.add(Repository.shortenRefName(name));
					heads.put(Repository.shortenRefName(name), ref.getObjectId());
				}
				else if (name.startsWith(Constants.R_TAGS) && !name.endsWith("^{}")) {
					tags.add(Repository.shortenRefName(name));
				}
			}
			if (defaultBranch == null && head != null) {
				// The protocol often names only HEAD's commit: the default branch is a branch at that commit
				ObjectId at = head;
				List<String> same = heads.entrySet().stream().filter(e -> e.getValue().equals(at)).map(Map.Entry::getKey).toList();
				defaultBranch = same.contains("main") ? "main" : same.contains("master") ? "master"
						: same.isEmpty() ? null : same.get(0);
			}
			String main = defaultBranch;
			branches.sort((a, b) -> a.equals(main) ? -1 : b.equals(main) ? 1 : a.compareTo(b));
			tags.sort(Comparator.reverseOrder());
			return new RemoteRefs(defaultBranch, branches, tags.size() > MAX_TAGS ? tags.subList(0, MAX_TAGS) : tags);
		}
		catch (GitAPIException | RuntimeException ex) {
			throw explain(ex, location, null, token != null);
		}
	}

	/** Tags are listed newest-named first and at most this many (a large project has thousands). */
	static final int MAX_TAGS = 100;

	/**
	 * GitHub, GitLab and Bitbucket take a token as the password with any user name. Only for https: an ssh address
	 * has its own keys, and a token sent over plain http would be readable.
	 */
	public static CredentialsProvider credentials(String location, String token) {
		if (token == null || token.isBlank() || !location.startsWith("https://")) {
			return null;
		}
		return new UsernamePasswordCredentialsProvider("x-access-token", token.strip());
	}

	/** A failure the user can act on, without the token or anything else the library put in the message. */
	public static RuntimeException explain(Exception ex, String location, String ref, boolean hadToken) {
		String text = String.valueOf(ex.getMessage()).toLowerCase(Locale.ROOT);
		if (ex instanceof RepoAccessException || ex instanceof IllegalArgumentException) {
			return (RuntimeException) ex;
		}
		if (text.contains("not authorized") || text.contains("authentication is required") || text.contains("401")
				|| text.contains("403") || text.contains("auth") && text.contains("fail")) {
			return new RepoAccessException(hadToken
					? "The access token was refused, or it cannot read this repository. Check the token and its "
							+ "read access to the repository's contents."
					: "This repository needs an access token (it is private, or the address is wrong). Add a token "
							+ "with read access when you index it.",
					ex);
		}
		if (text.contains("not found") && text.contains("repository") || text.contains("404")) {
			return new RepoAccessException(hadToken
					? "The repository was not found with this token. Check the address and the token's access."
					: "The repository was not found. If it is private, add an access token.", ex);
		}
		if (ref != null && !ref.isBlank() && (text.contains(ref.toLowerCase(Locale.ROOT)) || text.contains("remote branch")
				|| text.contains("ref"))) {
			return new RepoAccessException("The repository has no branch or tag named \"" + ref.strip() + "\".", ex);
		}
		return ex instanceof RuntimeException runtime ? runtime : new RepoAccessException(
				"Could not read " + location + ": " + ex.getMessage(), ex);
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
		return location.startsWith("https://") || location.startsWith("http://") || location.startsWith("git@")
				|| location.startsWith("file://");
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
