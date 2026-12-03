package dev.codebase.assistant.history;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import dev.codebase.assistant.GitFixture;
import dev.codebase.assistant.history.Churn.FileChurn;
import dev.codebase.assistant.history.Hotspots.Hotspot;
import dev.codebase.assistant.ingestion.CodeModel;
import dev.codebase.assistant.source.RepoSource;
import dev.codebase.assistant.source.SourceStatus;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class HotspotsTest {

	private static final String BILLING = """
			package shop;

			public class Billing {
			    public int price(int amount, boolean member) {
			        // if this were a comment it would not count: if while for
			        String text = "if (a && b) { while (true) }";
			        if (amount > 100 && member) {
			            return amount - 10;
			        }
			        for (int i = 0; i < 3; i++) {
			            amount += member ? 1 : 2;
			        }
			        return amount;
			    }

			    public int tax(int amount) {
			        return amount / 5;
			    }
			}
			""";

	@Test
	void complexityCountsDecisionPointsOutsideCommentsAndStrings() {
		// if, &&, for, ?: four decision points
		assertThat(Hotspots.complexity("Billing.java", BILLING)).isEqualTo(5);
		assertThat(Hotspots.complexity("billing.py", """
				def price(amount, member):
				    # if this were code
				    if amount > 100 and member:
				        return amount - 10
				    elif amount < 0:
				        raise ValueError("if not")
				    return [a for a in range(3) if a]
				""")).isEqualTo(6);
		// TypeScript optional properties, optional chaining and nullish values are not decisions
		assertThat(Hotspots.complexity("a.ts", "const x: { a?: string } = y?.z ?? w; const v = ok ? 1 : 2;"))
			.isEqualTo(2);
	}

	@Test
	void theHistoryIsCountedPerFileFollowingRenamesAndLeavingOutMerges(@TempDir Path dir) throws Exception {
		try (GitFixture repo = GitFixture.init(dir)) {
			repo.write("src/shop/Billing.java", BILLING).write("src/shop/Cart.java", "class Cart {}\n");
			repo.commit("Start", "Ada");
			repo.write("src/shop/Billing.java", BILLING.replace("amount / 5", "amount / 4")).commit("Tax", "Ada");
			repo.write("src/shop/Billing.java", BILLING.replace("amount / 5", "amount / 3")).commit("Tax again", "Bob");
			// Renamed, then changed under the new name: one file with all its history
			repo.delete("src/shop/Cart.java").write("src/shop/Basket.java", "class Cart {}\n").commit("Rename", "Bob");
			repo.write("src/shop/Basket.java", "class Cart { int items; }\n").commit("Items", "Bob");
			// A branch merged back: its commit counts, the merge commit does not
			repo.branch("feature").write("src/shop/Billing.java", BILLING.replace("amount / 5", "amount / 2"));
			repo.commit("Feature", "Cy");
			repo.checkout("main").write("README.md", "# Shop\n").commit("Readme", "Ada");
			repo.git().merge().include(repo.git().getRepository().resolve("feature")).setMessage("Merge").call();

			Repository git = repo.git().getRepository();
			ObjectId head = git.resolve("HEAD");
			Map<String, String> files = GitFiles.read(git, head, 100, 100_000);
			assertThat(files).containsKeys("src/shop/Billing.java", "src/shop/Basket.java", "README.md");

			Churn.Result churn = Churn.of(git, head, files.keySet(), null, 100);
			assertThat(churn.commits()).isEqualTo(7);
			assertThat(churn.authors()).isEqualTo(3);
			assertThat(churn.truncated()).isFalse();
			FileChurn billing = churn.files().get("src/shop/Billing.java");
			assertThat(billing.commits()).isEqualTo(4);
			assertThat(billing.authors()).isEqualTo(3);
			assertThat(billing.added()).isEqualTo(BILLING.split("\n").length + 3);
			assertThat(churn.files().get("src/shop/Basket.java").commits()).isEqualTo(3);
			assertThat(churn.files()).doesNotContainKey("src/shop/Cart.java");

			// The limit stops the walk, and says so
			Churn.Result recent = Churn.of(git, head, files.keySet(), null, 2);
			assertThat(recent.commits()).isEqualTo(2);
			assertThat(recent.truncated()).isTrue();
			// So does the date
			Instant lastDays = churn.to().minusSeconds(86_400 * 2 + 1);
			assertThat(Churn.of(git, head, files.keySet(), lastDays, 100).commits()).isEqualTo(3);

			List<Hotspot> hotspots = Hotspots.rank(churn.files(), files, Map.of());
			// Billing changes most and is the only complex file; the README is not code
			assertThat(hotspots).extracting(Hotspot::path).containsExactly("src/shop/Billing.java", "src/shop/Basket.java");
			assertThat(hotspots.get(0).score()).isEqualTo(1.0);
			assertThat(hotspots.get(0).complexity()).isEqualTo(4);
			assertThat(hotspots.get(1).score()).isZero();
		}
	}

	@Test
	void theWorstMethodComesFromTheCallGraph() {
		Map<String, String> files = Map.of("src/shop/Billing.java", BILLING);
		FileChurn churn = new FileChurn();
		churn.commits = 2;
		Map<String, List<dev.codebase.assistant.graph.CallGraphBuilder.Method>> methods = new java.util.HashMap<>();
		CodeModel.of(files).calls().methods().forEach(m -> methods.computeIfAbsent(m.path(), k -> new java.util.ArrayList<>()).add(m));

		Hotspot hotspot = Hotspots.rank(Map.of("src/shop/Billing.java", churn), files, methods).get(0);

		assertThat(hotspot.worstMethod().name()).isEqualTo("Billing.price(int, boolean)");
		assertThat(hotspot.worstMethod().line()).isEqualTo(4);
		assertThat(hotspot.worstMethod().complexity()).isEqualTo(5);
		assertThat(hotspot.lines()).isEqualTo(11);
	}

	@Test
	void aLocalFolderHasItsOwnHistoryAndRefsResolve(@TempDir Path dir, @TempDir Path cache) throws Exception {
		try (GitFixture repo = GitFixture.init(dir)) {
			repo.write("a.txt", "a").commit("First", "Ada");
			RevCommit second = repo.branch("feature").write("a.txt", "b").commit("Second", "Ada");
			repo.git().tag().setName("v1").call();
			repo.checkout("main");

			GitRepositories git = new GitRepositories(mock(dev.codebase.assistant.source.SourceRepository.class), cache.toString());
			RepoSource source = source(dir.toString());
			try (Repository repository = git.open(source)) {
				assertThat(GitRepositories.branches(repository)).containsExactly("main", "feature");
				assertThat(git.resolve(repository, source, "feature")).isEqualTo(second.getId());
				assertThat(git.resolve(repository, source, "v1")).isEqualTo(second.getId());
				assertThat(git.resolve(repository, source, second.getName().substring(0, 10))).isEqualTo(second.getId());
				assertThat(git.resolve(repository, source, null)).isEqualTo(repository.resolve("main"));
				assertThatThrownBy(() -> git.resolve(repository, source, "nope"))
					.isInstanceOf(GitRepositories.UnknownRefException.class);
			}
			assertThatThrownBy(() -> git.open(source(cache.toString())))
				.isInstanceOf(GitRepositories.NoHistoryException.class);
		}
	}

	@Test
	void aGitUrlIsMirroredWithEveryBranchAndFetchedAgain(@TempDir Path dir, @TempDir Path cache) throws Exception {
		try (GitFixture repo = GitFixture.init(dir)) {
			repo.write("a.txt", "a").commit("First", "Ada");
			repo.branch("feature").write("a.txt", "b").commit("Second", "Ada");
			repo.checkout("main");

			GitRepositories git = new GitRepositories(mock(dev.codebase.assistant.source.SourceRepository.class), cache.toString());
			String uri = dir.toUri().toString();
			try (Repository mirror = git.mirror(1, uri, null)) {
				assertThat(mirror.isBare()).isTrue();
				assertThat(GitRepositories.branches(mirror)).containsExactly("main", "feature");
			}
			// Opened again from the cache; a fetch within the interval is skipped, so the new commit shows later
			RevCommit third = repo.write("a.txt", "c").commit("Third", "Ada");
			try (Repository mirror = git.mirror(1, uri, null)) {
				assertThat(mirror.resolve("main")).isNotEqualTo(third.getId());
			}
			try (Repository mirror = git.mirror(2, uri, null)) {
				assertThat(mirror.resolve("main")).isEqualTo(third.getId());
			}
		}
	}

	private static RepoSource source(String location) {
		return new RepoSource(7, "shop", location, SourceStatus.READY, 0, 0, null, null, null, null, 0, null, null, null, false);
	}

}
