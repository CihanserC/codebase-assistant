package dev.codebase.assistant.summary;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SummaryTextTest {

	@Test
	void aSummaryIsOneParagraphWithoutMarkdown() {
		assertThat(SummaryService.clean("""
				## Owner package

				- Keeps **owners** and their `pets`.
				- Validates   input.
				""")).isEqualTo("Owner package Keeps owners and their pets. Validates input.");
		assertThat(SummaryService.clean(null)).isEmpty();
	}

	@Test
	void aLongSummaryEndsAtASentence() {
		String sentence = "The package keeps the owners of the clinic and their pets in the database. ";
		String summary = SummaryService.clean(sentence.repeat(30));

		assertThat(summary).hasSizeLessThanOrEqualTo(SummaryService.MAX_SUMMARY_CHARS).endsWith("database.");
	}

}
