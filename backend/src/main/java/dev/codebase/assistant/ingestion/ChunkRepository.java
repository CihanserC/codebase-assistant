package dev.codebase.assistant.ingestion;

import java.util.HashMap;
import java.util.Map;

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

	/**
	 * The fingerprint of every file in a run, by path. Files indexed before fingerprints existed are left out, so
	 * they are embedded again.
	 */
	public Map<String, String> fileHashes(long sourceId, String run) {
		Map<String, String> hashes = new HashMap<>();
		jdbc.sql("""
				SELECT DISTINCT metadata->>'path' AS path, metadata->>'fileHash' AS hash FROM vector_store
				WHERE metadata->>'sourceId' = ? AND metadata->>'indexRun' = ? AND metadata->>'fileHash' IS NOT NULL""")
			.params(String.valueOf(sourceId), run)
			.query((rs, row) -> hashes.put(rs.getString("path"), rs.getString("hash")))
			.list();
		return hashes;
	}

	/**
	 * Copies the chunks of an unchanged file, with their embeddings, from the previous run into the new one: no call
	 * to the embedding model. A copy, not a move, so a run that fails later leaves the previous index complete.
	 *
	 * @return the number of chunks copied; 0 if the previous run no longer has the file with this fingerprint
	 */
	public int copyFile(long sourceId, String fromRun, String path, String fileHash, String toRun) {
		return jdbc.sql("""
				INSERT INTO vector_store (id, content, metadata, embedding)
				SELECT gen_random_uuid(), content,
				       jsonb_set(metadata::jsonb, '{indexRun}', to_jsonb(CAST(:toRun AS text)))::json, embedding
				FROM vector_store
				WHERE metadata->>'sourceId' = :source AND metadata->>'indexRun' = :fromRun
				  AND metadata->>'path' = :path AND metadata->>'fileHash' = :hash""")
			.param("toRun", toRun)
			.param("source", String.valueOf(sourceId))
			.param("fromRun", fromRun)
			.param("path", path)
			.param("hash", fileHash)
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
