package dev.codebase.assistant;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

/**
 * A deterministic stand-in for the embedding model in integration tests: a bag of words hashed into 768 dimensions,
 * so texts that share words are similar. One fixed dimension is shared by every text, so no two texts have a
 * similarity of 0 and a low threshold lets every chunk be a candidate. No model download, no network.
 */
class HashingEmbeddingModel implements EmbeddingModel {

	static final int DIMENSIONS = 768;

	private static final Pattern WORD = Pattern.compile("\\p{L}+");

	/** How many texts were embedded, to tell an embedded chunk from a reused one. */
	final AtomicInteger embedded = new AtomicInteger();

	@Override
	public EmbeddingResponse call(EmbeddingRequest request) {
		List<Embedding> embeddings = new ArrayList<>();
		for (String text : request.getInstructions()) {
			embedded.incrementAndGet();
			embeddings.add(new Embedding(vector(text), embeddings.size()));
		}
		return new EmbeddingResponse(embeddings);
	}

	@Override
	public float[] embed(Document document) {
		embedded.incrementAndGet();
		return vector(document.getText());
	}

	@Override
	public int dimensions() {
		return DIMENSIONS;
	}

	static float[] vector(String text) {
		float[] vector = new float[DIMENSIONS];
		vector[0] = 1;
		Matcher matcher = WORD.matcher(text == null ? "" : text);
		while (matcher.find()) {
			String word = matcher.group().toLowerCase(Locale.ROOT);
			vector[1 + Math.floorMod(word.hashCode(), DIMENSIONS - 1)] += 1;
		}
		double norm = 0;
		for (float value : vector) {
			norm += value * value;
		}
		float length = (float) Math.sqrt(norm);
		for (int i = 0; i < vector.length; i++) {
			vector[i] /= length;
		}
		return vector;
	}

}
