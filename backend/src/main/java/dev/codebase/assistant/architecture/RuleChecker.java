package dev.codebase.assistant.architecture;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import dev.codebase.assistant.architecture.RuleSet.Kind;
import dev.codebase.assistant.architecture.RuleSet.Rule;
import dev.codebase.assistant.graph.GraphRepository.EdgeRow;
import dev.codebase.assistant.graph.GraphRepository.NodeRow;

/**
 * Checks a {@link RuleSet} against a code graph: every type gets the first layer whose pattern matches it, and every
 * edge (uses, extends, implements) between two layers is held against the rules of the layer it starts in.
 */
public final class RuleChecker {

	/** A type of the graph, as a violation shows it. */
	public record TypeRef(String fqn, String name, String layer, String path, int line) {
	}

	/** @param kind the edge: "uses", "extends" or "implements"; weight is how often the reference occurs */
	public record Violation(TypeRef from, TypeRef to, String kind, int weight) {
	}

	/**
	 * @param violations the first {@link #MAX_VIOLATIONS}, heaviest first; count is all of them
	 * @param applies false when the rule's layer, or every layer it names, has no types: then it is not kept, it
	 * says nothing about this code
	 */
	public record RuleResult(String rule, String layer, boolean applies, int count, List<Violation> violations) {
	}

	public record Layer(String name, List<String> patterns, int types) {
	}

	/** @param unassigned types in no layer; rules do not apply to them */
	public record Report(List<Layer> layers, List<RuleResult> rules, int unassigned) {
	}

	static final int MAX_VIOLATIONS = 50;

	private RuleChecker() {
	}

	public static Report check(RuleSet rules, List<NodeRow> nodes, List<EdgeRow> edges, Set<String> entityNames) {
		Map<String, TypeRef> types = new HashMap<>();
		Map<String, Integer> counts = new LinkedHashMap<>();
		rules.layers().keySet().forEach(name -> counts.put(name, 0));
		Map<String, List<Predicate<NodeRow>>> matchers = new LinkedHashMap<>();
		rules.layers().forEach((name, patterns) -> matchers.put(name,
				patterns.stream().map(pattern -> matcher(pattern, entityNames)).toList()));
		int unassigned = 0;
		for (NodeRow node : nodes) {
			String layer = layerOf(node, matchers);
			types.put(node.fqn(), new TypeRef(node.fqn(), node.name(), layer, node.path(), node.startLine()));
			if (layer == null) {
				unassigned++;
			}
			else {
				counts.merge(layer, 1, Integer::sum);
			}
		}

		List<RuleResult> results = new ArrayList<>();
		for (Rule rule : rules.rules()) {
			List<Violation> violations = new ArrayList<>();
			for (EdgeRow edge : edges) {
				TypeRef from = types.get(edge.fromFqn());
				TypeRef to = types.get(edge.toFqn());
				if (from != null && to != null && rule.layer().equals(from.layer()) && breaks(rule, to.layer())) {
					violations.add(new Violation(from, to, edge.kind(), edge.weight()));
				}
			}
			violations.sort(Comparator.comparingInt(Violation::weight)
				.reversed()
				.thenComparing(v -> v.from().fqn())
				.thenComparing(v -> v.to().fqn()));
			boolean applies = counts.get(rule.layer()) > 0 && (rule.kind() == Kind.MAY_ONLY_USE
					|| rule.targets().stream().anyMatch(target -> counts.get(target) > 0));
			results.add(new RuleResult(rule.text(), rule.layer(), applies, violations.size(),
					List.copyOf(violations.subList(0, Math.min(MAX_VIOLATIONS, violations.size())))));
		}
		List<Layer> layers = rules.layers()
			.entrySet()
			.stream()
			.map(entry -> new Layer(entry.getKey(), entry.getValue(), counts.get(entry.getKey())))
			.toList();
		return new Report(layers, results, unassigned);
	}

	/** Whether the rule forbids an edge from its layer to a type of {@code target} (null: in no layer). */
	private static boolean breaks(Rule rule, String target) {
		if (rule.kind() == Kind.MUST_NOT_USE) {
			return target != null && rule.targets().contains(target);
		}
		return target != null && !target.equals(rule.layer()) && !rule.targets().contains(target);
	}

	static String layerOf(NodeRow node, Map<String, List<Predicate<NodeRow>>> matchers) {
		for (Map.Entry<String, List<Predicate<NodeRow>>> layer : matchers.entrySet()) {
			for (Predicate<NodeRow> matcher : layer.getValue()) {
				if (matcher.test(node)) {
					return layer.getKey();
				}
			}
		}
		return null;
	}

	/** See {@link RuleSet}: "@entity", a path (has "/"), a package (has "."), or a type name. */
	static Predicate<NodeRow> matcher(String pattern, Set<String> entityNames) {
		if (pattern.equals("@entity")) {
			return node -> entityNames.contains(node.name());
		}
		if (pattern.contains("/")) {
			Pattern regex = glob(pattern, '/');
			return node -> node.path() != null && regex.matcher(node.path()).matches();
		}
		if (pattern.contains(".")) {
			Pattern regex = glob(pattern, '.');
			return node -> node.packageName() != null && regex.matcher(node.packageName()).matches();
		}
		Pattern regex = glob(pattern, '\0');
		return node -> regex.matcher(node.name()).matches();
	}

	/** "**" is anything, "*" anything but the separator, "?" one character but the separator. */
	static Pattern glob(String glob, char separator) {
		String notSeparator = separator == '\0' ? "." : "[^" + Pattern.quote(String.valueOf(separator)) + "]";
		StringBuilder regex = new StringBuilder();
		for (int i = 0; i < glob.length(); i++) {
			char c = glob.charAt(i);
			if (c == '*' && i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
				i++;
				// "**/" also matches no folder at all: "**/controllers/**" matches "controllers/a.ts"
				if (i + 1 < glob.length() && glob.charAt(i + 1) == separator) {
					i++;
					regex.append("(?:.*").append(Pattern.quote(String.valueOf(separator))).append(")?");
				}
				else {
					regex.append(".*");
				}
			}
			else if (c == '*') {
				regex.append(notSeparator).append('*');
			}
			else if (c == '?') {
				regex.append(notSeparator);
			}
			else {
				regex.append(Pattern.quote(String.valueOf(c)));
			}
		}
		return Pattern.compile(regex.toString());
	}

}
