package dev.codebase.assistant.chat;

import java.util.List;

import dev.codebase.assistant.chat.ChatService.SourceRef;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Retrieval only, without the model: which chunks a question finds, and how. Useful to compare the vector search
 * with the hybrid search, and to check retrieval quality without waiting for an answer.
 */
@RestController
@RequestMapping("/api/search")
@Validated
public class SearchController {

	private final HybridRetriever retriever;

	public SearchController(HybridRetriever retriever) {
		this.retriever = retriever;
	}

	/** mode is "hybrid" (vector + keyword) or "vector". */
	@GetMapping
	public List<SourceRef> search(@RequestParam @NotBlank @Size(max = 2000) String q,
			@RequestParam(required = false) Long sourceId, @RequestParam(defaultValue = "hybrid") String mode) {
		String question = PromptGuard.clean(q);
		return ChatService.toSourceRefs(retriever.search(question, sourceId, !"vector".equals(mode)));
	}

}
