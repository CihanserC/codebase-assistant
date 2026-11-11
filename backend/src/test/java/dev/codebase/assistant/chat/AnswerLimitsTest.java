package dev.codebase.assistant.chat;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;

import static org.assertj.core.api.Assertions.assertThat;

class AnswerLimitsTest {

	private static ChatResponse chunk(String text, String finishReason) {
		ChatGenerationMetadata metadata = finishReason == null ? ChatGenerationMetadata.NULL
				: ChatGenerationMetadata.builder().finishReason(finishReason).build();
		return new ChatResponse(List.of(new Generation(new AssistantMessage(text), metadata)));
	}

	private static List<String> collect(Flux<String> tokens) {
		return tokens.collectList().block();
	}

	@Test
	void anAnswerCutByTheTokenLimitEndsWithANote() {
		Flux<ChatResponse> responses = Flux.just(chunk("The ", null), chunk("controller", null), chunk("", "length"));

		assertThat(collect(AnswerLimits.text(responses))).containsExactly("The ", "controller", AnswerLimits.CUT_OFF);
	}

	@Test
	void aCompleteAnswerHasNoNote() {
		Flux<ChatResponse> responses = Flux.just(chunk("Done", null), chunk(".", "stop"));

		assertThat(collect(AnswerLimits.text(responses))).containsExactly("Done", ".");
	}

	@Test
	void aRepeatingAnswerIsStopped() {
		String sentence = "The OwnerController saves the owner and then it redirects to the owner details page. ";
		Flux<String> looping = Flux.range(0, 50).map(i -> sentence);

		List<String> shown = collect(AnswerLimits.stopLoops(looping));

		assertThat(shown).last().isEqualTo(AnswerLimits.LOOPING);
		assertThat(shown).hasSizeLessThan(10); // stopped after a few repetitions, not at the token limit
	}

	@Test
	void codeWithSimilarLinesIsNotALoop() {
		StringBuilder code = new StringBuilder("```java\n");
		for (String field : List.of("firstName", "lastName", "address", "city", "telephone", "email")) {
			code.append("    @NotBlank\n    private String ").append(field).append(";\n\n");
		}
		assertThat(AnswerLimits.isLooping(code.append("```"))).isFalse();
		assertThat(AnswerLimits.isLooping("short")).isFalse();
		assertThat(AnswerLimits.isLooping(" ".repeat(2000))).isFalse(); // whitespace is not a loop
	}

	@Test
	void aSlowAnswerIsStoppedAfterTheTimeout() {
		Flux<String> endless = Flux.interval(Duration.ofMillis(20)).map(i -> "x");

		List<String> shown = collect(AnswerLimits.withinTime(endless, Duration.ofMillis(200)));

		assertThat(shown).last().isEqualTo(AnswerLimits.TIMED_OUT);
		assertThat(shown).hasSizeBetween(3, 15);
	}

	@Test
	void anAnswerFinishedInTimeIsUnchanged() {
		assertThat(collect(AnswerLimits.withinTime(Flux.just("a", "b"), Duration.ofSeconds(5)))).containsExactly("a",
				"b");
	}

}
