package dev.codebase.assistant.architecture;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import dev.codebase.assistant.architecture.RuleChecker.Report;
import dev.codebase.assistant.architecture.RuleRepository.Stored;
import dev.codebase.assistant.architecture.RuleSet.InvalidRulesException;
import dev.codebase.assistant.graph.GraphRepository;
import dev.codebase.assistant.graph.GraphRepository.EdgeRow;
import dev.codebase.assistant.graph.GraphRepository.NodeRow;
import dev.codebase.assistant.overview.Overview;
import dev.codebase.assistant.overview.OverviewRepository;
import dev.codebase.assistant.source.SourceRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * The architecture rules of one repository and how its code graph keeps them. A repository without rules of its own
 * is checked against {@link RuleSet#defaults}. Rules are checked when asked for, so a change needs no re-index.
 */
@RestController
@RequestMapping("/api/sources/{id}/architecture")
public class ArchitectureController {

	/**
	 * @param rules the YAML in effect: the repository's own, or the defaults
	 * @param custom whether the repository has rules of its own
	 * @param updatedAt when its own rules were saved; null for the defaults
	 */
	public record ArchitectureView(String rules, boolean custom, OffsetDateTime updatedAt, Report report) {
	}

	public record SaveRequest(@NotNull @Size(max = 20_000) String rules) {
	}

	private final RuleRepository rules;

	private final GraphRepository graphs;

	private final OverviewRepository overviews;

	private final SourceRepository sources;

	public ArchitectureController(RuleRepository rules, GraphRepository graphs, OverviewRepository overviews,
			SourceRepository sources) {
		this.rules = rules;
		this.graphs = graphs;
		this.overviews = overviews;
		this.sources = sources;
	}

	@GetMapping
	public ArchitectureView get(@PathVariable long id) {
		requireSource(id);
		return view(id);
	}

	/** Saves the repository's own rules; 400 with what is wrong when they cannot be read. */
	@PutMapping
	public ArchitectureView save(@PathVariable long id, @Valid @RequestBody SaveRequest request) {
		requireSource(id);
		RuleSet.parse(request.rules());
		rules.save(id, request.rules());
		return view(id);
	}

	/** Back to the defaults. */
	@DeleteMapping
	public ArchitectureView reset(@PathVariable long id) {
		requireSource(id);
		rules.delete(id);
		return view(id);
	}

	@ExceptionHandler(InvalidRulesException.class)
	ProblemDetail invalid(InvalidRulesException ex) {
		return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
	}

	private ArchitectureView view(long id) {
		List<NodeRow> nodes = graphs.nodes(id, false);
		List<EdgeRow> edges = graphs.edges(id, false);
		Set<String> entityNames = overviews.find(id)
			.map(stored -> stored.overview().entities().stream().map(Overview.Entity::name).collect(Collectors.toSet()))
			.orElse(Set.of());
		Stored own = rules.find(id).orElse(null);
		Effective effective = effective(own == null ? null : own.rules(), nodes, edges, entityNames);
		return new ArchitectureView(effective.rules(), own != null, own == null ? null : own.updatedAt(),
				effective.report());
	}

	/** The rules in effect and how the graph keeps them. */
	public record Effective(String rules, Report report) {
	}

	/**
	 * Checks a graph against a repository's own rules, or without them against the defaults, which ask controllers to
	 * go through services only where there are services.
	 */
	public static Effective effective(String own, List<NodeRow> nodes, List<EdgeRow> edges, Set<String> entityNames) {
		if (own != null) {
			return new Effective(own, RuleChecker.check(RuleSet.parse(own), nodes, edges, entityNames));
		}
		String text = RuleSet.defaults(false);
		Report report = RuleChecker.check(RuleSet.parse(text), nodes, edges, entityNames);
		boolean hasServices = report.layers().stream().anyMatch(layer -> layer.name().equals("service") && layer.types() > 0);
		if (hasServices) {
			text = RuleSet.defaults(true);
			report = RuleChecker.check(RuleSet.parse(text), nodes, edges, entityNames);
		}
		return new Effective(text, report);
	}

	private void requireSource(long id) {
		if (sources.findById(id).isEmpty()) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Source " + id + " not found");
		}
	}

}
