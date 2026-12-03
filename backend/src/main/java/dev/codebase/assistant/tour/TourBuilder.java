package dev.codebase.assistant.tour;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import dev.codebase.assistant.calls.CallTrees;
import dev.codebase.assistant.calls.CallTrees.Step;
import dev.codebase.assistant.graph.GraphRepository.EdgeRow;
import dev.codebase.assistant.graph.GraphRepository.NodeRow;
import dev.codebase.assistant.history.Hotspots;
import dev.codebase.assistant.overview.ArchitectureMetrics.Metrics;
import dev.codebase.assistant.overview.ArchitectureMetrics.TypeMetrics;
import dev.codebase.assistant.overview.Overview;
import dev.codebase.assistant.overview.Overview.Endpoint;
import dev.codebase.assistant.overview.Overview.Entity;
import dev.codebase.assistant.overview.Overview.EntryPoint;
import dev.codebase.assistant.summary.PackageDigest;

/**
 * A guided tour for a newcomer: the steps someone who knows a repository would walk a new colleague through, in that
 * order. What it is, where it starts, how the code is laid out, the types everything depends on, one request followed
 * through the code, the data model, the tests and the code that changes most. Every step is built from facts the
 * other views read (overview, code graph, call graph, hotspots); the package summaries, when they were written, add
 * a sentence about each package. A step without facts is left out.
 */
public final class TourBuilder {

	static final int STOPS = 5;

	/** A place in the code a step points at. */
	public record Stop(String label, String detail, String path, int line) {
	}

	/**
	 * @param kind "about", "entry", "layout", "core", "request", "data", "tests" or "hotspots"
	 * @param question a question to ask the chat about the step
	 */
	public record TourStep(String kind, String title, String text, List<Stop> stops, String question) {
	}

	/**
	 * @param summary the model's summary of the repository; null when it was not written
	 */
	public record Tour(String repository, String summary, List<TourStep> steps) {
	}

	/** What a tour is built from; everything but the name may be empty. */
	public record Facts(String repository, Overview overview, List<NodeRow> nodes, List<EdgeRow> edges,
			List<NodeRow> testNodes, List<EdgeRow> allEdges, Metrics metrics, CallTrees calls,
			Map<String, String> summaries, Hotspots.Report hotspots) {
	}

	private TourBuilder() {
	}

	public static Tour build(Facts facts) {
		List<TourStep> steps = new ArrayList<>();
		add(steps, about(facts));
		add(steps, entry(facts));
		add(steps, layout(facts));
		add(steps, core(facts));
		add(steps, request(facts));
		add(steps, data(facts));
		add(steps, tests(facts));
		add(steps, hotspots(facts));
		return new Tour(facts.repository(), facts.summaries().get(PackageDigest.REPOSITORY), steps);
	}

	private static void add(List<TourStep> steps, TourStep step) {
		if (step != null) {
			steps.add(step);
		}
	}

	private static TourStep about(Facts facts) {
		Overview overview = facts.overview();
		if (overview == null) {
			return null;
		}
		StringBuilder text = new StringBuilder();
		String summary = facts.summaries().get(PackageDigest.REPOSITORY);
		if (summary != null) {
			text.append(summary);
		}
		else {
			String languages = overview.languages()
				.stream()
				.filter(l -> !NOT_PROGRAMMING.contains(l.name()))
				.limit(2)
				.map(Overview.Language::name)
				.collect(Collectors.joining(" and "));
			if (!languages.isEmpty()) {
				text.append(facts.repository()).append(" is written in ").append(languages);
				if (!overview.frameworks().isEmpty()) {
					text.append(" with ").append(join(overview.frameworks().stream().limit(4).toList()));
				}
				text.append('.');
			}
			String intro = readmeIntro(overview.readme());
			if (intro != null) {
				text.append(text.isEmpty() ? "" : " ").append("Its README says: “").append(intro).append("”");
			}
		}
		List<Stop> stops = overview.buildFiles()
			.stream()
			.limit(3)
			.map(b -> new Stop(b.path().substring(b.path().lastIndexOf('/') + 1), "Build file (" + b.ecosystem() + ")",
					b.path(), 1))
			.toList();
		if (text.isEmpty() && stops.isEmpty()) {
			return null;
		}
		if (!overview.infrastructure().isEmpty()) {
			text.append(" It runs next to ").append(join(overview.infrastructure())).append('.');
		}
		return new TourStep("about", "What this repository is", text.toString().strip(), stops,
				"What does this project do, and who would use it?");
	}

