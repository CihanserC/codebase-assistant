package dev.codebase.assistant;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * A chat model that answers "Summary of", the first line of what it was given and its length (so another input gives
 * another answer), and counts how often it is asked.
 */
public class FakeChatModel implements ChatModel {

	private final AtomicInteger calls = new AtomicInteger();

	private volatile String lastPrompt = "";

	@Override
	public ChatResponse call(Prompt prompt) {
		calls.incrementAndGet();
		String text = prompt.getUserMessage().getText();
		lastPrompt = text;
		String firstLine = text.lines().filter(line -> !line.startsWith("<")).findFirst().orElse("");
		return new ChatResponse(List.of(new Generation(new AssistantMessage("Summary of " + firstLine + " (" + text.length()
				+ " characters)."))));
	}

	public int calls() {
		return calls.get();
	}

	public String lastPrompt() {
		return lastPrompt;
	}

}
