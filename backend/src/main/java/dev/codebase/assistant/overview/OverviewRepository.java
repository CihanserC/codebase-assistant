package dev.codebase.assistant.overview;

import java.time.OffsetDateTime;
import java.util.Optional;

import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Stores the {@link Overview} of a source as JSON. */
@Repository
public class OverviewRepository {

	/** A stored overview and when it was built. */
	public record Stored(Overview overview, OffsetDateTime builtAt) {
	}

	private final JdbcClient jdbc;

	private final JsonMapper json = JsonMapper.builder().build();

	public OverviewRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public void save(long sourceId, Overview overview) {
		jdbc.sql("""
				INSERT INTO repo_overview (source_id, data, built_at) VALUES (?, ?::jsonb, now())
				ON CONFLICT (source_id) DO UPDATE SET data = EXCLUDED.data, built_at = EXCLUDED.built_at""")
			.params(sourceId, json.writeValueAsString(overview))
			.update();
	}

	public Optional<Stored> find(long sourceId) {
		return jdbc.sql("SELECT data::text AS data, built_at FROM repo_overview WHERE source_id = ?")
			.param(sourceId)
			.query((rs, row) -> new Stored(json.readValue(rs.getString("data"), Overview.class),
					rs.getObject("built_at", OffsetDateTime.class)))
			.optional();
	}

}
