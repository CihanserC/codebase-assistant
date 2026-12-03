package dev.codebase.assistant.summary;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import dev.codebase.assistant.graph.CallGraphBuilder.Method;
import dev.codebase.assistant.graph.GraphRepository.EdgeRow;
import dev.codebase.assistant.graph.GraphRepository.NodeRow;
import dev.codebase.assistant.graph.JavaCallExtractor;
import dev.codebase.assistant.overview.Overview;

/**
 * What a model is told about each package, built from the code graph and the call graph: its types with their
 * methods, the packages it uses and is used by, and the summaries of its subpackages. Packages are summarized from
 * the deepest up, so a package's summary can build on those of its subpackages (a hierarchy of summaries).
 */
public final class PackageDigest {

	/** The name under which the summary of the whole repository is stored. */
	public static final String REPOSITORY = "*";

	static final int MAX_TYPES = 25;

	static final int MAX_METHODS = 10;

	static final int MAX_RELATED = 8;

	/**
	 * A package to summarize.
	 *
	 * @param parent the nearest enclosing package that is summarized too; null at the top
	 * @param children the packages whose parent this one is
	 */
	public record Package(String name, List<NodeRow> types, List<String> uses, List<String> usedBy, String parent,
			List<String> children) {

		/** Dots between the parts of its name: the deeper ones are summarized first. */
		int depth() {
			return name.isEmpty() ? 0 : name.split("\\.").length;
		}

	}

	private PackageDigest() {
	}

	/**
	 * The packages with the most types, at most max, deepest first. Tests are left out: they describe the code, they
	 * are not part of what it does.
	 */
	public static List<Package> plan(List<NodeRow> nodes, List<EdgeRow> edges, int max) {
		Map<String, List<NodeRow>> byPackage = new HashMap<>();
		Map<String, String> packageOf = new HashMap<>();
		for (NodeRow node : nodes) {
			if (!node.test()) {
				byPackage.computeIfAbsent(node.packageName(), key -> new ArrayList<>()).add(node);
				packageOf.put(node.fqn(), node.packageName());
			}
		}
		Set<String> chosen = byPackage.entrySet()
			.stream()
			.sorted(Comparator.<Map.Entry<String, List<NodeRow>>>comparingInt(e -> e.getValue().size())
				.reversed()
				.thenComparing(Map.Entry::getKey))
			.limit(max)
			.map(Map.Entry::getKey)
			.collect(Collectors.toCollection(TreeSet::new));

		Map<String, Set<String>> uses = new HashMap<>();
		Map<String, Set<String>> usedBy = new HashMap<>();
		for (EdgeRow edge : edges) {
			String from = packageOf.get(edge.fromFqn());
			String to = packageOf.get(edge.toFqn());
			if (from != null && to != null && !from.equals(to)) {
				uses.computeIfAbsent(from, key -> new TreeSet<>()).add(to);
				usedBy.computeIfAbsent(to, key -> new TreeSet<>()).add(from);
			}
		}

		Map<String, String> parents = new HashMap<>();
		Map<String, List<String>> children = new HashMap<>();
		for (String name : chosen) {
			String parent = null;
			for (String other : chosen) {
				if (!other.equals(name) && (other.isEmpty() || name.startsWith(other + "."))
						&& (parent == null || other.length() > parent.length())) {
					parent = other;
				}
			}
			if (parent != null) {
				parents.put(name, parent);
				children.computeIfAbsent(parent, key -> new ArrayList<>()).add(name);
			}
		}
		List<Package> packages = new ArrayList<>();
		for (String name : chosen) {
			List<NodeRow> types = byPackage.get(name)
				.stream()
				.sorted(Comparator.comparingInt(NodeRow::methodCount).reversed().thenComparing(NodeRow::name))
				.toList();
			packages.add(new Package(name, types, List.copyOf(uses.getOrDefault(name, Set.of())),
					List.copyOf(usedBy.getOrDefault(name, Set.of())), parents.get(name),
					List.copyOf(children.getOrDefault(name, List.of()))));
		}
		packages.sort(Comparator.comparingInt(Package::depth).reversed().thenComparing(Package::name));
		return packages;
	}

