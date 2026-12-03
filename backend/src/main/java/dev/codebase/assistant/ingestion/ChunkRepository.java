package dev.codebase.assistant.ingestion;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Removes chunks from Spring AI's vector_store table. Every chunk carries the indexing run that wrote it, so a
 * re-index can write the new chunks next to the old ones and remove the old ones only once it has succeeded.
 */
@Repository
public class ChunkRepository {

	private final JdbcClient jdbc;

	public ChunkRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** Index for these deletes and for the keyword search's source filter; vector_store is created by Spring AI. */
	public void createSourceIndex() {
		jdbc.sql("CREATE INDEX IF NOT EXISTS vector_store_source ON vector_store ((metadata->>'sourceId'))").update();
	}

	public int deleteAll(long sourceId) {
		return jdbc.sql("DELETE FROM vector_store WHERE metadata->>'sourceId' = ?").param(String.valueOf(sourceId)).update();
	}

	/** The chunks of one run, e.g. of a re-index that failed. */
	public int deleteRun(long sourceId, String run) {
		return jdbc.sql("DELETE FROM vector_store WHERE metadata->>'sourceId' = ? AND metadata->>'indexRun' = ?")
			.params(String.valueOf(sourceId), run)
			.update();
	}

	/** Every chunk of the source that the given run did not write: the previous index, once the new one is live. */
	public int deleteOtherRuns(long sourceId, String run) {
		return jdbc
			.sql("DELETE FROM vector_store WHERE metadata->>'sourceId' = ? AND metadata->>'indexRun' IS DISTINCT FROM ?")
			.params(String.valueOf(sourceId), run)
			.update();
	}

	/**
	 * Chunks that are not of their source's live run: left behind by a re-index that the application's restart
	 * interrupted. Chunks written before runs existed have no run, like their source, and are kept.
	 */
	public int deleteStaleRuns() {
		return jdbc.sql("""
				DELETE FROM vector_store v USING repo_source s
				WHERE v.metadata->>'sourceId' = s.id::text
				  AND v.metadata->>'indexRun' IS DISTINCT FROM s.index_run""").update();
	}

}
