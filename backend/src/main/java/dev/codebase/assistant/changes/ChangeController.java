package dev.codebase.assistant.changes;

import java.io.IOException;

import dev.codebase.assistant.changes.ChangeService.ChangeReport;
import dev.codebase.assistant.changes.ChangeService.Refs;
import dev.codebase.assistant.source.RepoSource;
import dev.codebase.assistant.source.SourceRepository;
import org.eclipse.jgit.api.errors.GitAPIException;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * What a branch or pull request changes in a repository: the changed methods and what they reach, the packages that
 * depend on them, and the architecture rules it breaks. The branch needs no indexing; both sides are read from Git.
 */
@RestController
@RequestMapping("/api/sources/{id}/changes")
public class ChangeController {

	private final ChangeService changes;

	private final SourceRepository sources;

	public ChangeController(ChangeService changes, SourceRepository sources) {
		this.changes = changes;
		this.sources = sources;
	}

	@GetMapping("/refs")
	public Refs refs(@PathVariable long id) throws IOException, GitAPIException {
		return changes.refs(requireSource(id));
	}

	/**
	 * @param head a branch, tag, commit or pull request ("#12")
	 * @param base what it is compared with; the default branch when left out
	 */
	@GetMapping
	public ChangeReport compare(@PathVariable long id, @RequestParam String head,
			@RequestParam(required = false) String base) throws IOException, GitAPIException {
		return changes.compare(requireSource(id), base, head);
	}

	private RepoSource requireSource(long id) {
		return sources.findById(id)
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Source " + id + " not found"));
	}

}
