package dev.codebase.assistant.summary;

import dev.codebase.assistant.summary.SummaryService.AlreadyRunningException;
import dev.codebase.assistant.summary.SummaryService.SummaryView;
import dev.codebase.assistant.source.SourceRepository;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Package and repository summaries written by the chat model: read them, or have the missing ones written. */
@RestController
@RequestMapping("/api/sources/{id}/summaries")
public class SummaryController {

	private final SummaryService summaries;

	private final SourceRepository sources;

	public SummaryController(SummaryService summaries, SourceRepository sources) {
		this.summaries = summaries;
		this.sources = sources;
	}

	@GetMapping
	public SummaryView get(@PathVariable long id) {
		requireSource(id);
		return summaries.view(id);
	}

	/** Starts writing the summaries that are missing or out of date, in the background; 409 while it runs. */
	@PostMapping
	@ResponseStatus(HttpStatus.ACCEPTED)
	public SummaryView start(@PathVariable long id) {
		requireSource(id);
		summaries.reserve(id);
		summaries.summarize(id);
		return summaries.view(id);
	}

	@ExceptionHandler(AlreadyRunningException.class)
	ProblemDetail running(AlreadyRunningException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
	}

	private void requireSource(long id) {
		if (sources.findById(id).isEmpty()) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Source " + id + " not found");
		}
	}

}
