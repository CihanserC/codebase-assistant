package dev.codebase.assistant.chat;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Retrieval: vector search plus, when the question names identifiers, a full-text search, merged with Reciprocal
 * Rank Fusion.
 * <p>
 * Embeddings capture meaning, but are weak at exact names: "what does processCreationForm do?" may rank a similar
 * method of another class first. Postgres full-text search with the "simple" configuration keeps camelCase names as
 * one token ("processcreationform"), so it finds the chunk that contains exactly that name.
 */
@Component
public class HybridRetriever {

	private static final Logger log = LoggerFactory.getLogger(HybridRetriever.class);

	/** How a chunk was found. */
	public enum Match {

		SEMANTIC, KEYWORD, BOTH,

		/** Not found by the search: a type related to a found one, added through the code graph. */
		GRAPH

	}

	/** A retrieved chunk. similarity is null for chunks that only the keyword search found. */
	public record Hit(Document document, Double similarity, Match match) {
	}

	/** The usual constant of Reciprocal Rank Fusion; it damps the difference between the first few ranks. */
	static final int RRF_K = 60;

	private static final Pattern WORD = Pattern.compile("`([^`]+)`|[\\p{L}\\p{N}_]+");

	/** File extensions and similar words that would match half the repository. */
	private static final Set<String> TOO_COMMON = Set.of("java", "md", "xml", "yml", "yaml", "json", "properties",
			"sql", "html", "js", "ts", "tsx", "css", "kt", "py", "go", "cs", "src", "main", "test", "class", "public");

	private final VectorStore vectorStore;

	private final JdbcClient jdbc;

	private final JsonMapper json = JsonMapper.builder().build();

	private final int topK;

	private final double similarityThreshold;

	private final boolean hybrid;

	public HybridRetriever(VectorStore vectorStore, JdbcClient jdbc, @Value("${assistant.retrieval.top-k}") int topK,
			@Value("${assistant.retrieval.similarity-threshold}") double similarityThreshold,
			@Value("${assistant.retrieval.hybrid}") boolean hybrid) {
		this.vectorStore = vectorStore;
		this.jdbc = jdbc;
		this.topK = topK;
		this.similarityThreshold = similarityThreshold;
		this.hybrid = hybrid;
	}

	/** The full-text index; vector_store is created by Spring AI, so it is added once the application runs. */
	@EventListener(ApplicationReadyEvent.class)
	public void createFullTextIndex() {
		jdbc.sql("CREATE INDEX IF NOT EXISTS vector_store_content_fts ON vector_store "
				+ "USING gin (to_tsvector('simple', content))").update();
	}

	/** Uses the configured mode (hybrid or vector only). */
	public List<Hit> search(String question, Long sourceId) {
		return search(question, sourceId, hybrid);
	}

	/**
	 * The best topK chunks. Empty when no chunk is semantically similar enough: keyword matches alone never make a
	 * question answerable, so the "not found" guardrail still works.
	 */
	public List<Hit> search(String question, Long sourceId, boolean useKeywords) {
		int candidates = topK * 2;
		SearchRequest.Builder search = SearchRequest.builder()
			.query(question)
			.topK(candidates)
			.similarityThreshold(similarityThreshold);
		if (sourceId != null) {
			search.filterExpression("sourceId == '" + sourceId + "'");
		}
		List<Document> semantic = vectorStore.similaritySearch(search.build());
		if (semantic.isEmpty()) {
			return List.of();
		}

		List<String> terms = useKeywords ? identifiers(question) : List.of();
		List<Document> keyword = terms.isEmpty() ? List.of() : keywordSearch(terms, sourceId, candidates);
		List<Hit> hits = fuse(semantic, keyword, topK);
		if (!keyword.isEmpty()) {
			log.info("Hybrid search: {} semantic, {} keyword candidates, terms={}", semantic.size(), keyword.size(),
					terms.size());
		}
		return hits;
	}

	/**
	 * Words of the question that look like names in code: camelCase and PascalCase with several humps, snake_case,
	 * a capitalized word that does not start the sentence ("what does Owner do?"), and anything in backticks.
	 * Qualified names are split ("Owner#getPets" -> Owner, getPets). Returned in lower case, as tsquery terms.
	 */
	static List<String> identifiers(String question) {
		// Strong: camelCase, snake_case, a single name in backticks. Weak: a capitalized word such as "Owner",
		// which is common in a code base ("owner" is in half of PetClinic) and would push the specific name down.
		// Weak terms are only used when the question has no strong one.
		Set<String> strong = new LinkedHashSet<>();
		Set<String> weak = new LinkedHashSet<>();
		Matcher matcher = WORD.matcher(question);
		boolean first = true;
		while (matcher.find()) {
			if (matcher.group(1) != null) {
				// `Owner.getPets()` -> getpets (strong), owner (weak)
				String[] parts = matcher.group(1).split("[^\\p{L}\\p{N}_]+");
				for (String part : parts) {
					boolean single = parts.length == 1;
					addTerm(single || isStrong(part) ? strong : weak, part);
				}
			}
			else {
				String word = matcher.group();
				if (isStrong(word)) {
					addTerm(strong, word);
				}
				else if (!first && word.matches("\\p{Lu}\\p{Ll}+\\p{N}*") && word.length() > 2) {
					addTerm(weak, word);
				}
			}
			first = false;
		}
		return new ArrayList<>(strong.isEmpty() ? weak : strong);
	}

