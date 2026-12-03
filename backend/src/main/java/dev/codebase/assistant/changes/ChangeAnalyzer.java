package dev.codebase.assistant.changes;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

import dev.codebase.assistant.architecture.ArchitectureController;
import dev.codebase.assistant.architecture.RuleChecker.RuleResult;
import dev.codebase.assistant.architecture.RuleChecker.Violation;
import dev.codebase.assistant.calls.CallTrees;
import dev.codebase.assistant.calls.CallTrees.AffectedEndpoint;
import dev.codebase.assistant.calls.CallTrees.Impact;
import dev.codebase.assistant.calls.CallTrees.MethodRef;
import dev.codebase.assistant.graph.CallGraphBuilder.Method;
import dev.codebase.assistant.graph.GraphBuilder;
import dev.codebase.assistant.graph.GraphBuilder.Graph;
import dev.codebase.assistant.graph.GraphRepository.EdgeRow;
import dev.codebase.assistant.graph.GraphRepository.NodeRow;
import dev.codebase.assistant.history.Hotspots;
import dev.codebase.assistant.ingestion.CodeModel;
import dev.codebase.assistant.overview.ArchitectureMetrics;
import dev.codebase.assistant.overview.Overview;
import dev.codebase.assistant.overview.OverviewAnalyzer;

/**
 * What a change (a branch, a pull request) does to a repository, read from the code before and after it: which
 * methods it adds, changes and removes, what those reach (endpoints, tests, the packages that depend on them), and
 * whether it breaks an architecture rule or closes a package cycle. Both sides are parsed the way indexing parses a
 * repository, so the branch does not have to be indexed.
 */
public final class ChangeAnalyzer {

	/** The most changed methods whose reach is followed; a larger change is summed up by its files. */
	static final int MAX_METHODS = 300;

	/**
	 * A file of the change.
	 *
	 * @param change "added", "modified", "deleted", "renamed" or "copied"
	 * @param newLines the changed line ranges after the change, first and last line (1-based, inclusive); a deletion
	 * between two lines is the line before it
	 * @param oldLines the same before the change
	 */
	public record FileDiff(String path, String oldPath, String change, int added, int removed, List<int[]> newLines,
			List<int[]> oldLines) {
	}

	public record FileChange(String path, String oldPath, String change, int added, int removed, String language,
			boolean test, boolean hotspot) {
	}

	/**
	 * @param change "added", "modified" or "removed"
	 * @param callers how many methods call it directly; endpoints and tests count those its change reaches
	 */
	public record ChangedMethod(MethodRef method, String change, int callers, int endpoints, int tests) {
	}

	/** @param via the changed methods through which the change reaches the endpoint */
	public record ReachedEndpoint(String method, String path, String handler, String file, int line,
			List<String> via) {
	}

	/**
	 * A package with changed types.
	 *
	 * @param dependents the types of other packages that use a changed type, and their packages
	 */
	public record PackageChange(String name, List<String> changedTypes, int dependents,
			List<String> dependentPackages) {
	}

	public record RuleViolation(String rule, Violation violation) {
	}

	/**
	 * @param newViolations architecture rules the change breaks; fixed are those it repairs
	 * @param newCycles package cycles the change closes
	 */
	public record Analysis(List<FileChange> files, List<ChangedMethod> methods, List<ReachedEndpoint> endpoints,
			List<MethodRef> tests, List<PackageChange> packages, List<RuleViolation> newViolations,
			List<RuleViolation> fixedViolations, List<List<String>> newCycles, boolean truncated) {
	}

	private ChangeAnalyzer() {
	}

