package dev.codebase.assistant.chat;

import org.junit.jupiter.api.Test;

import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

class InfoControllerTest {

	@Test
	void ollamaIsTheDefaultAndCountsAsLocal() {
		var info = InfoController.describe(new MockEnvironment().withProperty("spring.ai.ollama.chat.model", "qwen2.5-coder:3b"));

		assertThat(info.chatProvider()).isEqualTo("ollama");
		assertThat(info.chatModel()).isEqualTo("qwen2.5-coder:3b");
		assertThat(info.local()).isTrue();
		// A small local model rarely handles tool calls: no agent unless it is asked for
		assertThat(info.agent()).isFalse();
		assertThat(InfoController.describe(new MockEnvironment().withProperty("assistant.agent.enabled", "true")).agent())
			.isTrue();
	}

	@Test
	void aHostedProfileIsNotLocal() {
		var openai = InfoController.describe(new MockEnvironment().withProperty("spring.ai.model.chat", "openai")
			.withProperty("spring.ai.openai.chat.options.model", "gpt-4o-mini"));
		var anthropic = InfoController.describe(new MockEnvironment().withProperty("spring.ai.model.chat", "anthropic")
			.withProperty("spring.ai.anthropic.chat.options.model", "claude-haiku-5-5"));

		assertThat(openai.local()).isFalse();
		assertThat(openai.agent()).isTrue();
		assertThat(InfoController.describe(new MockEnvironment().withProperty("spring.ai.model.chat", "openai")
			.withProperty("assistant.agent.enabled", "false")).agent()).isFalse();
		assertThat(openai.chatModel()).isEqualTo("gpt-4o-mini");
		assertThat(anthropic.local()).isFalse();
		assertThat(anthropic.chatModel()).isEqualTo("claude-haiku-5-5");
	}

}
