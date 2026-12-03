package dev.codebase.assistant.history;

import java.io.IOException;
import java.time.OffsetDateTime;

import dev.codebase.assistant.history.HotspotService.Stored;
import dev.codebase.assistant.history.Hotspots.Report;
import dev.codebase.assistant.source.RepoSource;
import dev.codebase.assistant.source.SourceRepository;
import org.eclipse.jgit.api.errors.GitAPIException;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Hotspots from the Git history of one repository. Reading the history needs a full clone of a Git URL, so it is done
 * when asked for, not while indexing; the last report is kept.
 */
@RestController
@RequestMapping("/api/sources/{id}/hotspots")
public class HistoryController {

	/** @param report null when the history was never read */
	public record HotspotView(Report report, OffsetDateTime builtAt) {
	}

	private final HotspotService hotspots;

	private final SourceRepository sources;

	public HistoryController(HotspotService hotspots, SourceRepository sources) {
		this.hotspots = hotspots;
		this.sources = sources;
	}

	@GetMapping
	public HotspotView get(@PathVariable long id) {
		requireSource(id);
		Stored stored = hotspots.find(id).orElse(null);
		return stored == null ? new HotspotView(null, null) : new HotspotView(stored.report(), stored.builtAt());
	}

	/** Reads the history again; months = 0 reads all of it. */
	@PostMapping
	public HotspotView analyze(@PathVariable long id, @RequestParam(defaultValue = "0") int months)
			throws IOException, GitAPIException {
		RepoSource source = requireSource(id);
		Report report = hotspots.analyze(source, Math.max(0, Math.min(120, months)));
		return new HotspotView(report, OffsetDateTime.now());
	}

	private RepoSource requireSource(long id) {
		return sources.findById(id)
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Source " + id + " not found"));
	}

}
