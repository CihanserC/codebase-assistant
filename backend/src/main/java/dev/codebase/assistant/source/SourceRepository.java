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

	public List<RepoSource> findAll() {
		return jdbc.sql("SELECT * FROM repo_source ORDER BY created_at DESC").query(RepoSource.class).list();
	}

	public Optional<RepoSource> findById(long id) {
		return jdbc.sql("SELECT * FROM repo_source WHERE id = ?").param(id).query(RepoSource.class).optional();
	}

	public Optional<RepoSource> findByLocation(String location) {
		return jdbc.sql("SELECT * FROM repo_source WHERE location = ?").param(location).query(RepoSource.class).optional();
	}

	public long insert(String name, String location) {
		return jdbc.sql("INSERT INTO repo_source (name, location, status) VALUES (?, ?, ?) RETURNING id")
			.params(name, location, SourceStatus.PENDING.name())
			.query(Long.class)
			.single();
	}

	/**
	 * Claims the source for indexing in one statement, so two requests at the same time cannot both start a job.
	 *
	 * @return false if the source is already being indexed (or does not exist)
	 */
	public boolean markIndexing(long id) {
		return jdbc
			.sql("UPDATE repo_source SET status = ?, error = NULL, file_count = 0, chunk_count = 0 "
					+ "WHERE id = ? AND status <> ?")
			.params(SourceStatus.INDEXING.name(), id, SourceStatus.INDEXING.name())
			.update() == 1;
	}

	public void updateProgress(long id, int fileCount, int chunkCount) {
		jdbc.sql("UPDATE repo_source SET file_count = ?, chunk_count = ? WHERE id = ?")
			.params(fileCount, chunkCount, id)
			.update();
	}

	public void markReady(long id, int fileCount, int chunkCount) {
		jdbc.sql("UPDATE repo_source SET status = ?, file_count = ?, chunk_count = ?, indexed_at = now() WHERE id = ?")
			.params(SourceStatus.READY.name(), fileCount, chunkCount, id)
			.update();
	}

	public void markFailed(long id, String error) {
		jdbc.sql("UPDATE repo_source SET status = ?, error = ? WHERE id = ?")
			.params(SourceStatus.FAILED.name(), error, id)
			.update();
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
