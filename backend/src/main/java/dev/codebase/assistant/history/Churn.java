package dev.codebase.assistant.history;

import java.io.IOException;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.diff.Edit;
import org.eclipse.jgit.diff.RawTextComparator;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevSort;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.util.io.DisabledOutputStream;

/**
 * How often each file changed: walks the history back from a commit and counts, per file as it is named today, the
 * commits that touched it, the lines added and removed, and who made them. Renames are followed, merge commits are
 * left out (their changes are already counted in the commits of the merged branch), and so are the lines of a commit
 * that touches very many files (a reformat, a move, an import of vendored code), which would otherwise drown the rest.
 */
public final class Churn {

	/** A commit that touches more files than this still counts for each file, but not with its lines. */
	static final int BULK_COMMIT_FILES = 100;

	public static final class FileChurn {

		int commits;

		int added;

		int removed;

		final Set<String> authors = new HashSet<>();

		Instant lastChange;

		public int commits() {
			return commits;
		}

		public int added() {
			return added;
		}

		public int removed() {
			return removed;
		}

		public int authors() {
			return authors.size();
		}

		public Instant lastChange() {
			return lastChange;
		}

	}

	/**
	 * @param files by their path at the start commit; files that no longer exist there are left out
	 * @param commits the commits that were read (without merges)
	 * @param truncated whether the walk stopped at maxCommits before reaching the first commit or the since date
	 */
	public record Result(Map<String, FileChurn> files, int commits, boolean truncated, Instant from, Instant to,
			int authors) {
	}

	private Churn() {
	}

	/**
	 * @param existing the paths of the start commit; only they are counted
	 * @param since leave out older commits; null for the whole history
	 */
	public static Result of(Repository repository, ObjectId start, Set<String> existing, Instant since, int maxCommits)
			throws IOException {
		Map<String, FileChurn> files = new HashMap<>();
		// An older path -> the name it has at the start commit (filled when a rename is passed, walking back)
		Map<String, String> renamedTo = new HashMap<>();
		Set<String> authors = new HashSet<>();
		int commits = 0;
		boolean truncated = false;
		Instant from = null;
		Instant to = null;
		try (RevWalk walk = new RevWalk(repository);
				DiffFormatter diff = new DiffFormatter(DisabledOutputStream.INSTANCE)) {
			diff.setRepository(repository);
			diff.setDiffComparator(RawTextComparator.DEFAULT);
			diff.setDetectRenames(true);
			walk.sort(RevSort.COMMIT_TIME_DESC);
			walk.markStart(walk.parseCommit(start));
			for (RevCommit commit : walk) {
				Instant when = commit.getCommitterIdent().getWhenAsInstant();
				if (since != null && when.isBefore(since)) {
					break;
				}
				if (commit.getParentCount() > 1) {
					continue;
				}
				if (commits >= maxCommits) {
					truncated = true;
					break;
				}
				commits++;
				to = to == null ? when : to;
				from = when;
				String author = author(commit.getAuthorIdent());
				authors.add(author);
				ObjectId parent = commit.getParentCount() == 0 ? null : walk.parseCommit(commit.getParent(0)).getTree();
				List<DiffEntry> entries = diff.scan(parent, commit.getTree());
				boolean bulk = entries.size() > BULK_COMMIT_FILES;
				for (DiffEntry entry : entries) {
					String path = entry.getChangeType() == DiffEntry.ChangeType.DELETE ? entry.getOldPath()
							: entry.getNewPath();
					String current = renamedTo.getOrDefault(path, path);
					if (entry.getChangeType() == DiffEntry.ChangeType.RENAME) {
						renamedTo.put(entry.getOldPath(), current);
					}
					if (!existing.contains(current)) {
						continue;
					}
					FileChurn churn = files.computeIfAbsent(current, key -> new FileChurn());
					churn.commits++;
					churn.authors.add(author);
					if (churn.lastChange == null) {
						churn.lastChange = when;
					}
					if (!bulk) {
						for (Edit edit : diff.toFileHeader(entry).toEditList()) {
							churn.added += edit.getLengthB();
							churn.removed += edit.getLengthA();
						}
					}
				}
			}
		}
		return new Result(files, commits, truncated, from, to, authors.size());
	}

	/** The same person with different names on different machines is still one: by e-mail when there is one. */
	private static String author(PersonIdent ident) {
		String email = ident.getEmailAddress();
		return (email == null || email.isBlank() ? ident.getName() : email).toLowerCase(Locale.ROOT);
	}

}
