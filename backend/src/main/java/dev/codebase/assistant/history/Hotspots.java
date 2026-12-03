package dev.codebase.assistant.history;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.codebase.assistant.graph.CallGraphBuilder.Method;
import dev.codebase.assistant.graph.Code;
import dev.codebase.assistant.graph.GraphBuilder;
import dev.codebase.assistant.graph.GraphExtractors;
import dev.codebase.assistant.graph.JavaCallExtractor;
import dev.codebase.assistant.history.Churn.FileChurn;

/**
 * Hotspots: code that is both complicated and often changed. Complexity alone is not a problem when nobody touches
 * the code, and frequent changes to simple code are cheap; where both meet, bugs and slow work collect, so that is
 * where a refactoring pays off first (Adam Tornhill's "Your Code as a Crime Scene").
 * <p>
 * Complexity is counted without a parser, like McCabe's cyclomatic complexity: one for each decision point (if,
 * loops, case, catch, &&, ||, the ternary operator) in the code without its comments and strings.
 */
public final class Hotspots {

	/** How many hotspots a report lists. */
	static final int TOP = 30;

	/** @param complexity 1 + its decision points */
	public record MethodComplexity(String name, int line, int complexity) {
	}

	/**
	 * @param commits commits that changed the file in the period; authors is how many people made them
	 * @param lines lines of code, without blank and comment lines
	 * @param complexity the decision points of the whole file
	 * @param score commits relative to the most changed file times complexity relative to the most complex one,
	 * from 0 to 1
	 * @param worstMethod the method with the highest complexity, when the call graph knows the file's methods
	 */
	public record Hotspot(String path, String language, int commits, int authors, int added, int removed,
			Instant lastChange, int lines, int complexity, double score, MethodComplexity worstMethod, boolean test) {
	}

	/**
	 * @param branch the branch whose history was read; headSha its commit
	 * @param months how far back the history was read; 0 for all of it
	 * @param commits commits read (merges left out); truncated when the limit stopped the walk
	 * @param filesChanged files of today's code that changed in the period
	 */
	public record Report(String branch, String headSha, int months, int commits, boolean truncated, Instant from,
			Instant to, int authors, int filesChanged, List<Hotspot> hotspots) {
	}

	private static final Map<String, String> CODE = Map.ofEntries(Map.entry("java", "Java"), Map.entry("kt", "Kotlin"),
			Map.entry("kts", "Kotlin"), Map.entry("scala", "Scala"), Map.entry("groovy", "Groovy"),
			Map.entry("ts", "TypeScript"), Map.entry("tsx", "TypeScript"), Map.entry("mts", "TypeScript"),
			Map.entry("cts", "TypeScript"), Map.entry("js", "JavaScript"), Map.entry("jsx", "JavaScript"),
			Map.entry("mjs", "JavaScript"), Map.entry("cjs", "JavaScript"), Map.entry("vue", "Vue"),
			Map.entry("svelte", "Svelte"), Map.entry("py", "Python"), Map.entry("go", "Go"), Map.entry("rs", "Rust"),
			Map.entry("php", "PHP"), Map.entry("rb", "Ruby"), Map.entry("swift", "Swift"), Map.entry("cs", "C#"),
			Map.entry("c", "C"), Map.entry("h", "C"), Map.entry("cpp", "C++"), Map.entry("cc", "C++"),
			Map.entry("hpp", "C++"));

	/** Decision points of the C-like languages; a ternary "?" stands between spaces (unlike "?.", "?:" or "T?"). */
	private static final Pattern C_DECISIONS = Pattern
		.compile("\\b(?:if|for|foreach|while|case|catch|when|guard)\\b|&&|\\|\\||(?<=\\s)\\?(?=\\s)");

	private static final Pattern PYTHON_DECISIONS = Pattern
		.compile("\\b(?:if|elif|for|while|except|and|or|case|unless|until|rescue)\\b|&&|\\|\\|");

	private Hotspots() {
	}

	/** The language of a code file; null for anything else (configuration, documentation, data). */
	public static String language(String path) {
		String name = path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
		int dot = name.lastIndexOf('.');
		return dot < 0 ? null : CODE.get(name.substring(dot + 1));
	}

