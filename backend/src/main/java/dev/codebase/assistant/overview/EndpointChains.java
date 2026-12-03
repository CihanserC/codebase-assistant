package dev.codebase.assistant.overview;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.codebase.assistant.graph.GraphRepository.EdgeRow;
import dev.codebase.assistant.graph.GraphRepository.NodeRow;
import dev.codebase.assistant.overview.Overview.Endpoint;

/**
 * What an endpoint goes through: from its handler's type along the code graph's "uses" edges (controller -> service
 * -> repository), and from an interface to the types that implement it. The first step is narrowed to the types the
 * handler method itself uses when they are known ({@link Endpoint#uses()}); deeper steps are type-level, so they show
 * everything a service uses, not only what this endpoint needs.
 */
public final class EndpointChains {

	/**
	 * A type on the way of a request.
	 *
	 * @param via how it is reached from its parent: "handler" (the root), "uses" or "implemented-by"
	 * @param entity a persisted type (see {@link Overview#entities()}); its uses are not followed
	 * @param repeated already shown, with its own steps, elsewhere in this chain; not expanded again
	 */
	public record Step(String fqn, String name, String kind, String path, int line, String via, boolean entity,
			boolean repeated, List<Step> children) {
	}

	/** Steps after the handler: controller -> service -> repository -> entity. */
	static final int MAX_DEPTH = 3;

	static final int MAX_CHILDREN = 8;

	/** Values, not steps of a request. */
	private static final Set<String> SKIPPED_KINDS = Set.of("enum", "annotation");

	private final Map<String, NodeRow> nodes = new HashMap<>();

	private final Map<String, List<NodeRow>> nodesByPath = new HashMap<>();

	private final Map<String, List<EdgeRow>> uses = new HashMap<>();

	private final Map<String, List<String>> implementors = new HashMap<>();

	private final Set<String> entityNames;

	public EndpointChains(List<NodeRow> nodes, List<EdgeRow> edges, Set<String> entityNames) {
		this.entityNames = entityNames;
		for (NodeRow node : nodes) {
			this.nodes.put(node.fqn(), node);
			nodesByPath.computeIfAbsent(node.path(), key -> new ArrayList<>()).add(node);
		}
		for (EdgeRow edge : edges) {
			if (edge.kind().equals("uses")) {
				uses.computeIfAbsent(edge.fromFqn(), key -> new ArrayList<>()).add(edge);
			}
			else {
				implementors.computeIfAbsent(edge.toFqn(), key -> new ArrayList<>()).add(edge.fromFqn());
			}
		}
		uses.values().forEach(list -> list.sort(Comparator.comparingInt(EdgeRow::weight).reversed()
			.thenComparing(EdgeRow::toFqn)));
		implementors.values().forEach(list -> list.sort(Comparator.naturalOrder()));
	}

	/** The chains of an overview's endpoints through a code graph (without tests), in the order of the endpoints. */
	public static List<Step> of(Overview overview, List<NodeRow> nodes, List<EdgeRow> edges) {
		Set<String> entityNames = new HashSet<>();
		overview.entities().forEach(entity -> entityNames.add(entity.name()));
		return new EndpointChains(nodes, edges, entityNames).of(overview.endpoints());
	}

	/** One chain per endpoint, in the same order; null where the handler's type is not in the graph. */
	public List<Step> of(List<Endpoint> endpoints) {
		List<Step> chains = new ArrayList<>();
		for (Endpoint endpoint : endpoints) {
			NodeRow root = handlerType(endpoint);
			chains.add(root == null ? null : chain(root, endpoint.uses()));
		}
		return chains;
	}

	/** The type declared in the handler's file with the handler's class name, or the file's only type. */
	private NodeRow handlerType(Endpoint endpoint) {
		List<NodeRow> inFile = nodesByPath.getOrDefault(endpoint.file(), List.of());
		int hash = endpoint.handler().indexOf('#');
		String className = hash < 0 ? null : endpoint.handler().substring(0, hash);
		for (NodeRow node : inFile) {
			if (node.name().equals(className)) {
				return node;
			}
		}
		return inFile.size() == 1 ? inFile.get(0) : null;
	}

	private Step chain(NodeRow root, List<String> handlerUses) {
		Set<String> expanded = new HashSet<>();
		Set<String> onPath = new LinkedHashSet<>();
		Set<String> firstStep = handlerUses == null ? null : Set.copyOf(handlerUses);
		return step(root, "handler", 0, firstStep, onPath, expanded);
	}

	private Step step(NodeRow node, String via, int depth, Set<String> only, Set<String> onPath, Set<String> expanded) {
		boolean entity = entityNames.contains(node.name());
		boolean repeated = expanded.contains(node.fqn());
		List<Step> children = new ArrayList<>();
		if (!entity && !repeated && depth < MAX_DEPTH) {
			expanded.add(node.fqn());
			onPath.add(node.fqn());
			for (Next next : next(node, depth, only)) {
				if (children.size() == MAX_CHILDREN) {
					break;
				}
				if (!onPath.contains(next.node().fqn())) {
					// An implementation stands in for its interface: it is the same step of the request
					int childDepth = next.via().equals("implemented-by") ? depth : depth + 1;
					children.add(step(next.node(), next.via(), childDepth, null, onPath, expanded));
				}
			}
			onPath.remove(node.fqn());
		}
		return new Step(node.fqn(), node.name(), node.kind(), node.path(), node.startLine(), via, entity, repeated,
				children);
	}

	private record Next(NodeRow node, String via) {
	}

	/**
	 * The types a step leads to: the ones it uses, and for an interface that the request reaches (not the handler),
	 * the types that implement it, since the interface alone does no work.
	 */
	private List<Next> next(NodeRow node, int depth, Set<String> only) {
		List<Next> next = new ArrayList<>();
		if (depth > 0 && node.kind().equals("interface")) {
			for (String implementor : implementors.getOrDefault(node.fqn(), List.of())) {
				NodeRow type = nodes.get(implementor);
				if (type != null && !type.kind().equals("interface")) {
					next.add(new Next(type, "implemented-by"));
				}
			}
		}
		for (EdgeRow edge : uses.getOrDefault(node.fqn(), List.of())) {
			NodeRow type = nodes.get(edge.toFqn());
			if (type != null && !SKIPPED_KINDS.contains(type.kind()) && (only == null || only.contains(type.name()))) {
				next.add(new Next(type, "uses"));
			}
		}
		return next;
	}

	/** "POST /owners/new -> OwnerController -> OwnerRepository -> Owner", one line per path through the chain. */
	public static List<String> describe(Endpoint endpoint, Step chain, int maxLines) {
		List<String> lines = new ArrayList<>();
		walk(chain, endpoint.method() + " " + endpoint.path() + " -> " + endpoint.handler(), lines, maxLines);
		return lines;
	}

	private static void walk(Step step, String prefix, List<String> lines, int maxLines) {
		if (lines.size() >= maxLines) {
			return;
		}
		if (step.children().isEmpty()) {
			lines.add(prefix);
			return;
		}
		for (Step child : step.children()) {
			walk(child, prefix + " -> " + child.name(), lines, maxLines);
		}
	}

}
