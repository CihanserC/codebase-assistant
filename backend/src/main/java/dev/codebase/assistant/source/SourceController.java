package dev.codebase.assistant.source;

import java.util.List;

import dev.codebase.assistant.history.GitRepositories;
import dev.codebase.assistant.ingestion.IngestionService;
import dev.codebase.assistant.ingestion.RepoLoader;
import dev.codebase.assistant.ingestion.RepoLoader.RemoteRefs;
import org.eclipse.jgit.api.errors.GitAPIException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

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

	/**
	 * @param ref a branch or tag of a Git URL to index; leave out for its default branch
	 * @param accessToken a token with read access, for a private https repository (stored, never returned)
	 */
	public record AddSourceRequest(@NotBlank String location, @Size(max = 200) String ref,
			@Size(max = 500) String accessToken) {

		/** Keeps the token out of logs. */
		@Override
		public String toString() {
			return "AddSourceRequest[location=" + location + ", ref=" + ref + "]";
		}

	}

	/** For listing the branches and tags of a remote repository before it is added. */
	public record RemoteRefsRequest(@NotBlank String location, @Size(max = 500) String accessToken) {

		@Override
		public String toString() {
			return "RemoteRefsRequest[location=" + location + "]";
		}

	}

	private final SourceRepository sources;

	private final IngestionService ingestion;

	private final GitRepositories git;

	private final RepoLoader loader;

	public SourceController(SourceRepository sources, IngestionService ingestion, GitRepositories git,
			RepoLoader loader) {
		this.sources = sources;
		this.ingestion = ingestion;
		this.git = git;
		this.loader = loader;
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
		String ref = blankToNull(request.ref());
		String token = blankToNull(request.accessToken());
		if (!RepoLoader.isGitUrl(location) && (ref != null || token != null)) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
					"A branch, tag or access token can only be given for a Git URL");
		}
		if (token != null && !location.startsWith("https://")) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
					"An access token works with an https:// address only (an ssh address uses its own keys)");
		}
		if (token != null && token.matches(".*\s.*")) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The access token contains a space or a line break");
		}
		long id = sources.findByLocation(location, ref).map(existing -> {
			if (token != null) {
				sources.updateAccessToken(existing.id(), token);
			}
			return existing.id();
		}).orElseGet(() -> sources.insert(nameOf(location) + (ref == null ? "" : "@" + ref), location, ref, token));
		return startIndexing(id);
	}

	/** The branches and tags of a remote repository, so one can be chosen; 400 with the reason when it cannot be read. */
	@PostMapping("/remote-refs")
	public RemoteRefs remoteRefs(@Valid @RequestBody RemoteRefsRequest request) throws GitAPIException {
		try {
			return loader.remoteRefs(request.location().trim(), blankToNull(request.accessToken()));
		}
		catch (IllegalArgumentException ex) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage());
		}
	}

	private static String blankToNull(String text) {
		return text == null || text.isBlank() ? null : text.strip();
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
