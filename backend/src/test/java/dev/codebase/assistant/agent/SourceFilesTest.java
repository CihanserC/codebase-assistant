package dev.codebase.assistant.agent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.IntStream;

import dev.codebase.assistant.GitFixture;
import dev.codebase.assistant.agent.SourceFiles.Slice;
import dev.codebase.assistant.history.GitRepositories;
import dev.codebase.assistant.source.RepoSource;
import dev.codebase.assistant.source.SourceRepository;
import dev.codebase.assistant.source.SourceStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class SourceFilesTest {

	@TempDir
	Path cache;

	private SourceFiles files() {
		return new SourceFiles(new GitRepositories(mock(SourceRepository.class), cache.toString()), 10_000);
	}

	private static RepoSource source(String location, String commit) {
		return new RepoSource(1, "shop", location, SourceStatus.READY, 0, 0, null, null, null, commit, 0, null, null,
				null, false);
	}

	private static String numbered(int from, int to) {
		return IntStream.rangeClosed(from, to).mapToObj(i -> "line " + i).reduce((a, b) -> a + "\n" + b).orElse("");
	}

	@Test
	void aRangeOfALocalFileIsReadWithItsLineNumbers(@TempDir Path folder) throws Exception {
		Files.createDirectories(folder.resolve("src"));
		Files.writeString(folder.resolve("src/App.java"), numbered(1, 500) + "\n");

		Slice slice = files().read(source(folder.toString(), null), "src/App.java", 10, 12);

		assertThat(slice.text()).isEqualTo("line 10\nline 11\nline 12");
		assertThat(slice.startLine()).isEqualTo(10);
		assertThat(slice.endLine()).isEqualTo(12);
		assertThat(slice.totalLines()).isEqualTo(500);
		assertThat(slice.numbered()).isEqualTo("10| line 10\n11| line 11\n12| line 12");
		// Slashes of any kind, a leading one, and "./" mean the same file
		assertThat(files().read(source(folder.toString(), null), "\\src\\.\\App.java", 1, 1).path()).isEqualTo("src/App.java");
	}

	@Test
	void oneReadIsAtMostTwoHundredAndFiftyLines(@TempDir Path folder) throws Exception {
		Files.writeString(folder.resolve("big.txt"), numbered(1, 1000));

		Slice whole = files().read(source(folder.toString(), null), "big.txt", null, null);
		assertThat(whole.startLine()).isEqualTo(1);
		assertThat(whole.endLine()).isEqualTo(SourceFiles.MAX_LINES);
		assertThat(files().read(source(folder.toString(), null), "big.txt", 990, 5000).endLine()).isEqualTo(1000);
		assertThatThrownBy(() -> files().read(source(folder.toString(), null), "big.txt", 1001, null))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("1000 lines");
	}

	@Test
	void nothingOutsideTheRepositoryOrOutsideWhatIsIndexedIsRead(@TempDir Path parent) throws Exception {
		Path folder = Files.createDirectories(parent.resolve("repo"));
		Files.writeString(parent.resolve("secret.txt"), "outside");
		Files.writeString(folder.resolve("a.png"), "binary-ish");
		Files.writeString(folder.resolve("package-lock.json"), "{}");
		Files.createDirectories(folder.resolve("node_modules/x"));
		Files.writeString(folder.resolve("node_modules/x/index.js"), "module.exports = 1");
		Files.writeString(folder.resolve("fine.md"), "# fine");
		Files.write(folder.resolve("blob.txt"), new byte[] { 'a', 0, 'b' });
		Files.writeString(folder.resolve("huge.txt"), "x".repeat(20_000));
		RepoSource source = source(folder.toString(), null);

		for (String path : new String[] { "../secret.txt", "src/../../secret.txt", "..", "/etc/passwd/../../x", "" }) {
			assertThatThrownBy(() -> files().read(source, path, null, null))
				.as(path).isInstanceOf(IllegalArgumentException.class);
		}
		assertThatThrownBy(() -> files().read(source, "a.png", null, null)).hasMessageContaining("not a file that is indexed");
		assertThatThrownBy(() -> files().read(source, "package-lock.json", null, null)).hasMessageContaining("not a file that is indexed");
		assertThatThrownBy(() -> files().read(source, "node_modules/x/index.js", null, null)).hasMessageContaining("not a file that is indexed");
		assertThatThrownBy(() -> files().read(source, "blob.txt", null, null)).hasMessageContaining("not a text file");
		assertThatThrownBy(() -> files().read(source, "huge.txt", null, null)).hasMessageContaining("larger than");
		assertThatThrownBy(() -> files().read(source, "missing.md", null, null)).hasMessageContaining("No file missing.md in shop");
		assertThatThrownBy(() -> files().read(source, "", null, null)).hasMessageContaining("path of a file");
		assertThat(files().read(source, "fine.md", null, null).text()).isEqualTo("# fine");
	}

	@Test
	void aLinkThatLeadsOutOfTheFolderIsRefused(@TempDir Path parent) throws Exception {
		Path folder = Files.createDirectories(parent.resolve("repo"));
		Files.writeString(parent.resolve("secret.md"), "outside");
		try {
			Files.createSymbolicLink(folder.resolve("link.md"), parent.resolve("secret.md"));
		}
		catch (UnsupportedOperationException | java.io.IOException | SecurityException ex) {
			return; // no permission to make links here (Windows without developer mode): nothing to check
		}

		assertThatThrownBy(() -> files().read(source(folder.toString(), null), "link.md", null, null))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("cannot leave the repository");
	}

	@Test
	void aGitSourceIsReadAsItWasIndexedNotAsItIsNow(@TempDir Path remote) throws Exception {
		String indexed;
		try (GitFixture git = GitFixture.init(remote)) {
			git.write("src/Service.java", "class Service { /* indexed */ }\n");
			indexed = git.commit("Indexed", "Ada").getName();
			git.write("src/Service.java", "class Service { /* newer */ }\n").commit("Newer", "Ada");
		}
		String url = remote.toUri().toString().replaceFirst("^file:/([^/])", "file:///$1");
		SourceFiles files = files();

		assertThat(files.read(source(url, indexed), "src/Service.java", null, null).text()).contains("indexed");
		// Without a commit, the default branch's
		assertThat(files.read(source(url, null), "src/Service.java", null, null).text()).contains("newer");
		assertThatThrownBy(() -> files.read(source(url, indexed), "src/Missing.java", null, null))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageContaining("No file src/Missing.java");
		assertThatThrownBy(() -> files.read(source(url, indexed), "../x", null, null))
			.isInstanceOf(IllegalArgumentException.class);
	}

}
