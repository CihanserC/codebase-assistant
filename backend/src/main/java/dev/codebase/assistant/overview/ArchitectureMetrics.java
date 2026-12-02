package dev.codebase.assistant.overview;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.ToIntFunction;

import dev.codebase.assistant.graph.GraphRepository.EdgeRow;
import dev.codebase.assistant.graph.GraphRepository.NodeRow;

/**
 * Structure metrics from the code graph (tests left out):
 * <ul>
 * <li>per package, Robert C. Martin's afferent (Ca) and efferent (Ce) coupling, instability I = Ce / (Ca + Ce),
 * abstractness A (share of interfaces) and the distance from the main sequence D = |A + I - 1|</li>
 * <li>the types most depended on (fan-in) and depending on most (fan-out), and the largest types</li>
 * <li>cycles between packages (strongly connected components)</li>
 * </ul>
 */
public final class ArchitectureMetrics {

	static final int TOP = 10;

	/** A type with at least this many methods, or lines, is reported as large. */
	static final int LARGE_METHODS = 20;

	static final int LARGE_LINES = 400;

	public record PackageMetrics(String name, int types, int ca, int ce, double instability, double abstractness,
			double distance) {
	}

	public record TypeMetrics(String fqn, String name, String path, int line, int fanIn, int fanOut, int methods,
			int lines) {
	}

	public record Metrics(List<PackageMetrics> packages, List<TypeMetrics> mostUsed, List<TypeMetrics> mostDependent,
			List<TypeMetrics> largest, List<List<String>> packageCycles, int types, int references) {
	}

	private ArchitectureMetrics() {
	}

	public static Metrics compute(List<NodeRow> nodes, List<EdgeRow> edges) {
		Map<String, NodeRow> byFqn = new HashMap<>();
		nodes.forEach(node -> byFqn.put(node.fqn(), node));

		Map<String, Set<String>> dependents = new HashMap<>();
		Map<String, Set<String>> dependencies = new HashMap<>();
		Map<String, Set<String>> packageOut = new TreeMap<>();
		Map<String, Set<String>> packageIn = new TreeMap<>();
		for (EdgeRow edge : edges) {
			NodeRow from = byFqn.get(edge.fromFqn());
			NodeRow to = byFqn.get(edge.toFqn());
			if (from == null || to == null || from.fqn().equals(to.fqn())) {
				continue;
			}
			dependencies.computeIfAbsent(from.fqn(), key -> new LinkedHashSet<>()).add(to.fqn());
			dependents.computeIfAbsent(to.fqn(), key -> new LinkedHashSet<>()).add(from.fqn());
			if (!from.packageName().equals(to.packageName())) {
				packageOut.computeIfAbsent(from.packageName(), key -> new TreeSet<>()).add(to.packageName());
				packageIn.computeIfAbsent(to.packageName(), key -> new TreeSet<>()).add(from.packageName());
			}
		}

		Map<String, int[]> typeCounts = new TreeMap<>(); // package -> [types, interfaces]
		for (NodeRow node : nodes) {
			int[] counts = typeCounts.computeIfAbsent(node.packageName(), key -> new int[2]);
			counts[0]++;
			if (node.kind().equals("interface") || node.kind().equals("annotation")) {
				counts[1]++;
			}
		}
		List<PackageMetrics> packages = new ArrayList<>();
		typeCounts.forEach((name, counts) -> {
			int ca = packageIn.getOrDefault(name, Set.of()).size();
			int ce = packageOut.getOrDefault(name, Set.of()).size();
			double instability = ca + ce == 0 ? 0 : (double) ce / (ca + ce);
			double abstractness = counts[0] == 0 ? 0 : (double) counts[1] / counts[0];
			packages.add(new PackageMetrics(name, counts[0], ca, ce, round(instability), round(abstractness),
					round(Math.abs(abstractness + instability - 1))));
		});

		List<TypeMetrics> types = nodes.stream()
			.map(node -> new TypeMetrics(node.fqn(), node.name(), node.path(), node.startLine(),
					dependents.getOrDefault(node.fqn(), Set.of()).size(),
					dependencies.getOrDefault(node.fqn(), Set.of()).size(), node.methodCount(),
					node.endLine() - node.startLine() + 1))
			.toList();
		List<TypeMetrics> mostUsed = top(types, TypeMetrics::fanIn);
		List<TypeMetrics> mostDependent = top(types, TypeMetrics::fanOut);
		List<TypeMetrics> largest = types.stream()
			.filter(type -> !type.path().isEmpty() && (type.methods() >= LARGE_METHODS || type.lines() >= LARGE_LINES))
			.sorted(Comparator.comparingInt(TypeMetrics::lines).reversed())
			.limit(TOP)
			.toList();

		int references = dependencies.values().stream().mapToInt(Set::size).sum();
		return new Metrics(packages, mostUsed, mostDependent, largest, cycles(typeCounts.keySet(), packageOut),
				nodes.size(), references);
	}

