package dev.codebase.assistant.chat;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Bounds on a generated answer, each ending the answer with a note instead of silently:
 * <ul>
 * <li>a token limit, passed to the model; the finish reason tells when it was reached</li>
 * <li>loop detection: small models sometimes repeat the same text until the limit, so that is stopped early</li>
 * <li>a time limit for the whole answer</li>
 * </ul>
 */
@Component
public class AnswerLimits {

	private static final Logger log = LoggerFactory.getLogger(AnswerLimits.class);

	static final String CUT_OFF = "\n\n_[The answer reached the length limit and was cut off. Ask a narrower question "
			+ "to get the rest.]_";

	static final String LOOPING = "\n\n_[The answer started repeating itself and was stopped.]_";

	static final String TIMED_OUT = "\n\n_[The answer took too long and was stopped.]_";

	/** A loop: the last LOOP_UNIT characters occur LOOP_REPEATS times within the last LOOP_WINDOW characters. */
	static final int LOOP_UNIT = 80;

	static final int LOOP_REPEATS = 4;

	static final int LOOP_WINDOW = 1500;

	private final int maxTokens;

	private final Duration timeout;

	public AnswerLimits(@Value("${assistant.answer.max-tokens}") int maxTokens,
			@Value("${assistant.answer.timeout-seconds}") long timeoutSeconds) {
		this.maxTokens = maxTokens;
		this.timeout = Duration.ofSeconds(timeoutSeconds);
	}

	/** The most tokens one answer may have (sent to the model as its output limit). */
	public int maxTokens() {
		return maxTokens;
	}

	/** Applies the loop check and the time limit to the text of a streamed answer. */
	public Flux<String> limit(Flux<String> text) {
		return withinTime(stopLoops(text), timeout);
	}

	/** The text of the streamed responses, plus a note when the model stopped because of the token limit. */
	static Flux<String> text(Flux<ChatResponse> responses) {
		return responses.concatMap(response -> {
			if (response.getResult() == null) {
				return Flux.empty();
			}
			String token = response.getResult().getOutput().getText();
			String finishReason = response.getResult().getMetadata().getFinishReason();
			Flux<String> text = token == null || token.isEmpty() ? Flux.empty() : Flux.just(token);
			if (hitTokenLimit(finishReason)) {
				log.info("An answer reached the token limit");
				return text.concatWith(Flux.just(CUT_OFF));
			}
			return text;
		});
	}

	/** Ollama and OpenAI report "length", Anthropic "max_tokens". */
	static boolean hitTokenLimit(String finishReason) {
		return "length".equalsIgnoreCase(finishReason) || "max_tokens".equalsIgnoreCase(finishReason);
	}

	static Flux<String> stopLoops(Flux<String> tokens) {
		StringBuilder seen = new StringBuilder();
		return tokens.concatMap(token -> {
			seen.append(token);
			if (isLooping(seen)) {
				log.warn("Stopped an answer that was repeating itself ({} characters)", seen.length());
				return Flux.just(token, LOOPING);
			}
			return Flux.just(token);
		}).takeUntil(token -> token == LOOPING); // the note itself, not a model token with the same text
	}

	static boolean isLooping(CharSequence text) {
		int length = text.length();
		if (length < LOOP_UNIT * LOOP_REPEATS) {
			return false;
		}
		String unit = text.subSequence(length - LOOP_UNIT, length).toString();
		if (unit.isBlank()) {
			return false;
		}
		String window = text.subSequence(Math.max(0, length - LOOP_WINDOW), length).toString();
		int count = 0;
		for (int at = window.indexOf(unit); at >= 0; at = window.indexOf(unit, at + 1)) {
			count++;
		}
		return count >= LOOP_REPEATS;
	}

	/** Ends the answer after the timeout; cancelling the stream also closes the request to the model. */
	static Flux<String> withinTime(Flux<String> tokens, Duration timeout) {
		AtomicBoolean finished = new AtomicBoolean();
		return tokens.doOnComplete(() -> finished.set(true))
			.takeUntilOther(Mono.delay(timeout))
			.concatWith(Mono.defer(() -> {
				if (finished.get()) {
					return Mono.empty();
				}
				log.warn("Stopped an answer after {} s", timeout.toSeconds());
				return Mono.just(TIMED_OUT);
			}));
	}

}
