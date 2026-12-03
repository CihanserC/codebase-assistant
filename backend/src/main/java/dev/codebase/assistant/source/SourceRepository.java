package dev.codebase.assistant.source;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class SourceRepository {

	private final JdbcClient jdbc;

	public SourceRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** Every column but the access token, which only {@link #accessToken} reads. */
	private static final String COLUMNS = "id, name, location, status, file_count, chunk_count, error, created_at, "
			+ "indexed_at, commit_sha, skipped_files, graph_built_at, index_run, ref, (access_token IS NOT NULL) AS has_token";

	public List<RepoSource> findAll() {
		return jdbc.sql("SELECT " + COLUMNS + " FROM repo_source ORDER BY created_at DESC").query(RepoSource.class).list();
	}

	public Optional<RepoSource> findById(long id) {
		return jdbc.sql("SELECT " + COLUMNS + " FROM repo_source WHERE id = ?").param(id).query(RepoSource.class).optional();
	}

	/** The source of this location on this branch or tag (null: the default branch). */
	public Optional<RepoSource> findByLocation(String location, String ref) {
		return jdbc.sql("SELECT " + COLUMNS + " FROM repo_source WHERE location = ? AND COALESCE(ref, '') = ?")
			.params(location, ref == null ? "" : ref)
			.query(RepoSource.class)
			.optional();
	}

	public long insert(String name, String location, String ref, String accessToken) {
		return jdbc.sql("INSERT INTO repo_source (name, location, status, ref, access_token) VALUES (?, ?, ?, ?, ?) "
				+ "RETURNING id")
			.params(name, location, SourceStatus.PENDING.name(), ref, accessToken)
			.query(Long.class)
			.single();
	}

	/** The token of a private repository; null when there is none. Kept apart from {@link RepoSource}. */
	public String accessToken(long id) {
		return jdbc.sql("SELECT access_token FROM repo_source WHERE id = ?").param(id).query(String.class).optional()
			.orElse(null);
	}

	public void updateAccessToken(long id, String accessToken) {
		jdbc.sql("UPDATE repo_source SET access_token = ? WHERE id = ?").params(accessToken, id).update();
	}

	/**
	 * Claims the source for indexing in one statement, so two requests at the same time cannot both start a job. The
	 * counts are kept: the previous index stays searchable until the new one is complete.
	 *
	 * @return false if the source is already being indexed (or does not exist)
	 */
	public boolean markIndexing(long id) {
		return jdbc.sql("UPDATE repo_source SET status = ?, error = NULL WHERE id = ? AND status <> ?")
			.params(SourceStatus.INDEXING.name(), id, SourceStatus.INDEXING.name())
			.update() == 1;
	}

	/** Written when the files of a run are known, before the (slow) embedding starts. */
	public void markStarted(long id, String commitSha, int fileCount, int skippedFiles) {
		jdbc.sql("UPDATE repo_source SET commit_sha = ?, file_count = ?, chunk_count = 0, skipped_files = ? WHERE id = ?")
			.params(commitSha, fileCount, skippedFiles, id)
			.update();
	}

	public void updateProgress(long id, int fileCount, int chunkCount) {
		jdbc.sql("UPDATE repo_source SET file_count = ?, chunk_count = ? WHERE id = ?")
			.params(fileCount, chunkCount, id)
			.update();
	}

	/** The run's chunks become the live ones. */
	public void markReady(long id, String indexRun, int fileCount, int chunkCount) {
		jdbc.sql("UPDATE repo_source SET status = ?, index_run = ?, file_count = ?, chunk_count = ?, indexed_at = now() "
				+ "WHERE id = ?")
			.params(SourceStatus.READY.name(), indexRun, fileCount, chunkCount, id)
			.update();
	}

	/** The previous index (if any) stays live, so the counts are those of the previous run. */
	public void markFailed(long id, String error, int fileCount, int chunkCount, String commitSha) {
		jdbc.sql("UPDATE repo_source SET status = ?, error = ?, file_count = ?, chunk_count = ?, commit_sha = ? "
				+ "WHERE id = ?")
			.params(SourceStatus.FAILED.name(), error, fileCount, chunkCount, commitSha, id)
			.update();
	}

	public void markGraphBuilt(long id) {
		jdbc.sql("UPDATE repo_source SET graph_built_at = now() WHERE id = ?").param(id).update();
	}

	/** Jobs run in memory, so anything still "in progress" after a restart was interrupted. */
	public int failInterrupted() {
		return jdbc.sql("UPDATE repo_source SET status = ?, error = 'Interrupted by application restart' WHERE status IN (?, ?)")
			.params(SourceStatus.FAILED.name(), SourceStatus.PENDING.name(), SourceStatus.INDEXING.name())
			.update();
	}

	public void delete(long id) {
		jdbc.sql("DELETE FROM repo_source WHERE id = ?").param(id).update();
	}

}
