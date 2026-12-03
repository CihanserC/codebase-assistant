package dev.codebase.assistant.ingestion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import dev.codebase.assistant.GitFixture;
import dev.codebase.assistant.ingestion.RepoLoader.RemoteRefs;
import org.eclipse.jgit.api.errors.TransportException;

import dev.codebase.assistant.ingestion.RepoLoader.FileList;
import dev.codebase.assistant.ingestion.RepoLoader.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RepoLoaderTest {

	private final RepoLoader loader = new RepoLoader();

	@TempDir
	Path root;

	private void write(String path, String content) throws IOException {
		Path file = root.resolve(path);
		Files.createDirectories(file.getParent());
		Files.writeString(file, content);
	}

	private List<String> names(FileList list) {
		return list.files().stream().map(file -> root.relativize(file).toString().replace('\\', '/')).toList();
	}

	@Test
	void indexesBuildScriptsAndMoreLanguages() throws IOException {
		write("build.gradle.kts", "plugins {}");
		write("Makefile", "all:");
		write("src/lib.rs", "fn main() {}");
		write("web/App.vue", "<template/>");
		write("web/index.mjs", "export {}");
		write("Cargo.lock", "lock");
		write("logo.png", "binary");
		write("node_modules/pkg/index.js", "ignored");

		FileList list = loader.listFiles(root, 100, 10_000);

		assertThat(names(list)).containsExactlyInAnyOrder("build.gradle.kts", "Makefile", "src/lib.rs", "web/App.vue",
				"web/index.mjs");
		assertThat(list.skipped()).isZero();
	}

	@Test
	void countsTheFilesLeftOutByTheLimitInAFixedOrder() throws IOException {
		write("b/two.ts", "2");
		write("a/one.ts", "1");
		write("readme.md", "0");
		write("c/three.ts", "3");

		FileList list = loader.listFiles(root, 2, 10_000);

		// The files of a folder come before its subfolders, and both are sorted
		assertThat(names(list)).containsExactly("readme.md", "a/one.ts");
		assertThat(list.skipped()).isEqualTo(2);
	}

	@Test
	void largeFilesAreNotCountedAsSkipped() throws IOException {
		write("small.ts", "x");
		write("large.ts", "x".repeat(200));

		FileList list = loader.listFiles(root, 100, 100);

		assertThat(names(list)).containsExactly("small.ts");
		assertThat(list.skipped()).isZero();
	}

	@Test
	void aFolderWithoutGitHasNoCommit() throws Exception {
		try (Workspace workspace = loader.open(root.toString())) {
			assertThat(workspace.commitSha()).isNull();
			assertThat(workspace.temporary()).isFalse();
		}
	}

	/** A "remote" with a default branch, another branch and two tags (one on an older commit). */
	private String remote(Path dir) throws Exception {
		try (GitFixture repo = GitFixture.init(dir)) {
			repo.write("App.java", "class App { /* one */ }").commit("One", "Ada");
			repo.git().tag().setName("v1.0").call();
			repo.write("App.java", "class App { /* two */ }").commit("Two", "Ada");
			repo.git().tag().setName("v2.0").call();
			repo.branch("feature").write("App.java", "class App { /* feature */ }").commit("Feature", "Ada");
			repo.checkout("main");
		}
		return dir.toUri().toString().replaceFirst("^file:/([^/])", "file:///$1");
	}

	private static String app(Workspace workspace) throws IOException {
		return Files.readString(workspace.root().resolve("App.java"));
	}

	@Test
	void aGitUrlIsClonedOnTheChosenBranchOrTag(@TempDir Path dir) throws Exception {
		String url = remote(dir);

		try (Workspace workspace = loader.open(url)) {
			assertThat(app(workspace)).contains("two");
		}
		try (Workspace workspace = loader.open(url, "feature", null)) {
			assertThat(app(workspace)).contains("feature");
			assertThat(workspace.commitSha()).isNotNull();
		}
		try (Workspace workspace = loader.open(url, "v1.0", null)) {
			assertThat(app(workspace)).contains("one");
		}
		assertThatThrownBy(() -> loader.open(url, "nope", null)).isInstanceOf(RepoLoader.RepoAccessException.class)
			.hasMessageContaining("no branch or tag named \"nope\"");
	}

	@Test
	void theBranchesAndTagsOfARemoteAreListedWithoutCloning(@TempDir Path dir) throws Exception {
		RemoteRefs refs = loader.remoteRefs(remote(dir), null);

		assertThat(refs.defaultBranch()).isEqualTo("main");
		assertThat(refs.branches()).containsExactly("main", "feature");
		assertThat(refs.tags()).containsExactly("v2.0", "v1.0");
		assertThatThrownBy(() -> loader.remoteRefs(root.toString(), null)).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void aLocalFolderIsIndexedAsItIsSoItTakesNoBranch() {
		assertThatThrownBy(() -> loader.open(root.toString(), "main", null)).isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("only be chosen for a Git URL");
	}

	@Test
	void aTokenIsOnlySentOverHttps() {
		assertThat(RepoLoader.credentials("https://github.com/acme/private.git", "ghp_secret")).isNotNull();
		assertThat(RepoLoader.credentials("http://git.local/acme/private.git", "ghp_secret")).isNull();
		assertThat(RepoLoader.credentials("git@github.com:acme/private.git", "ghp_secret")).isNull();
		assertThat(RepoLoader.credentials("https://github.com/acme/public.git", " ")).isNull();
		assertThat(RepoLoader.credentials("https://github.com/acme/public.git", null)).isNull();
	}

	@Test
	void aFailedCloneSaysWhatToDoWithoutRevealingTheToken() {
		String url = "https://github.com/acme/private.git";
		var auth = new TransportException(url + ": Authentication is required but no CredentialsProvider has been registered");

		assertThat(RepoLoader.explain(auth, url, null, false)).isInstanceOf(RepoLoader.RepoAccessException.class)
			.hasMessageContaining("needs an access token");
		assertThat(RepoLoader.explain(new TransportException(url + ": not authorized"), url, null, true))
			.hasMessageContaining("token was refused")
			.hasMessageNotContaining("ghp_");
		assertThat(RepoLoader.explain(new TransportException(url + ": 404 Not Found"), url, null, false))
			.hasMessageContaining("If it is private, add an access token");
	}

}
