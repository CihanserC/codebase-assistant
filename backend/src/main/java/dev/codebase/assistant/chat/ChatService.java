package dev.codebase.assistant.chat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.document.Document;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

/**
 * The "answering" half of RAG: question -> similar chunks (retrieval) -> prompt with context -> LLM.
 */
@Service
public class ChatService {

	private static final Logger log = LoggerFactory.getLogger(ChatService.class);

	static final String NOT_FOUND = "I couldn't find anything relevant to this question in the indexed code. "
			+ "Try rephrasing it, or check that the right repository is indexed.";

	public record ChatRequest(String question, Long sourceId) {
	}

	public record SourceRef(int number, String sourceName, String path, String symbol, Integer startLine,
			Integer endLine, double score, String snippet) {
	}

	public record ChatAnswer(String answer, List<SourceRef> sources, boolean grounded, String promptVersion,
			long latencyMs) {
	}

	private final ChatClient chatClient;

	private final VectorStore vectorStore;

	private final Resource systemPrompt;

	private final Resource topicGuardPrompt;

	private final String promptVersion;

	private final int topK;

	private final double similarityThreshold;

	public ChatService(ChatClient.Builder chatClientBuilder, VectorStore vectorStore,
			@Value("${assistant.prompt.system}") Resource systemPrompt,
			@Value("${assistant.prompt.topic-guard}") Resource topicGuardPrompt,
			@Value("${assistant.prompt.version}") String promptVersion,
			@Value("${assistant.retrieval.top-k}") int topK,
			@Value("${assistant.retrieval.similarity-threshold}") double similarityThreshold) {
		this.chatClient = chatClientBuilder.build();
		this.vectorStore = vectorStore;
		this.systemPrompt = systemPrompt;
		this.topicGuardPrompt = topicGuardPrompt;
		this.promptVersion = promptVersion;
		this.topK = topK;
		this.similarityThreshold = similarityThreshold;
	}

	/** Sources are known before generation starts, so the UI can show them while the tokens arrive. */
	public record AnswerStream(List<SourceRef> sources, boolean grounded, String promptVersion, Flux<String> tokens) {
	}

	public ChatAnswer ask(ChatRequest request) {
		long started = System.currentTimeMillis();
		List<Document> documents = relevantDocuments(request);
		if (documents.isEmpty()) {
			return new ChatAnswer(NOT_FOUND, List.of(), false, promptVersion, System.currentTimeMillis() - started);
		}

		String answer = generation(request.question(), documents).call().content();

		long latency = System.currentTimeMillis() - started;
		log.info("Answered with {} chunks (best score={}) in {} ms", documents.size(),
				String.format("%.3f", documents.get(0).getScore()), latency);
		return new ChatAnswer(answer, toSourceRefs(documents), true, promptVersion, latency);
	}

	/** Same pipeline as {@link #ask}, but the answer is streamed token by token. */
	public AnswerStream askStream(ChatRequest request) {
		List<Document> documents = relevantDocuments(request);
		if (documents.isEmpty()) {
			return new AnswerStream(List.of(), false, promptVersion, Flux.just(NOT_FOUND));
		}
		return new AnswerStream(toSourceRefs(documents), true, promptVersion,
				generation(request.question(), documents).stream().content());
	}

	/** Retrieval plus the two guardrails. An empty list means: don't let the model answer. */
	private List<Document> relevantDocuments(ChatRequest request) {
		// 1. Retrieval: the question is embedded and compared with every stored chunk
		SearchRequest.Builder search = SearchRequest.builder()
			.query(request.question())
			.topK(topK)
			.similarityThreshold(similarityThreshold);
		if (request.sourceId() != null) {
			search.filterExpression("sourceId == '" + request.sourceId() + "'");
		}
		List<Document> documents = vectorStore.similaritySearch(search.build());

		// 2. Guardrail: nothing relevant found -> don't let the model guess
		if (documents.isEmpty()) {
			log.info("No context found (question length={})", request.question().length());
			return List.of();
		}

		// 3. Guardrail: similarity is not relevance. A Turkish question about anything is "similar" to a
		// Turkish translation file, so a cheap one-word classification decides if the question is about code.
		if (!isAboutCode(request.question(), documents)) {
			log.info("Rejected off-topic question (question length={})", request.question().length());
			return List.of();
		}
		return documents;
	}

	/** 4. Generation: the model only sees the question plus the numbered snippets. */
	private ChatClient.ChatClientRequestSpec generation(String question, List<Document> documents) {
		return chatClient.prompt().system(systemPrompt).user(userMessage(question, documents));
	}

	/** The file paths that were found tell the model what the project is about (e.g. "vet/VetController.java"). */
	private boolean isAboutCode(String question, List<Document> documents) {
		String files = documents.stream()
			.map(document -> (String) document.getMetadata().get("path"))
			.distinct()
			.collect(Collectors.joining("\n"));
		String label = chatClient.prompt()
			.system(topicGuardPrompt)
			.user("Question: " + question + "\n\nProject files found by search:\n" + files)
			.options(OllamaChatOptions.builder().temperature(0.0).numPredict(5))
			.call()
			.content();
		// Fail open: only an explicit OTHER blocks the question
		return label == null || !label.strip().toUpperCase(Locale.ROOT).startsWith("OTHER");
	}

	static String userMessage(String question, List<Document> documents) {
		StringBuilder message = new StringBuilder("Context snippets:\n\n");
		for (int i = 0; i < documents.size(); i++) {
			message.append('[').append(i + 1).append("] ").append(documents.get(i).getText()).append("\n\n---\n\n");
		}
		return message.append("Question: ").append(question).toString();
	}

	private static List<SourceRef> toSourceRefs(List<Document> documents) {
		List<SourceRef> refs = new ArrayList<>();
		for (int i = 0; i < documents.size(); i++) {
			Document document = documents.get(i);
			Map<String, Object> metadata = document.getMetadata();
			refs.add(new SourceRef(i + 1, (String) metadata.get("sourceName"), (String) metadata.get("path"),
					(String) metadata.get("symbol"), toInteger(metadata.get("startLine")),
					toInteger(metadata.get("endLine")), document.getScore() == null ? 0 : document.getScore(),
					withoutHeader(document.getText())));
		}
		return refs;
	}

	/** Metadata comes back from JSON, so numbers may be Integer, Long or Double. */
	private static Integer toInteger(Object value) {
		return value instanceof Number number ? number.intValue() : null;
	}

	/** Drops the "File: / Symbol:" header that was added for embedding. */
	private static String withoutHeader(String text) {
		int end = text.indexOf("\n\n");
		return end >= 0 ? text.substring(end + 2) : text;
	}

}
