package dev.codebase.assistant.chat;

import java.util.List;

import dev.codebase.assistant.chat.ChatService.AnswerStream;
import dev.codebase.assistant.chat.ChatService.ChatAnswer;
import dev.codebase.assistant.chat.ChatService.ChatRequest;
import dev.codebase.assistant.chat.ChatService.SourceRef;
import dev.codebase.assistant.chat.ChatService.Turn;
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

	/** @param history earlier turns of the conversation, oldest first; the service keeps only the last few */
	public record AskRequest(@NotBlank @Size(max = 2000) String question, Long sourceId,
			@Size(max = 20) List<@Valid HistoryTurn> history) {
	}

	public record HistoryTurn(@Size(max = 4000) String question, @Size(max = 20000) String answer) {
	}

	/** Server-sent events of {@link #stream}: one "meta", many "token", one "done". */
	/** @param searchQuery the standalone question a follow-up was searched as; null when it was searched as asked */
	public record StreamMeta(List<SourceRef> sources, boolean grounded, String guard, String promptVersion,
			String searchQuery) {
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
		return chatService.ask(toChatRequest(request));
	}

	/**
	 * Streams the answer as it is generated. Tokens are sent as JSON so leading spaces and newlines survive
	 * the SSE format.
	 */
	@PostMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	public Flux<ServerSentEvent<Object>> stream(@Valid @RequestBody AskRequest request) {
		long started = System.currentTimeMillis();
		AnswerStream answer = chatService.askStream(toChatRequest(request));
		return Flux.concat(
				Flux.just(event("meta",
						new StreamMeta(answer.sources(), answer.grounded(), answer.guard(), answer.promptVersion(),
								answer.searchQuery()))),
				answer.tokens().map(token -> event("token", new StreamToken(token))),
				Flux.defer(() -> Flux.just(event("done", new StreamDone(System.currentTimeMillis() - started)))));
	}

	private static ChatRequest toChatRequest(AskRequest request) {
		List<Turn> history = request.history() == null ? List.of()
				: request.history().stream().map(turn -> new Turn(turn.question(), turn.answer())).toList();
		return new ChatRequest(request.question().trim(), request.sourceId(), history);
	}

	private static ServerSentEvent<Object> event(String name, Object data) {
		return ServerSentEvent.builder(data).event(name).build();
	}

}
