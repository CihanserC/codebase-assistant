package dev.codebase.assistant.changes;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.codebase.assistant.architecture.RuleRepository;
import dev.codebase.assistant.changes.ChangeAnalyzer.Analysis;
import dev.codebase.assistant.changes.ChangeAnalyzer.FileDiff;
import dev.codebase.assistant.history.GitFiles;
import dev.codebase.assistant.history.GitRepositories;
import dev.codebase.assistant.history.GitRepositories.UnknownRefException;
import dev.codebase.assistant.history.HotspotService;
import dev.codebase.assistant.history.Hotspots;
import dev.codebase.assistant.ingestion.RepoLoader;
import dev.codebase.assistant.source.RepoSource;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.diff.Edit;
import org.eclipse.jgit.diff.RawTextComparator;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.revwalk.filter.RevFilter;
import org.eclipse.jgit.util.io.DisabledOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Compares two branches, tags, commits or a pull request of a source through its Git history. */
@Service
public class ChangeService {

	private static final Logger log = LoggerFactory.getLogger(ChangeService.class);

	/** A file of the last hotspot report counts as a hotspot from this score on (the most changed and complex is 1). */
	static final double HOTSPOT_SCORE = 0.1;

	/** The commits of a change that are listed (all are counted). */
	static final int LISTED_COMMITS = 50;

	/** The branches of a repository, the default one first. */
	public record Refs(String defaultBranch, List<String> branches) {
	}

	public record Side(String ref, String sha) {
	}

	public record CommitInfo(String sha, String message, String author, Instant when) {
	}

	/**
	 * @param mergeBase where the head branched off from the base; the change is what the head did since then, so
	 * newer commits of the base are not part of it
	 * @param commits the head's commits since the merge base, newest first; commitCount counts them all
	 */
	public record ChangeReport(Side base, Side head, String mergeBase, int commitCount, List<CommitInfo> commits,
			Analysis analysis) {
	}

	private final GitRepositories git;

	private final RuleRepository rules;

	private final HotspotService hotspots;

	private final int maxFiles;

	private final long maxFileBytes;

	public ChangeService(GitRepositories git, RuleRepository rules, HotspotService hotspots,
			@Value("${assistant.ingestion.max-files}") int maxFiles,
			@Value("${assistant.ingestion.max-file-bytes}") long maxFileBytes) {
		this.git = git;
		this.rules = rules;
		this.hotspots = hotspots;
		this.maxFiles = maxFiles;
		this.maxFileBytes = maxFileBytes;
	}

	public Refs refs(RepoSource source) throws IOException, GitAPIException {
		try (Repository repository = git.open(source)) {
			// A source on a tag has no branch of that name: the tag is offered next to the branches
			String main = source.ref() != null ? source.ref() : repository.getBranch();
			List<String> branches = new ArrayList<>(GitRepositories.branches(repository));
			if (!branches.contains(main)) {
				branches.add(0, main);
			}
			return new Refs(main, branches);
		}
	}

