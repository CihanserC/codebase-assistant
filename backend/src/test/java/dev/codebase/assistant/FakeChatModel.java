package dev.codebase.assistant;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

/**
 * A chat model for the tests, with two behaviours.
 * <p>
 * For a summary it answers "Summary of", the first line of what it was given and its length (so another input gives
 * another answer), and counts how often it is asked.
 * <p>
 * For the agent (its prompt says it investigates) it follows a script that depends on the question: a question about
 * the capital of Turkey is answered without a tool, "loop" calls a tool every time it can, anything else searches,
 * reads a file, asks for the relations of a type, tries to read a file outside the repository, and then answers
 * citing what it found.
 */
public class FakeChatModel implements ChatModel {

	private final AtomicInteger calls = new AtomicInteger();

	private final AtomicInteger agentCalls = new AtomicInteger();

	private volatile String lastPrompt = "";

	private volatile List<Message> lastAgentMessages = List.of();

	@Override
	public ChatResponse call(Prompt prompt) {
		calls.incrementAndGet();
		if (prompt.getInstructions().stream().anyMatch(m -> m.getText() != null && m.getText().contains("who investigates"))) {
			agentCalls.incrementAndGet();
			lastAgentMessages = prompt.getInstructions();
			return agent(prompt);
		}
		String text = prompt.getUserMessage().getText();
		lastPrompt = text;
		String firstLine = text.lines().filter(line -> !line.startsWith("<")).findFirst().orElse("");
		return reply(new AssistantMessage("Summary of " + firstLine + " (" + text.length() + " characters)."));
	}

	private static ChatResponse agent(Prompt prompt) {
		List<Message> messages = prompt.getInstructions();
		String question = messages.stream()
			.filter(m -> m instanceof UserMessage && m.getText().contains("<question>"))
			.map(Message::getText)
			.reduce((first, second) -> second)
			.orElse("");
		boolean tools = prompt.getOptions() instanceof ToolCallingChatOptions options && options.getToolCallbacks() != null
				&& !options.getToolCallbacks().isEmpty();
		long results = messages.stream().filter(m -> m instanceof ToolResponseMessage).count();

		if (question.contains("capital of Turkey")) {
			return reply(new AssistantMessage("Ankara."));
		}
		if (!tools) {
			return reply(new AssistantMessage("From what I found: it is not clear."));
		}
		if (question.contains("loop")) {
			return call("search_code", "{\"query\":\"owner " + results + "\"}");
		}
		return switch ((int) results) {
			case 0 -> call("search_code", "{\"query\":\"processCreationForm\"}");
			case 1 -> call("read_file", "{\"path\":\"src/main/java/shop/OwnerController.java\",\"fromLine\":1,\"toLine\":12}");
			case 2 -> call("type_relations", "{\"type\":\"OwnerController\"}");
			case 3 -> call("read_file", "{\"path\":\"../../etc/passwd\"}");
			default -> reply(new AssistantMessage("OwnerController saves a new owner through OwnerRepository [1][2]."));
		};
	}

	private static ChatResponse call(String tool, String arguments) {
		return reply(AssistantMessage.builder()
			.content("")
			.toolCalls(List.of(new ToolCall("call-" + tool + arguments.hashCode(), "function", tool, arguments)))
			.build());
	}

	private static ChatResponse reply(AssistantMessage message) {
		return new ChatResponse(List.of(new Generation(message)));
	}

	/** Calls for a summary and for the agent together. */
	public int calls() {
		return calls.get();
	}

	/** How often the agent's model was asked. */
	public int agentCalls() {
		return agentCalls.get();
	}

	/** The last prompt of a summary. */
	public String lastPrompt() {
		return lastPrompt;
	}

	/** The messages of the agent's last model call. */
	public List<Message> lastAgentMessages() {
		return lastAgentMessages;
	}

}