	/**
	 * @param ownRules the repository's own architecture rules (YAML), or null for the defaults
	 * @param hotspots the paths the last hotspot report lists
	 */
	public static Analysis analyze(List<FileDiff> diffs, Map<String, String> baseFiles, Map<String, String> headFiles,
			String ownRules, Set<String> hotspots) {
		CodeModel base = CodeModel.of(baseFiles);
		CodeModel head = CodeModel.of(headFiles);
		Overview headOverview = overview(headFiles);
		Overview baseOverview = overview(baseFiles);

		List<FileChange> files = diffs.stream()
			.map(d -> new FileChange(d.path(), d.oldPath(), d.change(), d.added(), d.removed(), Hotspots.language(d.path()),
					GraphBuilder.isTestPath(d.path()), hotspots.contains(d.path())))
			.toList();

		// Methods touched by a changed line, on the side where the line is
		Map<String, Method> headMethods = byId(head.calls().methods());
		Map<String, Method> baseMethods = byId(base.calls().methods());
		Map<String, List<Method>> headByPath = byPath(head.calls().methods());
		Map<String, List<Method>> baseByPath = byPath(base.calls().methods());
		Map<String, String> changes = new LinkedHashMap<>();
		for (FileDiff diff : diffs) {
			if (!diff.change().equals("deleted")) {
				for (Method method : headByPath.getOrDefault(diff.path(), List.of())) {
					if (diff.change().equals("added") || touches(method, diff.newLines())) {
						changes.putIfAbsent(method.id(), baseMethods.containsKey(method.id()) ? "modified" : "added");
					}
				}
			}
			if (!diff.change().equals("added")) {
				String oldPath = diff.oldPath() == null ? diff.path() : diff.oldPath();
				for (Method method : baseByPath.getOrDefault(oldPath, List.of())) {
					if ((diff.change().equals("deleted") || touches(method, diff.oldLines()))
							&& !headMethods.containsKey(method.id())) {
						changes.putIfAbsent(method.id(), "removed");
					}
				}
			}
		}

		CallTrees headTrees = new CallTrees(head.calls());
		CallTrees baseTrees = new CallTrees(base.calls());
		List<ChangedMethod> methods = new ArrayList<>();
		Map<String, ReachedEndpoint> endpoints = new LinkedHashMap<>();
		Map<String, MethodRef> tests = new TreeMap<>();
		boolean truncated = changes.size() > MAX_METHODS;
		changes.entrySet().stream().limit(MAX_METHODS).forEach(entry -> {
			boolean removed = entry.getValue().equals("removed");
			Impact impact = removed ? baseTrees.impact(entry.getKey(), 1, true, baseOverview.endpoints())
					: headTrees.impact(entry.getKey(), 1, true, headOverview.endpoints());
			String label = label(impact.method());
			for (AffectedEndpoint endpoint : impact.endpoints()) {
				ReachedEndpoint reached = endpoints.computeIfAbsent(endpoint.method() + " " + endpoint.path(),
						key -> new ReachedEndpoint(endpoint.method(), endpoint.path(), endpoint.handler(),
								endpoint.file(), endpoint.line(), new ArrayList<>()));
				if (reached.via().size() < 3 && !reached.via().contains(label)) {
					reached.via().add(label);
				}
			}
			impact.tests().forEach(test -> tests.putIfAbsent(test.id(), test));
			methods.add(new ChangedMethod(impact.method(), entry.getValue(), impact.callers().children().size(),
					impact.endpoints().size(), impact.tests().size()));
		});
		methods.sort(Comparator.comparingInt((ChangedMethod m) -> m.method().test() ? 1 : 0)
			.thenComparing(Comparator.comparingInt(ChangedMethod::endpoints).reversed())
			.thenComparing(Comparator.comparingInt(ChangedMethod::callers).reversed())
			.thenComparing(m -> m.method().id()));

		Graph headGraph = head.graph();
		List<NodeRow> headNodes = rows(headGraph);
		List<EdgeRow> headEdges = edgeRows(headGraph, headNodes);
		List<NodeRow> baseNodes = rows(base.graph());
		List<EdgeRow> baseEdges = edgeRows(base.graph(), baseNodes);

		Set<String> entities = headOverview.entities().stream().map(Overview.Entity::name).collect(Collectors.toSet());
		ArchitectureController.Effective after = ArchitectureController.effective(ownRules, headNodes, headEdges,
				entities);
		ArchitectureController.Effective before = ArchitectureController.effective(after.rules(), baseNodes, baseEdges,
				baseOverview.entities().stream().map(Overview.Entity::name).collect(Collectors.toSet()));
		Map<String, RuleViolation> afterViolations = violations(after.report().rules());
		Map<String, RuleViolation> beforeViolations = violations(before.report().rules());

		Set<Set<String>> baseCycles = ArchitectureMetrics.compute(baseNodes, baseEdges)
			.packageCycles()
			.stream()
			.map(Set::copyOf)
			.collect(Collectors.toSet());
		List<List<String>> newCycles = ArchitectureMetrics.compute(headNodes, headEdges)
			.packageCycles()
			.stream()
			.filter(cycle -> !baseCycles.contains(Set.copyOf(cycle)))
			.toList();

		return new Analysis(files, methods, List.copyOf(endpoints.values()), List.copyOf(tests.values()),
				packages(diffs, headNodes, headEdges), difference(afterViolations, beforeViolations),
				difference(beforeViolations, afterViolations), newCycles, truncated);
	}

	private static Overview overview(Map<String, String> files) {
		OverviewAnalyzer analyzer = new OverviewAnalyzer();
		files.forEach(analyzer::add);
		return analyzer.build();
	}