	/**
	 * The text a model summarizes a package from.
	 *
	 * @param methodsByType the declared methods of the call graph by type
	 * @param summaries the summaries written so far, by package (for the subpackages)
	 */
	public static String describe(Package pkg, Map<String, List<Method>> methodsByType, Map<String, String> summaries) {
		StringBuilder text = new StringBuilder("Package: ").append(pkg.name().isEmpty() ? "(root)" : pkg.name())
			.append("\nTypes (").append(pkg.types().size()).append("):\n");
		for (NodeRow type : pkg.types().stream().limit(MAX_TYPES).toList()) {
			text.append("- ").append(type.kind()).append(' ').append(type.name());
			List<String> methods = methodsByType.getOrDefault(type.fqn(), List.of())
				.stream()
				.filter(Method::declared)
				.map(Method::name)
				.filter(name -> !name.equals(JavaCallExtractor.CONSTRUCTOR))
				.distinct()
				.limit(MAX_METHODS)
				.toList();
			if (!methods.isEmpty()) {
				text.append(": ").append(String.join(", ", methods));
			}
			text.append('\n');
		}
		if (pkg.types().size() > MAX_TYPES) {
			text.append("- and ").append(pkg.types().size() - MAX_TYPES).append(" more\n");
		}
		related(text, "Uses packages", pkg.uses());
		related(text, "Used by packages", pkg.usedBy());
		List<String> written = pkg.children().stream().filter(summaries::containsKey).toList();
		if (!written.isEmpty()) {
			text.append("Subpackages:\n");
			written.forEach(child -> text.append("- ").append(child).append(": ").append(summaries.get(child)).append('\n'));
		}
		return text.toString().strip();
	}

	private static void related(StringBuilder text, String label, List<String> packages) {
		if (!packages.isEmpty()) {
			text.append(label).append(": ")
				.append(packages.stream().limit(MAX_RELATED).map(p -> p.isEmpty() ? "(root)" : p)
					.collect(Collectors.joining(", ")));
			if (packages.size() > MAX_RELATED) {
				text.append(" and ").append(packages.size() - MAX_RELATED).append(" more");
			}
			text.append('\n');
		}
	}

	/**
	 * The text a model summarizes the whole repository from: the overview's facts and the summaries of the top
	 * packages (those without a parent), which in turn build on their subpackages.
	 */
	public static String describeRepository(String name, Overview overview, List<Package> packages,
			Map<String, String> summaries) {
		StringBuilder text = new StringBuilder("Repository: ").append(name).append('\n');
		if (overview != null) {
			if (!overview.languages().isEmpty()) {
				text.append("Languages: ")
					.append(overview.languages().stream().limit(5).map(Overview.Language::name)
						.collect(Collectors.joining(", ")))
					.append('\n');
			}
			if (!overview.frameworks().isEmpty()) {
				text.append("Frameworks: ").append(String.join(", ", overview.frameworks())).append('\n');
			}
			if (!overview.entryPoints().isEmpty()) {
				text.append("Entry points: ")
					.append(overview.entryPoints().stream().limit(4).map(e -> e.name() + " (" + e.path() + ")")
						.collect(Collectors.joining("; ")))
					.append('\n');
			}
			if (!overview.endpoints().isEmpty()) {
				text.append("HTTP endpoints: ").append(overview.endpoints().size()).append('\n');
			}
			if (!overview.entities().isEmpty()) {
				text.append("Data model: ")
					.append(overview.entities().stream().limit(12).map(Overview.Entity::name)
						.collect(Collectors.joining(", ")))
					.append('\n');
			}
			if (overview.readme() != null && !overview.readme().isBlank()) {
				String readme = overview.readme().strip();
				text.append("README (start): ").append(readme, 0, Math.min(800, readme.length())).append('\n');
			}
		}
		Set<String> top = new LinkedHashSet<>();
		packages.stream()
			.filter(p -> p.parent() == null)
			.sorted(Comparator.comparingInt((Package p) -> p.types().size()).reversed())
			.forEach(p -> top.add(p.name()));
		StringBuilder list = new StringBuilder();
		for (String pkg : top) {
			String summary = summaries.get(pkg);
			if (summary != null && list.length() < 5000) {
				list.append("- ").append(pkg.isEmpty() ? "(root)" : pkg).append(": ").append(summary).append('\n');
			}
		}
		if (!list.isEmpty()) {
			text.append("Packages:\n").append(list);
		}
		return text.toString().strip();
	}

}