	private static boolean isStrong(String word) {
		boolean camel = word.matches(".*\\p{Ll}\\p{Lu}.*");
		boolean snake = word.matches("\\p{L}+_[\\p{L}\\p{N}_]*");
		return camel || snake;
	}

	private static void addTerm(Set<String> terms, String word) {
		String term = word.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}_]", "");
		if (term.length() > 1 && !TOO_COMMON.contains(term)) {
			terms.add(term);
		}
	}

	/**
	 * Chunks containing any of the terms. Chunks that define a name come before chunks that only use it: a hook
	 * called in thirty components would otherwise push its own definition out of the candidates.
	 */
	private List<Document> keywordSearch(List<String> terms, Long sourceId, int limit) {
		String sql = """
				SELECT id::text AS id, content, metadata::text AS metadata
				FROM vector_store
				WHERE to_tsvector('simple', content) @@ to_tsquery('simple', :query)
				  AND (:sourceId IS NULL OR metadata->>'sourceId' = :sourceId)
				ORDER BY content ~* :definition DESC,
				         ts_rank_cd(to_tsvector('simple', content), to_tsquery('simple', :query)) DESC
				LIMIT :limit""";
		try {
			return jdbc.sql(sql)
				.param("query", String.join(" | ", terms))
				.param("definition", definitionPattern(terms))
				.param("sourceId", sourceId == null ? null : sourceId.toString())
				.param("limit", limit)
				.query((rs, row) -> Document.builder()
					.id(rs.getString("id"))
					.text(rs.getString("content"))
					.metadata(parseMetadata(rs.getString("metadata")))
					.build())
				.list();
		}
		catch (RuntimeException ex) {
			// Keyword search is an extra: if it fails, the semantic results still answer the question
			log.warn("Keyword search failed: {}", ex.getMessage());
			return List.of();
		}
	}

	/**
	 * A Postgres regular expression (case-insensitive) for a definition of one of the terms: after a declaring
	 * keyword ("function loadManifest", "class Owner", "const useStore"), or a signature followed by a body
	 * ("processCreationForm(Owner owner, BindingResult result) {", "lampsFor(car: Car): Lamp[] {"). A call such
	 * as "loadManifest(url);" does not match. The terms hold only letters, digits and underscores (see addTerm).
	 */
	static String definitionPattern(List<String> terms) {
		String names = "(" + String.join("|", terms) + ")";
		return "(function|class|interface|enum|record|struct|trait|def|fn|func|fun|type|const|let|var)\\s+" + names
				+ "\\M|\\m" + names + "\\s*(<[^>]*>)?\\s*\\([^;{}()]*\\)\\s*(\\{|throws|:|=>)";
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

	/**
	 * Reciprocal Rank Fusion: every list adds 1 / (k + rank) for each chunk it contains. Chunks that both searches
	 * found rise to the top; a chunk only one of them found keeps a fair place, whatever the scale of its score.
	 */
	static List<Hit> fuse(List<Document> semantic, List<Document> keyword, int limit) {
		Map<String, Double> scores = new LinkedHashMap<>();
		Map<String, Document> byId = new LinkedHashMap<>();
		Map<String, Double> similarity = new LinkedHashMap<>();
		for (int i = 0; i < semantic.size(); i++) {
			Document document = semantic.get(i);
			scores.merge(document.getId(), 1.0 / (RRF_K + i + 1), Double::sum);
			byId.put(document.getId(), document);
			similarity.put(document.getId(), document.getScore());
		}
		Set<String> keywordIds = new LinkedHashSet<>();
		for (int i = 0; i < keyword.size(); i++) {
			Document document = keyword.get(i);
			scores.merge(document.getId(), 1.0 / (RRF_K + i + 1), Double::sum);
			byId.putIfAbsent(document.getId(), document);
			keywordIds.add(document.getId());
		}
		return scores.entrySet()
			.stream()
			.sorted(Map.Entry.<String, Double>comparingByValue(Comparator.reverseOrder()))
			.limit(limit)
			.map(entry -> {
				String id = entry.getKey();
				boolean bySemantic = similarity.containsKey(id);
				boolean byKeyword = keywordIds.contains(id);
				Match match = bySemantic && byKeyword ? Match.BOTH : bySemantic ? Match.SEMANTIC : Match.KEYWORD;
				return new Hit(byId.get(id), similarity.get(id), match);
			})
			.toList();
	}

}
