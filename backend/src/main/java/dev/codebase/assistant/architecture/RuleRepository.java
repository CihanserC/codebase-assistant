package dev.codebase.assistant.architecture;

import java.time.OffsetDateTime;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The architecture rules a repository's owner wrote, as the YAML text they wrote (comments included). */
@Repository
public class RuleRepository {

	public record Stored(String rules, OffsetDateTime updatedAt) {
	}

	private final JdbcClient jdbc;

	public RuleRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public Optional<Stored> find(long sourceId) {
		return jdbc.sql("SELECT rules, updated_at FROM architecture_rules WHERE source_id = ?")
			.param(sourceId)
			.query((rs, row) -> new Stored(rs.getString("rules"), rs.getObject("updated_at", OffsetDateTime.class)))
			.optional();
	}

	public void save(long sourceId, String rules) {
		jdbc.sql("""
				INSERT INTO architecture_rules (source_id, rules, updated_at) VALUES (?, ?, now())
				ON CONFLICT (source_id) DO UPDATE SET rules = EXCLUDED.rules, updated_at = EXCLUDED.updated_at""")
			.params(sourceId, rules)
			.update();
	}

	public void delete(long sourceId) {
		jdbc.sql("DELETE FROM architecture_rules WHERE source_id = ?").param(sourceId).update();
	}

}
