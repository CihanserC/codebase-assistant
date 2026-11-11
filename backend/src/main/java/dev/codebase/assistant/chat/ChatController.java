package dev.codebase.assistant.chat;

import java.util.List;

import dev.codebase.assistant.chat.ChatService.AnswerStream;
import dev.codebase.assistant.chat.ChatService.ChatAnswer;
import dev.codebase.assistant.chat.ChatService.ChatRequest;
import dev.codebase.assistant.chat.ChatService.SourceRef;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import reactor.core.publisher.Flux;

import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/chat")
public class ChatController {

	public record AskRequest(@NotBlank @Size(max = 2000) String question, Long sourceId) {
	}

	/** Server-sent events of {@link #stream}: one "meta", many "token", one "done". */
	public record StreamMeta(List<SourceRef> sources, boolean grounded, String guard, String promptVersion) {
	}

	public record StreamToken(String text) {
	}

	public record StreamDone(long latencyMs) {
	}

	private final ChatService chatService;

	public ChatController(ChatService chatService) {
		this.chatService = chatService;
	}

	@PostMapping
	public ChatAnswer ask(@Valid @RequestBody AskRequest request) {
		return chatService.ask(new ChatRequest(request.question().trim(), request.sourceId()));
	}

	/**
	 * Streams the answer as it is generated. Tokens are sent as JSON so leading spaces and newlines survive
	 * the SSE format.
	 */
	@PostMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	public Flux<ServerSentEvent<Object>> stream(@Valid @RequestBody AskRequest request) {
		long started = System.currentTimeMillis();
		AnswerStream answer = chatService.askStream(new ChatRequest(request.question().trim(), request.sourceId()));
		return Flux.concat(
				Flux.just(event("meta",
						new StreamMeta(answer.sources(), answer.grounded(), answer.guard(), answer.promptVersion()))),
				answer.tokens().map(token -> event("token", new StreamToken(token))),
				Flux.defer(() -> Flux.just(event("done", new StreamDone(System.currentTimeMillis() - started)))));
	}

	private static ServerSentEvent<Object> event(String name, Object data) {
		return ServerSentEvent.builder(data).event(name).build();
	}

}
