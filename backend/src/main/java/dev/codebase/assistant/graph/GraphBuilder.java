package dev.codebase.assistant.graph;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.codebase.assistant.graph.JavaGraphExtractor.TypeInfo;

/**
 * Collects the types of all files of a repository, then turns raw type names into edges between known types.
 * There is no full symbol resolution: a name is matched through the file's imports, its own package, the types it
 * is nested in, and wildcard imports. Names that match nothing in the repository (JDK, libraries) are dropped.
 */
public class GraphBuilder {

	public record Node(String fqn, String name, String packageName, String kind, String path, int startLine,
			int endLine, int methodCount, boolean test) {
	}

	/** kind is "extends", "implements" or "uses"; weight is how often the reference occurs. */
	public record Edge(String from, String to, String kind, int weight) {
	}

	public record Graph(List<Node> nodes, List<Edge> edges) {
	}

	private final Map<String, TypeInfo> types = new LinkedHashMap<>();

	public void add(List<TypeInfo> fileTypes) {
		fileTypes.forEach(type -> types.putIfAbsent(type.fqn(), type));
	}

	/** Test sources are hidden from the graph by default: they use everything and would clutter it. */
	static boolean isTestPath(String path) {
		return path.startsWith("src/test/") || path.contains("/src/test/");
	}

	public Graph build() {
		List<Node> nodes = new ArrayList<>();
		Map<String, Edge> edges = new LinkedHashMap<>();
		for (TypeInfo type : types.values()) {
			nodes.add(new Node(type.fqn(), type.name(), type.packageName(), type.kind(), type.path(), type.startLine(),
					type.endLine(), type.methodCount(), isTestPath(type.path())));
			type.extendsNames().forEach(name -> addEdge(edges, type, name, "extends", 1));
			type.implementsNames().forEach(name -> addEdge(edges, type, name, "implements", 1));
			type.uses().forEach((name, count) -> addEdge(edges, type, name, "uses", count));
		}
		return new Graph(nodes, new ArrayList<>(edges.values()));
	}

	private void addEdge(Map<String, Edge> edges, TypeInfo from, String rawName, String kind, int weight) {
		String target = resolve(from, rawName);
		if (target == null || target.equals(from.fqn())) {
			return;
		}
		edges.merge(from.fqn() + "|" + target + "|" + kind, new Edge(from.fqn(), target, kind, weight),
				(a, b) -> new Edge(a.from(), a.to(), a.kind(), a.weight() + b.weight()));
	}

	/** Returns the fully qualified name of a known type, or null if the name points outside the repository. */
	String resolve(TypeInfo from, String rawName) {
		if (types.containsKey(rawName)) {
			return rawName; // already fully qualified
		}
		int dot = rawName.indexOf('.');
		String first = dot < 0 ? rawName : rawName.substring(0, dot);
		String rest = dot < 0 ? "" : rawName.substring(dot);

		List<String> candidates = new ArrayList<>();
		String imported = from.imports().single().get(first);
		if (imported != null) {
			candidates.add(imported + rest);
		}
		candidates.add(from.fqn() + "." + rawName); // a type nested in this one
		from.enclosingFqns().forEach(outer -> candidates.add(outer + "." + rawName));
		candidates.add(from.packageName().isEmpty() ? rawName : from.packageName() + "." + rawName);
		from.imports().wildcards().forEach(pkg -> candidates.add(pkg + "." + rawName));

		return candidates.stream().filter(types::containsKey).findFirst().orElse(null);
	}

}
