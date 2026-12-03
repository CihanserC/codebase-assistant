package dev.codebase.assistant.graph;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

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

	private Map<String, String> suffixes = Map.of();

	public void add(List<TypeInfo> fileTypes) {
		for (TypeInfo type : fileTypes) {
			TypeInfo existing = types.get(type.fqn());
			if (existing == null) {
				types.put(type.fqn(), type);
			}
			else if (isPackageModule(existing) && isPackageModule(type) && !existing.path().equals(type.path())) {
				// The functions of a Go or Swift package are spread over its files
				types.put(type.fqn(), merge(existing, type));
			}
		}
	}

	/** The module node of a package whose files share their functions (Go, Swift): one node for all the files. */
	private static boolean isPackageModule(TypeInfo type) {
		return "module".equals(type.kind()) && (type.path().endsWith(".go") || type.path().endsWith(".swift"));
	}

	private static TypeInfo merge(TypeInfo first, TypeInfo other) {
		Map<String, Integer> uses = new LinkedHashMap<>(first.uses());
		other.uses().forEach((name, count) -> uses.merge(name, count, Integer::sum));
		Map<String, String> single = new LinkedHashMap<>(other.imports().single());
		single.putAll(first.imports().single());
		List<String> wildcards = new ArrayList<>(first.imports().wildcards());
		other.imports().wildcards().stream().filter(w -> !wildcards.contains(w)).forEach(wildcards::add);
		return new TypeInfo(first.fqn(), first.name(), first.packageName(), first.kind(), first.path(),
				first.startLine(), first.endLine(), first.methodCount() + other.methodCount(), first.extendsNames(),
				first.implementsNames(), uses, first.enclosingFqns(),
				new JavaGraphExtractor.Imports(single, wildcards));
	}

	/** Every type of the repository. */
	java.util.Collection<TypeInfo> all() {
		return types.values();
	}

	/** A type of the repository by its fully qualified name; null for anything else. */
	TypeInfo type(String fqn) {
		return types.get(fqn);
	}

	/** Folders that only hold tests, in the common layouts of the supported languages. */
	private static final Set<String> TEST_FOLDERS = Set.of("test", "tests", "__tests__", "spec", "specs", "e2e");

	/** FooTest.java, FooTests.cs, test_foo.py, foo_test.py, foo.test.ts, foo.spec.tsx */
	private static final Pattern TEST_FILE = Pattern.compile(
			"(?:test_.*|.*_test|.*\\.(?:test|spec)|.*[a-z0-9](?:Test|Tests|Spec))\\.\\w+");

	/** Test sources are hidden from the graph by default: they use everything and would clutter it. */
	public static boolean isTestPath(String path) {
		String normalized = path.replace('\\', '/');
		String[] segments = normalized.split("/");
		for (int i = 0; i < segments.length - 1; i++) {
			if (TEST_FOLDERS.contains(segments[i].toLowerCase(Locale.ROOT))) {
				return true;
			}
		}
		return TEST_FILE.matcher(segments[segments.length - 1]).matches();
	}

	public Graph build() {
		suffixes = suffixIndex(types.keySet());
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

		// An import may point to several names, separated by "|": the extractors of languages whose imports name a
		// file rather than a type cannot tell whether "./x" holds a class, or is a module of functions
		List<String> imported = new ArrayList<>();
		String importedNames = from.imports().single().get(first);
		if (importedNames != null) {
			for (String name : importedNames.split("\\|")) {
				imported.add(name + rest);
			}
		}

		List<String> candidates = new ArrayList<>(imported);
		candidates.add(from.fqn() + "." + rawName); // a type nested in this one
		from.enclosingFqns().forEach(outer -> candidates.add(outer + "." + rawName));
		candidates.add(from.packageName().isEmpty() ? rawName : from.packageName() + "." + rawName);
		from.imports().wildcards().forEach(pkg -> candidates.add(pkg + "." + rawName));

		return candidates.stream().filter(types::containsKey).findFirst().orElseGet(() -> viaSuffix(imported));
	}

	/**
	 * Imports through a path alias or a base folder ("components/Button" for src/components/Button.tsx) name only the
	 * end of the type's name: accepted when exactly one type ends with it.
	 */
	private String viaSuffix(List<String> imported) {
		for (String candidate : imported) {
			if (candidate.indexOf('.') < 0) {
				continue; // a single name would match far too much
			}
			String found = suffixes.get(candidate);
			if (found != null && !found.isEmpty()) {
				return found;
			}
		}
		return null;
	}

	/** Every name that a qualified name ends with, to the qualified name: "" when two names end alike. */
	private static Map<String, String> suffixIndex(Collection<String> names) {
		Map<String, String> index = new HashMap<>();
		for (String name : names) {
			for (int dot = name.indexOf('.'); dot >= 0; dot = name.indexOf('.', dot + 1)) {
				index.merge(name.substring(dot + 1), name, (a, b) -> "");
			}
		}
		return index;
	}

}