	/** @param base null or blank for the default branch */
	public ChangeReport compare(RepoSource source, String base, String head) throws IOException, GitAPIException {
		if (head == null || head.isBlank()) {
			throw new UnknownRefException("Name the branch, tag, commit or pull request to compare");
		}
		long started = System.currentTimeMillis();
		try (Repository repository = git.open(source); RevWalk walk = new RevWalk(repository)) {
			ObjectId baseId = git.resolve(repository, source, base);
			ObjectId headId = git.resolve(repository, source, head);
			RevCommit baseCommit = walk.parseCommit(baseId);
			RevCommit headCommit = walk.parseCommit(headId);
			RevCommit mergeBase = mergeBase(repository, baseCommit, headCommit);

			int count = 0;
			List<CommitInfo> commits = new ArrayList<>();
			try (RevWalk log = new RevWalk(repository)) {
				log.markStart(log.parseCommit(headId));
				if (mergeBase != null) {
					log.markUninteresting(log.parseCommit(mergeBase));
				}
				for (RevCommit commit : log) {
					count++;
					if (commits.size() < LISTED_COMMITS) {
						commits.add(new CommitInfo(commit.getName(), commit.getShortMessage(),
								commit.getAuthorIdent().getName(), commit.getAuthorIdent().getWhenAsInstant()));
					}
				}
			}

			RevCommit from = mergeBase == null ? baseCommit : mergeBase;
			List<FileDiff> diffs = diff(repository, from, headCommit);
			Map<String, String> baseFiles = GitFiles.read(repository, from, maxFiles, maxFileBytes);
			Map<String, String> headFiles = GitFiles.read(repository, headCommit, maxFiles, maxFileBytes);
			Set<String> hot = new HashSet<>();
			hotspots.find(source.id())
				.ifPresent(stored -> stored.report()
					.hotspots()
					.stream()
					.filter(h -> h.score() >= HOTSPOT_SCORE)
					.map(Hotspots.Hotspot::path)
					.forEach(hot::add));
			Analysis analysis = ChangeAnalyzer.analyze(diffs, baseFiles, headFiles,
					rules.find(source.id()).map(RuleRepository.Stored::rules).orElse(null), hot);
			log.info("Compared {} {}..{}: {} files, {} methods in {} ms", source.name(),
					base == null || base.isBlank() ? baseId.getName().substring(0, 8) : base, head, diffs.size(),
					analysis.methods().size(), System.currentTimeMillis() - started);
			return new ChangeReport(new Side(base == null || base.isBlank() ? (source.ref() != null ? source.ref() : repository.getBranch()) : base.strip(),
					baseId.getName()), new Side(head.strip(), headId.getName()),
					mergeBase == null ? null : mergeBase.getName(), count, commits, analysis);
		}
	}

	private static RevCommit mergeBase(Repository repository, RevCommit a, RevCommit b) throws IOException {
		try (RevWalk walk = new RevWalk(repository)) {
			walk.setRevFilter(RevFilter.MERGE_BASE);
			walk.markStart(walk.parseCommit(a));
			walk.markStart(walk.parseCommit(b));
			return walk.next();
		}
	}

	/** The files that differ, with their changed lines; only files indexing would read. */
	static List<FileDiff> diff(Repository repository, RevCommit from, RevCommit to) throws IOException {
		List<FileDiff> diffs = new ArrayList<>();
		try (DiffFormatter formatter = new DiffFormatter(DisabledOutputStream.INSTANCE)) {
			formatter.setRepository(repository);
			formatter.setDiffComparator(RawTextComparator.DEFAULT);
			formatter.setDetectRenames(true);
			for (DiffEntry entry : formatter.scan(from.getTree(), to.getTree())) {
				boolean deleted = entry.getChangeType() == DiffEntry.ChangeType.DELETE;
				String path = deleted ? entry.getOldPath() : entry.getNewPath();
				if (!indexable(path)) {
					continue;
				}
				int added = 0;
				int removed = 0;
				List<int[]> newLines = new ArrayList<>();
				List<int[]> oldLines = new ArrayList<>();
				for (Edit edit : formatter.toFileHeader(entry).toEditList()) {
					added += edit.getLengthB();
					removed += edit.getLengthA();
					newLines.add(range(edit.getBeginB(), edit.getEndB()));
					oldLines.add(range(edit.getBeginA(), edit.getEndA()));
				}
				String change = switch (entry.getChangeType()) {
					case ADD -> "added";
					case DELETE -> "deleted";
					case RENAME -> "renamed";
					case COPY -> "copied";
					default -> "modified";
				};
				diffs.add(new FileDiff(path,
						entry.getChangeType() == DiffEntry.ChangeType.RENAME
								|| entry.getChangeType() == DiffEntry.ChangeType.COPY ? entry.getOldPath() : null,
						change, added, removed, newLines, oldLines));
			}
		}
		return diffs;
	}

	/** Edit positions are 0-based and the end is exclusive; an empty side (a pure insert or deletion) is the line
	 * before it, so a method that the lines were cut out of still counts as touched. */
	private static int[] range(int begin, int end) {
		return end > begin ? new int[] { begin + 1, end } : new int[] { Math.max(1, begin), Math.max(1, begin) + 1 };
	}

	private static boolean indexable(String path) {
		for (String segment : path.split("/")) {
			if (RepoLoader.isIgnoredDir(segment)) {
				return false;
			}
		}
		return RepoLoader.isIndexable(path.substring(path.lastIndexOf('/') + 1));
	}

}
