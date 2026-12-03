package dev.codebase.assistant;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.revwalk.RevCommit;

/** A Git repository in a test folder, with commits at chosen times by chosen authors. */
public final class GitFixture implements AutoCloseable {

	private final Path root;

	private final Git git;

	private Instant clock = Instant.parse("2025-01-01T10:00:00Z");

	private GitFixture(Path root, Git git) {
		this.root = root;
		this.git = git;
	}

	public static GitFixture init(Path root) throws GitAPIException {
		return new GitFixture(root, Git.init().setDirectory(root.toFile()).setInitialBranch("main").call());
	}

	public Path root() {
		return root;
	}

	public Git git() {
		return git;
	}

	public GitFixture write(String path, String content) throws IOException {
		Path file = root.resolve(path);
		Files.createDirectories(file.getParent());
		Files.writeString(file, content);
		return this;
	}

	public GitFixture delete(String path) throws IOException {
		Files.delete(root.resolve(path));
		return this;
	}

	/** Commits every change (new, changed and deleted files) one day after the previous commit. */
	public RevCommit commit(String message, String author) throws GitAPIException {
		git.add().addFilepattern(".").call();
		git.add().setUpdate(true).addFilepattern(".").call();
		clock = clock.plusSeconds(86_400);
		PersonIdent ident = new PersonIdent(author, author.toLowerCase() + "@example.com", clock, ZoneOffset.UTC);
		return git.commit().setMessage(message).setAuthor(ident).setCommitter(ident).call();
	}

	public GitFixture branch(String name) throws GitAPIException {
		git.checkout().setCreateBranch(true).setName(name).call();
		return this;
	}

	public GitFixture checkout(String name) throws GitAPIException {
		git.checkout().setName(name).call();
		return this;
	}

	@Override
	public void close() {
		git.close();
	}

}
