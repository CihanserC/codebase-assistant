package dev.codebase.assistant.history;

import java.io.IOException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import dev.codebase.assistant.graph.CallGraphBuilder.Method;
import dev.codebase.assistant.history.Hotspots.Report;
import dev.codebase.assistant.ingestion.CodeModel;
import dev.codebase.assistant.source.RepoSource;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Reads the hotspots of a source from its Git history and keeps the last report. */
@Service
public class HotspotService {

	private static final Logger log = LoggerFactory.getLogger(HotspotService.class);

	/** A stored report and when it was made. */
	public record Stored(Report report, OffsetDateTime builtAt) {
	}

	private final GitRepositories git;

	private final JdbcClient jdbc;

	private final JsonMapper json = JsonMapper.builder().build();

	private final int maxCommits;

	private final int maxFiles;

	private final long maxFileBytes;

	public HotspotService(GitRepositories git, JdbcClient jdbc,
			@Value("${assistant.history.max-commits:3000}") int maxCommits,
			@Value("${assistant.ingestion.max-files}") int maxFiles,
			@Value("${assistant.ingestion.max-file-bytes}") long maxFileBytes) {
		this.git = git;
		this.jdbc = jdbc;
		this.maxCommits = maxCommits;
		this.maxFiles = maxFiles;
		this.maxFileBytes = maxFileBytes;
	}

	/** @param months how far back to read; 0 for the whole history */
	public Report analyze(RepoSource source, int months) throws IOException, GitAPIException {
		long started = System.currentTimeMillis();
		try (Repository repository = git.open(source)) {
			ObjectId head = git.resolve(repository, source, null);
			Map<String, String> files = GitFiles.read(repository, head, maxFiles, maxFileBytes);
			Instant since = months > 0 ? OffsetDateTime.now(ZoneOffset.UTC).minusMonths(months).toInstant() : null;
			Churn.Result churn = Churn.of(repository, head, files.keySet(), since, maxCommits);
			Map<String, String> changedCode = new HashMap<>();
			churn.files().keySet().forEach(path -> {
				if (Hotspots.language(path) != null) {
					changedCode.put(path, files.get(path));
				}
			});
			// The methods of the code as it is at that commit, which may be newer than the indexed one
			Map<String, List<Method>> methods = new HashMap<>();
			for (Method method : CodeModel.of(changedCode).calls().methods()) {
				methods.computeIfAbsent(method.path(), key -> new ArrayList<>()).add(method);
			}
			Report report = new Report(source.ref() != null ? source.ref() : repository.getBranch(), head.getName(), months, churn.commits(),
					churn.truncated(), churn.from(), churn.to(), churn.authors(), churn.files().size(),
					Hotspots.rank(churn.files(), files, methods));
			save(source.id(), report);
			log.info("Hotspots of {}: {} commits, {} changed files in {} ms", source.name(), churn.commits(),
					churn.files().size(), System.currentTimeMillis() - started);
			return report;
		}
	}

	public Optional<Stored> find(long sourceId) {
		return jdbc.sql("SELECT data::text AS data, built_at FROM repo_hotspots WHERE source_id = ?")
			.param(sourceId)
			.query((rs, row) -> new Stored(json.readValue(rs.getString("data"), Report.class),
					rs.getObject("built_at", OffsetDateTime.class)))
			.optional();
	}

	private void save(long sourceId, Report report) {
		jdbc.sql("""
				INSERT INTO repo_hotspots (source_id, data, built_at) VALUES (?, ?::jsonb, now())
				ON CONFLICT (source_id) DO UPDATE SET data = EXCLUDED.data, built_at = EXCLUDED.built_at""")
			.params(sourceId, json.writeValueAsString(report))
			.update();
	}

}
