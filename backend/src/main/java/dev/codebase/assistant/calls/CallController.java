package dev.codebase.assistant.calls;

import java.util.List;

import dev.codebase.assistant.calls.CallTrees.Impact;
import dev.codebase.assistant.calls.CallTrees.MethodRef;
import dev.codebase.assistant.calls.CallTrees.Step;
import dev.codebase.assistant.graph.CallRepository;
import dev.codebase.assistant.overview.Overview.Endpoint;
import dev.codebase.assistant.overview.OverviewRepository;
import dev.codebase.assistant.source.SourceRepository;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** The call graph of one repository: find a method, then see who calls it, what it calls and what it reaches. */
@RestController
@RequestMapping("/api/sources/{id}/calls")
public class CallController {

	private final CallRepository calls;

	private final OverviewRepository overviews;

	private final SourceRepository sources;

	public CallController(CallRepository calls, OverviewRepository overviews, SourceRepository sources) {
		this.calls = calls;
		this.overviews = overviews;
		this.sources = sources;
	}

	/** Methods whose name or "Type.name" contains q. */
	@GetMapping("/methods")
	public List<MethodRef> methods(@PathVariable long id, @RequestParam String q,
			@RequestParam(defaultValue = "20") int limit, @RequestParam(defaultValue = "false") boolean tests) {
		requireSource(id);
		return new CallTrees(calls.load(id)).search(q, Math.max(1, Math.min(100, limit)), tests);
	}

	/** Who calls the method, what it calls, and the endpoints and tests that a change to it reaches. */
	@GetMapping("/impact")
	public Impact impact(@PathVariable long id, @RequestParam String method,
			@RequestParam(defaultValue = "3") int depth, @RequestParam(defaultValue = "false") boolean tests) {
		requireSource(id);
		CallTrees trees = new CallTrees(calls.load(id));
		if (!trees.contains(method)) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No method " + method + " in the call graph");
		}
		List<Endpoint> endpoints = overviews.find(id).map(stored -> stored.overview().endpoints()).orElse(List.of());
		return trees.impact(method, depth, tests, endpoints);
	}

	/**
	 * The route of each endpoint of the overview through the code, method by method, in the order of the
	 * endpoints; null where the handler is not a method of the call graph. Empty without an overview.
	 */
	@GetMapping("/routes")
	public List<Step> routes(@PathVariable long id) {
		requireSource(id);
		List<Endpoint> endpoints = overviews.find(id).map(stored -> stored.overview().endpoints()).orElse(List.of());
		return endpoints.isEmpty() ? List.of() : new CallTrees(calls.load(id)).routes(endpoints);
	}

	private void requireSource(long id) {
		if (sources.findById(id).isEmpty()) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Source " + id + " not found");
		}
	}

}
