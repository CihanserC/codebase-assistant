package dev.codebase.assistant.agent;

import dev.codebase.assistant.chat.ChatController;
import dev.codebase.assistant.chat.ChatController.AskRequest;
import dev.codebase.assistant.chat.InfoController;
import jakarta.validation.Valid;
import reactor.core.publisher.Flux;

import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * The agent's answer as server-sent events: a "step" for each tool call while the model investigates, then the same
 * "meta", "token" and "done" events as {@code /api/chat/stream}, so a client reads both alike.
 */
@RestController
@RequestMapping("/api/chat/agent")
public class AgentController {

	private final AgentService agent;

	private final Environment environment;

	public AgentController(AgentService agent, Environment environment) {
		this.agent = agent;
		this.environment = environment;
	}

	@PostMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	public Flux<ServerSentEvent<Object>> stream(@Valid @RequestBody AskRequest request) {
		if (!InfoController.describe(environment).agent()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The agent needs a model that supports tool calls. "
					+ "Switch the chat model to a hosted one (OpenAI or Anthropic, see the README), or set "
					+ "assistant.agent.enabled=true for a local model that supports tools.");
		}
		return agent.run(ChatController.toChatRequest(request))
			.map(event -> ServerSentEvent.<Object>builder(event.data()).event(event.name()).build());
	}

}