	/** The types with the highest value of the metric, leaving out those where it is 0. */
	private static List<TypeMetrics> top(List<TypeMetrics> types, ToIntFunction<TypeMetrics> metric) {
		return types.stream()
			.filter(type -> metric.applyAsInt(type) > 0)
			.sorted(Comparator.comparingInt(metric).reversed().thenComparing(TypeMetrics::fqn))
			.limit(TOP)
			.toList();
	}

	/** Tarjan's strongly connected components with more than one package: the package cycles. */
	static List<List<String>> cycles(Set<String> packages, Map<String, Set<String>> out) {
		Map<String, Integer> index = new HashMap<>();
		Map<String, Integer> low = new HashMap<>();
		Deque<String> stack = new ArrayDeque<>();
		Set<String> onStack = new LinkedHashSet<>();
		List<List<String>> components = new ArrayList<>();
		int[] counter = { 0 };
		for (String start : packages) {
			if (!index.containsKey(start)) {
				strongConnect(start, out, index, low, stack, onStack, components, counter);
			}
		}
		components.sort(Comparator.comparingInt((List<String> c) -> c.size()).reversed());
		return components;
	}

	/** Iterative, so a long chain of packages cannot overflow the stack. */
	private static void strongConnect(String start, Map<String, Set<String>> out, Map<String, Integer> index,
			Map<String, Integer> low, Deque<String> stack, Set<String> onStack, List<List<String>> components,
			int[] counter) {
		Deque<Frame> work = new ArrayDeque<>();
		visit(start, index, low, stack, onStack, counter);
		work.push(new Frame(start, List.copyOf(out.getOrDefault(start, Set.of())).iterator()));
		while (!work.isEmpty()) {
			String node = work.peek().node();
			Iterator<String> successors = work.peek().successors();
			if (successors.hasNext()) {
				String next = successors.next();
				if (!index.containsKey(next)) {
					visit(next, index, low, stack, onStack, counter);
					work.push(new Frame(next, List.copyOf(out.getOrDefault(next, Set.of())).iterator()));
				}
				else if (onStack.contains(next)) {
					low.put(node, Math.min(low.get(node), index.get(next)));
				}
				continue;
			}
			work.pop();
			if (!work.isEmpty()) {
				String parent = work.peek().node();
				low.put(parent, Math.min(low.get(parent), low.get(node)));
			}
			if (low.get(node).equals(index.get(node))) {
				List<String> component = new ArrayList<>();
				String member;
				do {
					member = stack.pop();
					onStack.remove(member);
					component.add(member);
				}
				while (!member.equals(node));
				if (component.size() > 1) {
					component.sort(null);
					components.add(component);
				}
			}
		}
	}

	/** A package being visited, and the successors still to look at. */
	private record Frame(String node, Iterator<String> successors) {
	}

	private static void visit(String node, Map<String, Integer> index, Map<String, Integer> low, Deque<String> stack,
			Set<String> onStack, int[] counter) {
		index.put(node, counter[0]);
		low.put(node, counter[0]);
		counter[0]++;
		stack.push(node);
		onStack.add(node);
	}

	private static double round(double value) {
		return Math.round(value * 100) / 100.0;
	}

}