	/**
	 * @param files the code at the commit whose history was read, by path
	 * @param methods the declared methods of the call graph by path, for the worst method of each file
	 */
	public static List<Hotspot> rank(Map<String, FileChurn> churn, Map<String, String> files,
			Map<String, List<Method>> methods) {
		record Candidate(String path, String language, FileChurn churn, String code) {
		}
		List<Candidate> candidates = new ArrayList<>();
		churn.forEach((path, fileChurn) -> {
			String language = language(path);
			String content = files.get(path);
			if (language != null && content != null && !GraphExtractors.looksGenerated(content)) {
				candidates.add(new Candidate(path, language, fileChurn, blank(path, content)));
			}
		});
		int[] complexities = candidates.stream().mapToInt(c -> decisions(c.path(), c.code())).toArray();
		int maxCommits = candidates.stream().mapToInt(c -> c.churn().commits()).max().orElse(1);
		int maxComplexity = 1;
		for (int complexity : complexities) {
			maxComplexity = Math.max(maxComplexity, complexity);
		}
		List<Hotspot> hotspots = new ArrayList<>();
		for (int i = 0; i < candidates.size(); i++) {
			Candidate c = candidates.get(i);
			double score = (double) c.churn().commits() / maxCommits * complexities[i] / maxComplexity;
			hotspots.add(new Hotspot(c.path(), c.language(), c.churn().commits(), c.churn().authors(), c.churn().added(),
					c.churn().removed(), c.churn().lastChange(), codeLines(c.code()), complexities[i],
					Math.round(score * 1000) / 1000.0, worstMethod(c.path(), c.code(), methods.getOrDefault(c.path(),
							List.of())), GraphBuilder.isTestPath(c.path())));
		}
		hotspots.sort(Comparator.comparingDouble(Hotspot::score)
			.reversed()
			.thenComparing(Comparator.comparingInt(Hotspot::commits).reversed())
			.thenComparing(Hotspot::path));
		return hotspots.size() > TOP ? List.copyOf(hotspots.subList(0, TOP)) : hotspots;
	}

	/** The code without comments and strings. */
	static String blank(String path, String content) {
		return Code.blankNoise(content, isPythonLike(path) ? Code.Style.PYTHON : Code.Style.C_LIKE);
	}

	/** Decision points in already blanked code. */
	static int decisions(String path, CharSequence code) {
		Matcher matcher = (isPythonLike(path) ? PYTHON_DECISIONS : C_DECISIONS).matcher(code);
		int count = 0;
		while (matcher.find()) {
			count++;
		}
		return count;
	}

	/** Cyclomatic complexity of a piece of source code, comments and strings left out: 1 + its decision points. */
	public static int complexity(String path, String content) {
		return 1 + decisions(path, blank(path, content));
	}

	static int codeLines(String code) {
		int lines = 0;
		for (String line : code.split("\n", -1)) {
			if (!line.isBlank() && !line.strip().matches("[{}()\\[\\];,]+")) {
				lines++;
			}
		}
		return lines;
	}

	private static MethodComplexity worstMethod(String path, String code, List<Method> methods) {
		if (methods.isEmpty()) {
			return null;
		}
		int[] lineStarts = Code.lineStarts(code);
		MethodComplexity worst = null;
		for (Method method : methods) {
			if (!method.declared() || method.startLine() < 1 || method.startLine() > lineStarts.length) {
				continue;
			}
			int from = lineStarts[method.startLine() - 1];
			int to = method.endLine() >= lineStarts.length ? code.length() : lineStarts[method.endLine()];
			int complexity = 1 + decisions(path, code.subSequence(from, Math.max(from, to)));
			if (worst == null || complexity > worst.complexity()) {
				String type = method.typeFqn().substring(method.typeFqn().lastIndexOf('.') + 1);
				String name = method.name().equals(JavaCallExtractor.CONSTRUCTOR)
						? method.signature().replace(JavaCallExtractor.CONSTRUCTOR, "new " + type)
						: type + "." + method.signature();
				worst = new MethodComplexity(name, method.startLine(), complexity);
			}
		}
		return worst;
	}

	private static boolean isPythonLike(String path) {
		String lower = path.toLowerCase(Locale.ROOT);
		return lower.endsWith(".py") || lower.endsWith(".rb");
	}

}
