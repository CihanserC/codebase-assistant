package dev.codebase.assistant.chat;

import dev.codebase.assistant.chat.ChatService.ChatAnswer;
import dev.codebase.assistant.chat.ChatService.ChatRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/chat")
public class ChatController {

	public record AskRequest(@NotBlank @Size(max = 2000) String question, Long sourceId) {
	}

	private final ChatService chatService;

	public ChatController(ChatService chatService) {
		this.chatService = chatService;
	}

	@PostMapping
	public ChatAnswer ask(@Valid @RequestBody AskRequest request) {
		return chatService.ask(new ChatRequest(request.question().trim(), request.sourceId()));
	}

}
