package dev.codebase.assistant.ingestion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import dev.codebase.assistant.ingestion.RepoLoader.FileList;
import dev.codebase.assistant.ingestion.RepoLoader.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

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

}