	/** Whether a changed line range falls inside the method's lines. */
	static boolean touches(Method method, List<int[]> ranges) {
		if (!method.declared()) {
			return false;
		}
		for (int[] range : ranges) {
			if (range[0] <= method.endLine() && range[1] >= method.startLine()) {
				return true;
			}
		}
		return false;
	}

	private static String label(MethodRef method) {
		return method.name().startsWith("new ") ? method.signature() : method.type() + "." + method.name();
	}

	/** Types of changed files and the types of other packages that use them, by package. */
	private static List<PackageChange> packages(List<FileDiff> diffs, List<NodeRow> nodes, List<EdgeRow> edges) {
		Set<String> changedPaths = diffs.stream().map(FileDiff::path).collect(Collectors.toSet());
		Map<String, NodeRow> byFqn = new HashMap<>();
		nodes.forEach(node -> byFqn.put(node.fqn(), node));
		Map<String, Set<String>> changedTypes = new TreeMap<>();
		Set<String> changedFqns = new HashSet<>();
		for (NodeRow node : nodes) {
			if (changedPaths.contains(node.path())) {
				changedTypes.computeIfAbsent(node.packageName(), key -> new TreeSet<>()).add(node.name());
				changedFqns.add(node.fqn());
			}
		}
		Map<String, Set<String>> dependents = new HashMap<>();
		for (EdgeRow edge : edges) {
			NodeRow from = byFqn.get(edge.fromFqn());
			NodeRow to = byFqn.get(edge.toFqn());
			if (from != null && to != null && changedFqns.contains(to.fqn()) && !changedFqns.contains(from.fqn())
					&& !from.packageName().equals(to.packageName())) {
				dependents.computeIfAbsent(to.packageName(), key -> new LinkedHashSet<>()).add(from.fqn());
			}
		}
		List<PackageChange> packages = new ArrayList<>();
		changedTypes.forEach((name, types) -> {
			Set<String> users = dependents.getOrDefault(name, Set.of());
			Set<String> userPackages = users.stream().map(fqn -> byFqn.get(fqn).packageName())
				.collect(Collectors.toCollection(TreeSet::new));
			packages.add(new PackageChange(name, List.copyOf(types), users.size(), List.copyOf(userPackages)));
		});
		packages.sort(Comparator.comparingInt(PackageChange::dependents).reversed().thenComparing(PackageChange::name));
		return packages;
	}

	private static Map<String, RuleViolation> violations(List<RuleResult> rules) {
		Map<String, RuleViolation> violations = new LinkedHashMap<>();
		for (RuleResult rule : rules) {
			for (Violation violation : rule.violations()) {
				violations.putIfAbsent(rule.rule() + "|" + violation.from().fqn() + "|" + violation.to().fqn() + "|"
						+ violation.kind(), new RuleViolation(rule.rule(), violation));
			}
		}
		return violations;
	}

	private static List<RuleViolation> difference(Map<String, RuleViolation> a, Map<String, RuleViolation> b) {
		return a.entrySet().stream().filter(e -> !b.containsKey(e.getKey())).map(Map.Entry::getValue).toList();
	}

	private static Map<String, Method> byId(List<Method> methods) {
		Map<String, Method> byId = new HashMap<>();
		methods.forEach(method -> byId.put(method.id(), method));
		return byId;
	}

	private static Map<String, List<Method>> byPath(List<Method> methods) {
		Map<String, List<Method>> byPath = new HashMap<>();
		methods.stream()
			.filter(Method::declared)
			.forEach(method -> byPath.computeIfAbsent(method.path(), key -> new ArrayList<>()).add(method));
		return byPath;
	}

	/** The graph's types as stored rows, tests left out (as the architecture views leave them out). */
	static List<NodeRow> rows(Graph graph) {
		return graph.nodes()
			.stream()
			.filter(node -> !node.test())
			.map(node -> new NodeRow(node.fqn(), node.name(), node.packageName(), node.kind(), node.path(),
					node.startLine(), node.endLine(), node.methodCount(), node.test()))
			.toList();
	}

	static List<EdgeRow> edgeRows(Graph graph, List<NodeRow> nodes) {
		Set<String> kept = nodes.stream().map(NodeRow::fqn).collect(Collectors.toSet());
		return graph.edges()
			.stream()
			.filter(edge -> kept.contains(edge.from()) && kept.contains(edge.to()))
			.map(edge -> new EdgeRow(edge.from(), edge.to(), edge.kind(), edge.weight()))
			.toList();
	}

}
