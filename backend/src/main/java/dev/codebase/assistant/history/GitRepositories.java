package dev.codebase.assistant.history;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.codebase.assistant.ingestion.RepoLoader;
import dev.codebase.assistant.source.RepoSource;
import dev.codebase.assistant.source.SourceRepository;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;

/**
 * The Git history of a source, which indexing does not keep (a Git URL is cloned with depth 1 and deleted): a local
 * folder's own repository, or for a Git URL a bare mirror with every branch, kept in a cache folder and fetched again
 * when it is used after a while.
 */
@Component
public class GitRepositories {

	private static final Logger log = LoggerFactory.getLogger(GitRepositories.class);

	/** A mirror fetched less than this long ago is used as it is. */
	static final long FETCH_INTERVAL_MS = 60_000;

	/** "#12", "pull/12", "pr/12" or "!12": a pull (or merge) request of a GitHub-like host. */
	private static final Pattern PULL_REQUEST = Pattern.compile("(?:#|!|pulls?/|pr/)(\\d+)", Pattern.CASE_INSENSITIVE);

	/** A source whose location has no history to read. */
	public static class NoHistoryException extends RuntimeException {

		public NoHistoryException(String message) {
			super(message);
		}

	}

	/** A branch, tag or commit that the repository does not have. */
	public static class UnknownRefException extends RuntimeException {

		public UnknownRefException(String message) {
			super(message);
		}

	}

	private final Path cacheDir;

	/** One lock per mirror (several sources can share the mirror of a URL, each on its own branch). */
	private final Map<String, Object> locks = new ConcurrentHashMap<>();

	private final SourceRepository sources;

	private final Map<Long, Long> fetchedAt = new ConcurrentHashMap<>();

	public GitRepositories(SourceRepository sources, @Value("${assistant.git.cache-dir:}") String cacheDir) {
		this.sources = sources;
		this.cacheDir = cacheDir.isBlank() ? Path.of(System.getProperty("java.io.tmpdir"), "codebase-assistant-git")
				: Path.of(cacheDir);
	}

	/** The repository with its history; the caller closes it. */
	public Repository open(RepoSource source) throws IOException, GitAPIException {
		synchronized (locks.computeIfAbsent(source.location(), key -> new Object())) {
			if (RepoLoader.isGitUrl(source.location())) {
				return mirror(source.id(), source.location(), sources.accessToken(source.id()));
			}
			Path dir = Path.of(source.location());
			if (!Files.isDirectory(dir.resolve(".git"))) {
				throw new NoHistoryException(source.name() + " is a folder without Git history");
			}
			return new FileRepositoryBuilder().setGitDir(dir.resolve(".git").toFile()).setMustExist(true).build();
		}
	}

	/** Forgets the mirror of a deleted source. */
	public void delete(RepoSource source) {
		if (RepoLoader.isGitUrl(source.location())) {
			try {
				FileSystemUtils.deleteRecursively(mirrorDir(source.location()));
			}
			catch (IOException ex) {
				log.warn("Could not delete the Git mirror of {}: {}", source.name(), ex.getMessage());
			}
		}
		fetchedAt.remove(source.id());
	}

	Repository mirror(long id, String uri, String token) throws IOException, GitAPIException {
		Path dir = mirrorDir(uri);
		CredentialsProvider credentials = RepoLoader.credentials(uri, token);
		if (Files.isDirectory(dir.resolve("objects"))) {
			Repository repository = new FileRepositoryBuilder().setGitDir(dir.toFile()).setMustExist(true).build();
			long last = fetchedAt.getOrDefault(id, 0L);
			if (System.currentTimeMillis() - last > FETCH_INTERVAL_MS) {
				try (Git git = Git.wrap(repository)) {
					var fetch = git.fetch()
						.setRemote("origin")
						.setRefSpecs("+refs/heads/*:refs/heads/*", "+refs/tags/*:refs/tags/*")
						.setRemoveDeletedRefs(true);
					if (credentials != null) {
						fetch.setCredentialsProvider(credentials);
					}
					fetch.call();
					fetchedAt.put(id, System.currentTimeMillis());
				}
				catch (GitAPIException | RuntimeException ex) {
					// An offline machine still has the history it fetched before
					log.warn("Could not fetch {}: {}", uri, ex.getMessage());
				}
			}
			return repository;
		}
		Files.createDirectories(dir.getParent());
		log.info("Cloning the history of {}", uri);
		var clone = Git.cloneRepository().setURI(uri).setDirectory(dir.toFile()).setBare(true).setCloneAllBranches(true);
		if (credentials != null) {
			clone.setCredentialsProvider(credentials);
		}
		try (Git git = clone.call()) {
			fetchedAt.put(id, System.currentTimeMillis());
			return new FileRepositoryBuilder().setGitDir(dir.toFile()).setMustExist(true).build();
		}
		catch (GitAPIException | RuntimeException ex) {
			FileSystemUtils.deleteRecursively(dir);
			throw RepoLoader.explain(ex, uri, null, token != null);
		}
	}

	private Path mirrorDir(String uri) {
		return cacheDir.resolve(hash(uri));
	}

	/** The branches by name, the branch checked out (the default one) first. */
	public static List<String> branches(Repository repository) throws IOException {
		String current = repository.getBranch();
		List<String> names = new ArrayList<>();
		for (Ref ref : repository.getRefDatabase().getRefsByPrefix(Constants.R_HEADS)) {
			names.add(Repository.shortenRefName(ref.getName()));
		}
		names.sort((a, b) -> a.equals(current) ? -1 : b.equals(current) ? 1 : a.compareTo(b));
		return names;
	}

	/**
	 * The commit of a branch, tag, commit id or pull request ("#12"); a pull request of a mirrored repository is
	 * fetched first. Null or blank means the default branch.
	 */
	public ObjectId resolve(Repository repository, RepoSource source, String ref) throws IOException {
		if ((ref == null || ref.isBlank()) && source.ref() != null) {
			// A source indexed on a branch or tag reads that one's history
			return resolve(repository, source, source.ref());
		}
		if (ref == null || ref.isBlank()) {
			ObjectId head = repository.resolve(Constants.HEAD);
			if (head == null) {
				throw new UnknownRefException("The repository has no commits");
			}
			return head;
		}
		String name = ref.strip();
		Matcher pull = PULL_REQUEST.matcher(name);
		if (pull.matches()) {
			String local = "refs/pull/" + pull.group(1) + "/head";
			if (RepoLoader.isGitUrl(source.location())) {
				try (Git git = Git.wrap(repository)) {
					git.fetch().setRemote("origin").setRefSpecs("+" + local + ":" + local).call();
				}
				catch (GitAPIException | RuntimeException ex) {
					throw new UnknownRefException("Could not fetch pull request " + pull.group(1) + ": " + ex.getMessage());
				}
			}
			name = local;
		}
		for (String candidate : List.of(name, Constants.R_HEADS + name, Constants.R_REMOTES + "origin/" + name,
				Constants.R_TAGS + name)) {
			ObjectId id = repository.resolve(candidate + "^{commit}");
			if (id != null) {
				return id;
			}
		}
		throw new UnknownRefException("No branch, tag or commit named " + ref.strip());
	}

	private static String hash(String text) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest, 0, 12);
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}

}