	/** Languages a repository is not "written in", even when they have the most lines (a large stylesheet). */
	private static final Set<String> NOT_PROGRAMMING = Set.of("Markdown", "CSS", "HTML", "SQL", "Shell");

	/** The first paragraph of a README that is prose: not a heading, a badge or a list, and made of sentences. */
	static String readmeIntro(String readme) {
		if (readme == null) {
			return null;
		}
		for (String paragraph : readme.split("\\n\\s*\\n")) {
			String text = paragraph.strip();
			if (text.isEmpty() || text.startsWith("#") || text.startsWith("[!") || text.startsWith("![")
					|| text.startsWith("<") || text.startsWith("-") || text.startsWith("*") || text.startsWith("```")
					|| text.startsWith("|") || text.startsWith("=")) {
				continue;
			}
			text = text.replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1").replaceAll("[*_`]", "").replaceAll("\\s+", " ");
			if (text.length() < 30 || !(text.endsWith(".") || text.contains(". "))) {
				continue;
			}
			return text.length() > 300 ? text.substring(0, text.lastIndexOf(' ', 300)) + " …" : text;
		}
		return null;
	}

	private static TourStep entry(Facts facts) {
		if (facts.overview() == null || facts.overview().entryPoints().isEmpty()) {
			return null;
		}
		List<EntryPoint> entries = facts.overview()
			.entryPoints()
			.stream()
			.sorted(Comparator.comparingInt(e -> ENTRY_ORDER.indexOf(e.kind()) < 0 ? 9 : ENTRY_ORDER.indexOf(e.kind())))
			.limit(STOPS)
			.toList();
		EntryPoint first = entries.get(0);
		String text = switch (first.kind()) {
			case "spring-boot" -> first.name() + " starts the Spring Boot application: it is where the configuration "
					+ "is read and the components are wired together.";
			case "server" -> "The server is created in " + first.path() + "; from there the routes are registered.";
			case "script" -> "The project is started through its package scripts: " + first.name() + ".";
			case "container" -> "The container starts it with " + first.name() + ".";
			default -> "The program starts in " + first.name() + " (" + first.path() + ").";
		};
		if (entries.size() > 1) {
			text += " There " + (entries.size() == 2 ? "is one more way" : "are " + (entries.size() - 1) + " more ways")
					+ " to start it.";
		}
		return new TourStep("entry", "Where it starts", text,
				entries.stream().map(e -> new Stop(e.name(), ENTRY_LABELS.getOrDefault(e.kind(), e.kind()), e.path(),
						e.line())).toList(),
				"How does the application start, and what happens at startup?");
	}

	private static final List<String> ENTRY_ORDER = List.of("spring-boot", "main", "server", "script", "container");

	private static final Map<String, String> ENTRY_LABELS = Map.of("spring-boot", "Spring Boot application", "main",
			"Main method", "server", "Server", "script", "Package script", "container", "Container");

	private static TourStep layout(Facts facts) {
		if (facts.nodes().isEmpty()) {
			return null;
		}
		Map<String, List<NodeRow>> byPackage = new HashMap<>();
		facts.nodes().forEach(node -> byPackage.computeIfAbsent(node.packageName(), key -> new ArrayList<>()).add(node));
		if (byPackage.size() < 2) {
			return null;
		}
		String common = commonPrefix(byPackage.keySet());
		List<Map.Entry<String, List<NodeRow>>> largest = byPackage.entrySet()
			.stream()
			.sorted(Comparator.<Map.Entry<String, List<NodeRow>>>comparingInt(e -> e.getValue().size())
				.reversed()
				.thenComparing(Map.Entry::getKey))
			.limit(STOPS + 1)
			.toList();
		List<Stop> stops = new ArrayList<>();
		for (Map.Entry<String, List<NodeRow>> entry : largest.subList(0, Math.min(STOPS, largest.size()))) {
			NodeRow main = entry.getValue()
				.stream()
				.max(Comparator.comparingInt(NodeRow::methodCount).thenComparing(NodeRow::name, Comparator.reverseOrder()))
				.orElseThrow();
			String summary = facts.summaries().get(entry.getKey());
			String detail = summary != null ? summary
					: entry.getValue().size() + " types, among them " + join(entry.getValue()
						.stream()
						.sorted(Comparator.comparingInt(NodeRow::methodCount).reversed().thenComparing(NodeRow::name))
						.limit(3)
						.map(NodeRow::name)
						.toList());
			stops.add(new Stop(shortName(entry.getKey(), common), detail, main.path(), main.startLine()));
		}
		String text = "The code has " + facts.nodes().size() + " types in " + byPackage.size() + " packages"
				+ (common.isEmpty() ? "" : " under " + common) + ". The largest packages are a good map of what the "
				+ "application is about"
				+ (facts.summaries().isEmpty() ? "." : "; each one is summarized below.");
		return new TourStep("layout", "How the code is laid out", text, stops,
				"How is the code organized into packages, and what is each one responsible for?");
	}

	private static TourStep core(Facts facts) {
		if (facts.metrics() == null || facts.metrics().mostUsed().isEmpty()) {
			return null;
		}
		List<TypeMetrics> core = facts.metrics().mostUsed().stream().limit(STOPS).toList();
		String text = "These types are used by the most other types. Knowing them makes the rest easier to read, and a "
				+ "change to one of them reaches far.";
		return new TourStep("core", "The types everything depends on", text,
				core.stream()
					.map(t -> new Stop(label(t.name(), t.path(), core.stream().map(TypeMetrics::name).toList()),
							"Used by " + t.fanIn() + " type" + (t.fanIn() == 1 ? "" : "s")
							+ (t.methods() > 0 ? " · " + t.methods() + " methods" : ""), t.path(), t.line()))
					.toList(),
				"What are " + join(core.stream().map(TypeMetrics::name).limit(3).toList())
						+ " for, and why do so many types depend on them?");
	}

	private static TourStep request(Facts facts) {
		if (facts.overview() == null || facts.overview().endpoints().isEmpty() || facts.calls() == null) {
			return null;
		}
		List<Endpoint> endpoints = facts.overview().endpoints();
		List<Step> routes = facts.calls().routes(endpoints);
		int best = -1;
		int bestSize = 0;
		for (int i = 0; i < endpoints.size(); i++) {
			int size = routes.get(i) == null ? 0 : distinct(routes.get(i));
			// The richest route; a request that changes data shows more than one that reads it
			int bonus = endpoints.get(i).method().equals("GET") ? 0 : 1;
			if (size > 1 && size * 2 + bonus > bestSize) {
				best = i;
				bestSize = size * 2 + bonus;
			}
		}
		if (best < 0) {
			return null;
		}
		Endpoint endpoint = endpoints.get(best);
		List<Stop> stops = new ArrayList<>();
		flatten(routes.get(best), stops, new HashSet<>());
		String request = endpoint.method() + " " + endpoint.path();
		String text = "A request to " + request + " shows how the layers work together: it is handled by "
				+ stops.get(0).label() + (stops.size() > 1 ? ", which calls " + join(stops.subList(1, Math.min(4,
						stops.size())).stream().map(Stop::label).toList()) : "")
				+ ". The overview shows the route of each of the " + endpoints.size() + " endpoints.";
		return new TourStep("request", "Follow one request: " + request, text, stops,
				"What happens, step by step, when a client calls " + request + "?");
	}

	/** Methods of a route, the handler first, depth first, each once, at most {@link #STOPS} + 1. */
	private static void flatten(Step step, List<Stop> stops, Set<String> seen) {
		if (stops.size() > STOPS || !seen.add(step.method().id())) {
			return;
		}
		CallTrees.MethodRef method = step.method();
		String label = method.name().startsWith("new ") ? method.signature() : method.type() + "." + method.name();
		stops.add(new Stop(label, stops.isEmpty() ? "Handler" : "Called at line " + step.callLine(), method.path(),
				method.line()));
		step.children().forEach(child -> flatten(child, stops, seen));
	}

	private static int distinct(Step step) {
		Set<String> ids = new HashSet<>();
		collect(step, ids);
		return ids.size();
	}

	private static void collect(Step step, Set<String> ids) {
		ids.add(step.method().id());
		step.children().forEach(child -> collect(child, ids));
	}

	private static TourStep data(Facts facts) {
		if (facts.overview() == null || facts.overview().entities().isEmpty()) {
			return null;
		}
		// A table that a class maps is shown as the class: SQL tables only when there are no mapped classes
		boolean mapped = facts.overview().entities().stream().anyMatch(e -> !e.kind().equals("sql"));
		List<Entity> entities = facts.overview()
			.entities()
			.stream()
			.filter(e -> !mapped || !e.kind().equals("sql"))
			.sorted(Comparator.comparingInt((Entity e) -> e.relations().size() * 3 + e.fields().size())
				.reversed()
				.thenComparing(Entity::name))
			.limit(STOPS)
			.toList();
		String text = "The data model has " + facts.overview().entities().size() + " entit"
				+ (facts.overview().entities().size() == 1 ? "y" : "ies")
				+ ". These are the most connected ones; the overview draws all of them as a diagram.";
		return new TourStep("data", "The data model", text,
				entities.stream().map(e -> new Stop(e.name(), entityDetail(e), e.path(), e.line())).toList(),
				"What is the data model, and how do " + join(entities.stream().map(Entity::name).limit(3).toList())
						+ " relate to each other?");
	}

	private static String entityDetail(Entity entity) {
		String detail = entity.fields().size() + " field" + (entity.fields().size() == 1 ? "" : "s");
		Set<String> targets = new java.util.LinkedHashSet<>();
		entity.relations().forEach(r -> targets.add(r.target()));
		return targets.isEmpty() ? detail : detail + " · linked to " + join(List.copyOf(targets).subList(0,
				Math.min(3, targets.size())));
	}

	private static TourStep tests(Facts facts) {
		if (facts.testNodes().isEmpty()) {
			return null;
		}
		Map<String, Integer> reach = new HashMap<>();
		Set<String> tests = facts.testNodes().stream().map(NodeRow::fqn).collect(Collectors.toSet());
		for (EdgeRow edge : facts.allEdges()) {
			if (tests.contains(edge.fromFqn()) && !tests.contains(edge.toFqn())) {
				reach.merge(edge.fromFqn(), 1, Integer::sum);
			}
		}
		List<NodeRow> widest = facts.testNodes()
			.stream()
			.sorted(Comparator.comparingInt((NodeRow n) -> reach.getOrDefault(n.fqn(), 0))
				.reversed()
				.thenComparing(NodeRow::name))
			.limit(3)
			.toList();
		String text = "There are " + facts.testNodes().size() + " test type" + (facts.testNodes().size() == 1 ? "" : "s")
				+ ". Tests show how the code is meant to be used; these touch the most of it.";
		return new TourStep("tests", "Where the tests are", text,
				widest.stream()
					.map(n -> new Stop(label(n.name(), n.path(), widest.stream().map(NodeRow::name).toList()), "Uses " + reach.getOrDefault(n.fqn(), 0) + " types of the code",
							n.path(), n.startLine()))
					.toList(),
				"How is this project tested, and how do I run the tests?");
	}

	private static TourStep hotspots(Facts facts) {
		if (facts.hotspots() == null || facts.hotspots().hotspots().isEmpty()) {
			return null;
		}
		List<Hotspots.Hotspot> top = facts.hotspots().hotspots().stream().filter(h -> !h.test()).limit(3).toList();
		if (top.isEmpty()) {
			return null;
		}
		String text = "These files change often and are complex. Read them with care: most of the changes you will "
				+ "make or review will touch them.";
		return new TourStep("hotspots", "Where the code changes most", text,
				top.stream()
					.map(h -> new Stop(h.path().substring(h.path().lastIndexOf('/') + 1),
							h.commits() + " commits · complexity " + h.complexity(), h.path(),
							h.worstMethod() == null ? 1 : h.worstMethod().line()))
					.toList(),
				"Why do " + join(top.stream().map(h -> h.path().substring(h.path().lastIndexOf('/') + 1)).toList())
						+ " change so often, and how could they be simplified?");
	}

	/** Module names that say nothing on their own: such a file is named with its folder. */
	private static final Set<String> GENERIC = Set.of("index", "types", "main", "mod", "__init__", "utils", "test",
			"tests", "spec", "app", "config", "constants");

	/** A type's name, or "folder/file" when the name is generic or shared by another stop of the same step. */
	static String label(String name, String path, List<String> names) {
		boolean shared = names.stream().filter(name::equals).count() > 1;
		if (!shared && !GENERIC.contains(name.toLowerCase(java.util.Locale.ROOT))) {
			return name;
		}
		String[] parts = path.split("/");
		return parts.length < 2 ? path : parts[parts.length - 2] + "/" + parts[parts.length - 1];
	}

	/** The dotted prefix all packages share ("org.springframework.samples.petclinic"), or "". */
	static String commonPrefix(Set<String> packages) {
		String prefix = null;
		for (String name : packages) {
			if (name.isEmpty()) {
				return "";
			}
			prefix = prefix == null ? name : common(prefix, name);
		}
		return prefix == null ? "" : prefix;
	}

	private static String common(String a, String b) {
		String[] x = a.split("\\.");
		String[] y = b.split("\\.");
		StringBuilder out = new StringBuilder();
		for (int i = 0; i < Math.min(x.length, y.length) && x[i].equals(y[i]); i++) {
			out.append(i == 0 ? "" : ".").append(x[i]);
		}
		return out.toString();
	}

	private static String shortName(String pkg, String common) {
		if (pkg.equals(common)) {
			return pkg.substring(pkg.lastIndexOf('.') + 1);
		}
		return common.isEmpty() ? pkg : pkg.substring(common.length() + 1);
	}

	private static String join(List<String> names) {
		if (names.size() <= 1) {
			return names.isEmpty() ? "" : names.get(0);
		}
		return String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.get(names.size() - 1);
	}

	private static final Pattern HOSTED = Pattern.compile("^https?://(github\\.com|gitlab\\.com)/(.+?)(?:\\.git)?/?$");

	/** The tour as a Markdown document, with links to the files when the repository is on GitHub or GitLab. */
	public static String markdown(Tour tour, String location, String commitSha) {
		StringBuilder md = new StringBuilder("# Onboarding guide: ").append(tour.repository()).append("\n\n");
		if (tour.summary() != null) {
			md.append(tour.summary()).append("\n\n");
		}
		md.append("_Generated by Codebase Assistant from the code")
			.append(commitSha == null ? "" : " at commit `" + commitSha.substring(0, Math.min(12, commitSha.length())) + "`")
			.append("._\n\n");
		Map<String, Integer> numbers = new LinkedHashMap<>();
		for (TourStep step : tour.steps()) {
			numbers.put(step.kind(), numbers.size() + 1);
			md.append("## ").append(numbers.size()).append(". ").append(step.title()).append("\n\n");
			md.append(step.text()).append("\n\n");
			for (Stop stop : step.stops()) {
				String place = stop.path() + (stop.line() > 1 ? ":" + stop.line() : "");
				String url = link(location, commitSha, stop.path(), stop.line());
				md.append("- **").append(stop.label()).append("** — ")
					.append(url == null ? "`" + place + "`" : "[`" + place + "`](" + url + ")");
				if (stop.detail() != null && !stop.detail().isBlank()) {
					md.append(": ").append(stop.detail());
				}
				md.append('\n');
			}
			md.append("\n**Ask:** ").append(step.question()).append("\n\n");
		}
		return md.toString().strip() + "\n";
	}

	static String link(String location, String commitSha, String path, int line) {
		Matcher match = HOSTED.matcher(location);
		if (!match.matches()) {
			return null;
		}
		String ref = commitSha == null ? "HEAD" : commitSha;
		String lines = line > 1 ? "#L" + line : "";
		return match.group(1).equals("github.com")
				? "https://github.com/" + match.group(2) + "/blob/" + ref + "/" + path + lines
				: "https://gitlab.com/" + match.group(2) + "/-/blob/" + ref + "/" + path + lines;
	}

}
