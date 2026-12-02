package dev.codebase.assistant.chat;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.codebase.assistant.chat.HybridRetriever.Hit;
import dev.codebase.assistant.chat.HybridRetriever.Match;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.ai.document.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Adds the types that the found code is built on, through the code graph: the supertype of a class, or the type
 * a service uses most. A question about "OwnerController" is often answered by "OwnerRepository" too, which the
 * search alone does not find because the question does not resemble it.
 */
@Component
public class GraphContext {

	private static final Logger log = LoggerFactory.getLogger(GraphContext.class);

	/** Only the best hits are followed; the others are less likely to be what the question is about. */
	static final int EXPANDED_HITS = 3;

	private final JdbcClient jdbc;

	private final int neighbors;

	private final JsonMapper json = JsonMapper.builder().build();

	public GraphContext(JdbcClient jdbc, @Value("${assistant.retrieval.graph-neighbors:2}") int neighbors) {
		this.jdbc = jdbc;
		this.neighbors = neighbors;
	}

	/** A type next to a found one: its file, and its name and qualified name to pick its chunk. */
	record Neighbor(String path, String name, String fqn) {
	}

	/** The hits, followed by up to {@code graph-neighbors} chunks of related types. Never fails the question. */
	public List<Hit> expand(List<Hit> hits) {
		if (neighbors <= 0 || hits.isEmpty()) {
			return hits;
		}
		try {
			List<Hit> result = new ArrayList<>(hits);
			Set<String> seenIds = new LinkedHashSet<>();
			hits.forEach(hit -> seenIds.add(hit.document().getId()));
			for (Map.Entry<String, Set<String>> source : pathsBySource(hits).entrySet()) {
				for (Neighbor neighbor : neighbors(source.getKey(), source.getValue())) {
					if (result.size() - hits.size() >= neighbors) {
						return result;
					}
					Document chunk = chunkOf(source.getKey(), neighbor);
					if (chunk != null && seenIds.add(chunk.getId())) {
						result.add(new Hit(chunk, null, Match.GRAPH));
					}
				}
			}
			return result;
		}
		catch (RuntimeException ex) {
			log.warn("Could not add related types from the code graph: {}", ex.getMessage());
			return hits;
		}
	}

	/** The files of the best hits, by source id; all files of the hits are excluded from the neighbors. */
	static Map<String, Set<String>> pathsBySource(List<Hit> hits) {
		Map<String, Set<String>> paths = new LinkedHashMap<>();
		for (Hit hit : hits.subList(0, Math.min(EXPANDED_HITS, hits.size()))) {
			Object sourceId = hit.document().getMetadata().get("sourceId");
			Object path = hit.document().getMetadata().get("path");
			if (sourceId != null && path != null) {
				paths.computeIfAbsent(sourceId.toString(), key -> new LinkedHashSet<>()).add(path.toString());
			}
		}
		return paths;
	}

	/**
	 * Supertypes first, then the types used most often. Tests are neither followed nor added, and files that were
	 * already found are left out.
	 */
	private List<Neighbor> neighbors(String sourceId, Set<String> paths) {
		long id = Long.parseLong(sourceId);
		return jdbc.sql("""
				SELECT DISTINCT ON (t.path) t.path, t.name, t.fqn,
				       CASE e.kind WHEN 'extends' THEN 0 WHEN 'implements' THEN 1 ELSE 2 END AS rank, e.weight
				FROM code_node f
				JOIN code_edge e ON e.source_id = f.source_id AND e.from_fqn = f.fqn
				JOIN code_node t ON t.source_id = e.source_id AND t.fqn = e.to_fqn
				WHERE f.source_id = :id AND f.path IN (:paths) AND NOT f.is_test
				  AND t.path NOT IN (:paths) AND NOT t.is_test
				ORDER BY t.path, rank, e.weight DESC""")
			.param("id", id)
			.param("paths", List.copyOf(paths))
			.query((rs, row) -> new Ranked(new Neighbor(rs.getString("path"), rs.getString("name"), rs.getString("fqn")),
					rs.getInt("rank"), rs.getInt("weight")))
			.list()
			.stream()
			.sorted(Comparator.comparingInt(Ranked::rank).thenComparing(Ranked::weight, Comparator.reverseOrder()))
			.map(Ranked::neighbor)
			.toList();
	}

	/** DISTINCT ON keeps one row per file; this ranks the files across the whole result. */
	private record Ranked(Neighbor neighbor, int rank, int weight) {
	}

	/** The chunk that shows the type best: the type itself or its outline, else the first chunk of its file. */
	private Document chunkOf(String sourceId, Neighbor neighbor) {
		return jdbc.sql("""
				SELECT id::text AS id, content, metadata::text AS metadata
				FROM vector_store
				WHERE metadata->>'sourceId' = :sourceId AND metadata->>'path' = :path
				ORDER BY CASE WHEN metadata->>'symbol' IN (:name, :outline, :fqnOutline) THEN 0 ELSE 1 END,
				         (metadata->>'startLine')::int NULLS LAST
				LIMIT 1""")
			.param("sourceId", sourceId)
			.param("path", neighbor.path())
			.param("name", neighbor.name())
			.param("outline", neighbor.name() + " (outline)")
			.param("fqnOutline", neighbor.fqn() + " (outline)")
			.query((rs, row) -> Document.builder()
				.id(rs.getString("id"))
				.text(rs.getString("content"))
				.metadata(parseMetadata(rs.getString("metadata")))
				.build())
			.optional()
			.orElse(null);
	}

	private Map<String, Object> parseMetadata(String text) {
		try {
			return json.readValue(text, new TypeReference<Map<String, Object>>() {
			});
		}
		catch (Exception ex) {
			return Map.of();
		}
	}

}
