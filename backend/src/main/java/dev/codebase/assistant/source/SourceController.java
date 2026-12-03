package dev.codebase.assistant.source;

import java.util.List;

import dev.codebase.assistant.history.GitRepositories;
import dev.codebase.assistant.ingestion.IngestionService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/sources")
public class SourceController {

	public record AddSourceRequest(@NotBlank String location) {
	}

	private final SourceRepository sources;

	private final IngestionService ingestion;

	private final GitRepositories git;

	public SourceController(SourceRepository sources, IngestionService ingestion, GitRepositories git) {
		this.sources = sources;
		this.ingestion = ingestion;
		this.git = git;
	}

	@GetMapping
	public List<RepoSource> list() {
		return sources.findAll();
	}

	/** Adds a Git URL or local folder and starts indexing it in the background. */
	@PostMapping
	@ResponseStatus(HttpStatus.ACCEPTED)
	public RepoSource add(@Valid @RequestBody AddSourceRequest request) {
		String location = request.location().trim();
		long id = sources.findByLocation(location)
			.map(RepoSource::id)
			.orElseGet(() -> sources.insert(nameOf(location), location));
		return startIndexing(id);
	}

	@PostMapping("/{id}/reindex")
	@ResponseStatus(HttpStatus.ACCEPTED)
	public RepoSource reindex(@PathVariable long id) {
		return startIndexing(id);
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void delete(@PathVariable long id) {
		RepoSource source = find(id);
		if (source.status() == SourceStatus.INDEXING) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "Source is being indexed");
		}
		ingestion.deleteChunks(id);
		sources.delete(id);
		git.delete(source);
	}

	private RepoSource startIndexing(long id) {
		find(id); // 404 for an unknown id
		if (!sources.markIndexing(id)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "Source is already being indexed");
		}
		ingestion.ingest(id);
		return find(id);
	}

	private RepoSource find(long id) {
		return sources.findById(id)
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Source " + id + " not found"));
	}

	/** "https://github.com/spring-projects/spring-petclinic.git" -> "spring-petclinic" */
	static String nameOf(String location) {
		String trimmed = location.replaceAll("[/\\\\]+$", "").replaceAll("\\.git$", "");
		int slash = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
		return slash >= 0 ? trimmed.substring(slash + 1) : trimmed;
	}

}
