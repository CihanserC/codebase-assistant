package dev.codebase.assistant.overview;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import dev.codebase.assistant.graph.Code;
import dev.codebase.assistant.overview.Overview.Endpoint;
import dev.codebase.assistant.overview.Overview.Entity;
import dev.codebase.assistant.overview.Overview.EntryPoint;
import dev.codebase.assistant.overview.Overview.Language;
import dev.codebase.assistant.overview.Overview.Relation;

/**
 * Builds the {@link Overview} of a repository from its files: feed every file with {@link #add}, then call
 * {@link #build}. Cheap enough to run on every indexing and graph rebuild.
 */
public class OverviewAnalyzer {

	/** Extension -> language name, for the language breakdown. */
	private static final Map<String, String> LANGUAGES = Map.ofEntries(Map.entry("java", "Java"),
			Map.entry("kt", "Kotlin"), Map.entry("kts", "Kotlin"), Map.entry("scala", "Scala"),
			Map.entry("groovy", "Groovy"), Map.entry("ts", "TypeScript"), Map.entry("tsx", "TypeScript"),
			Map.entry("mts", "TypeScript"), Map.entry("cts", "TypeScript"), Map.entry("js", "JavaScript"),
			Map.entry("jsx", "JavaScript"), Map.entry("mjs", "JavaScript"), Map.entry("cjs", "JavaScript"),
			Map.entry("vue", "Vue"), Map.entry("svelte", "Svelte"), Map.entry("py", "Python"), Map.entry("go", "Go"),
			Map.entry("rs", "Rust"), Map.entry("php", "PHP"), Map.entry("rb", "Ruby"), Map.entry("swift", "Swift"),
			Map.entry("cs", "C#"), Map.entry("c", "C"), Map.entry("h", "C"), Map.entry("cpp", "C++"),
			Map.entry("cc", "C++"), Map.entry("hpp", "C++"), Map.entry("sql", "SQL"), Map.entry("html", "HTML"),
			Map.entry("css", "CSS"), Map.entry("scss", "CSS"), Map.entry("sh", "Shell"), Map.entry("md", "Markdown"),
			Map.entry("prisma", "Prisma"));

	private static final Pattern JAVA_MAIN = Pattern.compile("public\\s+static\\s+void\\s+main\\s*\\(");

	private static final Pattern SPRING_BOOT_APP = Pattern.compile("@SpringBootApplication[\\s\\S]{0,300}?class\\s+(\\w+)");

	private static final Pattern KOTLIN_MAIN = Pattern.compile("(?m)^fun\\s+main\\s*\\(");

	private static final Pattern PY_MAIN = Pattern.compile("(?m)^if\\s+__name__\\s*==\\s*['\"]__main__['\"]");

	private static final Pattern PY_APP = Pattern.compile("(?m)^(\\w+)\\s*=\\s*(FastAPI|Flask)\\s*\\(");

	private static final Pattern CS_MAIN = Pattern.compile("static\\s+(?:async\\s+)?(?:void|int|Task(?:<int>)?)\\s+Main\\s*\\(|"
			+ "WebApplication\\.CreateBuilder\\(");

	private static final Pattern GO_MAIN = Pattern.compile("(?m)^func\\s+main\\s*\\(\\s*\\)");

	private static final Pattern NODE_LISTEN = Pattern.compile("\\b(\\w+)\\.listen\\s*\\(");

	private static final Pattern DOCKER_CMD = Pattern.compile("(?m)^\\s*(CMD|ENTRYPOINT)\\s+(.+)$");

	/** Files of these kinds are the program's start, so their entry points count even outside the main tree. */
	private static final Set<String> SCRIPT_NAMES = Set.of("start", "dev", "serve", "build");

	private final Map<String, int[]> languageCounts = new LinkedHashMap<>();

	private final StackDetector stack = new StackDetector();

	private final EndpointExtractor endpointExtractor = new EndpointExtractor();

	private final EntityExtractor entityExtractor = new EntityExtractor();

	private final List<EntryPoint> entryPoints = new ArrayList<>();

	private final List<Endpoint> endpoints = new ArrayList<>();

	private final List<Entity> entities = new ArrayList<>();

	private String readme;

	public void add(String path, String content) {
		String lower = path.toLowerCase(Locale.ROOT);
		String name = lower.substring(lower.lastIndexOf('/') + 1);
		String extension = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1) : "";
		String language = LANGUAGES.get(extension);
		if (language != null) {
			int[] counts = languageCounts.computeIfAbsent(language, key -> new int[2]);
			counts[0]++;
			counts[1] += content.isEmpty() ? 0 : (int) content.chars().filter(c -> c == '\n').count() + 1;
		}
		if (StackDetector.reads(path)) {
			stack.add(path, content);
		}
		if (name.startsWith("readme") && (readme == null || path.indexOf('/') < 0)) {
			readme = content.length() > 4000 ? content.substring(0, 4000) : content;
		}
		try {
			for (Endpoint endpoint : endpointExtractor.extract(path, content)) {
				endpoints.add(endpoint.withUses(HandlerUses.of(path, content, endpoint)));
			}
			entities.addAll(entityExtractor.extract(path, content));
			entryPoints(path, name, content);
		}
		catch (RuntimeException ex) {
			// One odd file must not take the overview down
		}
	}

	public Overview build() {
		List<Language> languages = languageCounts.entrySet()
			.stream()
			.map(entry -> new Language(entry.getKey(), entry.getValue()[0], entry.getValue()[1]))
			.sorted(Comparator.comparingInt(Language::lines).reversed())
			.toList();
		// The same table is often defined once per database (schema.sql for H2, MySQL, PostgreSQL): keep the
		// most detailed definition of each name and kind
		Map<String, Entity> distinct = new LinkedHashMap<>();
		for (Entity entity : entities) {
			distinct.merge(entity.kind() + ":" + entity.name().toLowerCase(Locale.ROOT), entity,
					(a, b) -> b.fields().size() + b.relations().size() > a.fields().size() + a.relations().size() ? b : a);
		}
		List<Entity> unique = List.copyOf(distinct.values());
		Set<String> entityNames = unique.stream().map(Entity::name).collect(Collectors.toSet());
		// Prisma marks enums like models; a relation only counts when its target is a model
		List<Entity> model = unique.stream()
			.map(entity -> entity.kind().equals("prisma") ? new Entity(entity.name(), entity.table(), entity.kind(),
					entity.path(), entity.line(), entity.fields(),
					entity.relations().stream().filter(r -> entityNames.contains(r.target())).toList()) : entity)
			.sorted(Comparator.comparing(Entity::name))
			.toList();
		List<Endpoint> sortedEndpoints = endpoints.stream()
			.sorted(Comparator.comparing(Endpoint::path).thenComparing(Endpoint::method))
			.toList();
		return new Overview(languages, stack.buildFiles(), stack.frameworks(), stack.infrastructure(),
				List.copyOf(entryPoints), sortedEndpoints, model, readme);
	}

	private void entryPoints(String path, String name, String content) {
		String lower = path.toLowerCase(Locale.ROOT);
		if (lower.contains("/test/") || lower.contains("/tests/")) {
			return;
		}
		int[] lines = Code.lineStarts(content);
		if (lower.endsWith(".java")) {
			Matcher boot = SPRING_BOOT_APP.matcher(content);
			if (boot.find()) {
				entryPoints.add(new EntryPoint("spring-boot", boot.group(1), path, Code.lineOf(lines, boot.start())));
			}
			else {
				addMatch(JAVA_MAIN, content, lines, "main", baseName(path), path);
			}
		}
		else if (lower.endsWith(".kt")) {
			addMatch(SPRING_BOOT_APP, content, lines, "spring-boot", baseName(path), path);
			addMatch(KOTLIN_MAIN, content, lines, "main", baseName(path), path);
		}
		else if (lower.endsWith(".py")) {
			Matcher app = PY_APP.matcher(content);
			if (app.find()) {
				entryPoints.add(new EntryPoint("server", app.group(2) + " app in " + name, path,
						Code.lineOf(lines, app.start())));
			}
			if (name.equals("manage.py")) {
				entryPoints.add(new EntryPoint("main", "Django manage.py", path, 1));
			}
			else {
				addMatch(PY_MAIN, content, lines, "main", baseName(path), path);
			}
		}
		else if (lower.endsWith(".cs")) {
			addMatch(CS_MAIN, content, lines, "main", baseName(path), path);
		}
		else if (lower.endsWith(".go") && content.contains("package main")) {
			addMatch(GO_MAIN, content, lines, "main", baseName(path), path);
		}
		else if (lower.matches(".*\\.(ts|js|mjs|cjs)$") && !lower.contains("/public/") && !lower.contains(".min.")) {
			Matcher listen = NODE_LISTEN.matcher(content);
			if (listen.find() && (content.contains("express") || content.contains("http.createServer")
					|| content.contains("fastify") || content.contains("NestFactory"))) {
				entryPoints.add(new EntryPoint("server", baseName(path), path, Code.lineOf(lines, listen.start())));
			}
		}
		else if (name.equals("package.json") && !lower.contains("node_modules/")) {
			Matcher scripts = Pattern.compile("\"(start|dev|serve|build)\"\\s*:\\s*\"([^\"]*)\"").matcher(content);
			while (scripts.find()) {
				if (SCRIPT_NAMES.contains(scripts.group(1))) {
					entryPoints.add(new EntryPoint("script", "npm run " + scripts.group(1) + " → " + scripts.group(2),
							path, Code.lineOf(lines, scripts.start())));
				}
			}
		}
		else if (name.equals("dockerfile") || name.startsWith("dockerfile.")) {
			Matcher cmd = DOCKER_CMD.matcher(content);
			while (cmd.find()) {
				entryPoints.add(new EntryPoint("container", cmd.group(1) + " " + cmd.group(2).strip(), path,
						Code.lineOf(lines, cmd.start())));
			}
		}
	}

	private void addMatch(Pattern pattern, String content, int[] lines, String kind, String name, String path) {
		Matcher matcher = pattern.matcher(content);
		if (matcher.find()) {
			String label = matcher.groupCount() >= 1 && matcher.group(1) != null ? matcher.group(1) : name;
			entryPoints.add(new EntryPoint(kind, label, path, Code.lineOf(lines, matcher.start())));
		}
	}

	private static String baseName(String path) {
		String name = path.substring(path.lastIndexOf('/') + 1);
		int dot = name.lastIndexOf('.');
		return dot > 0 ? name.substring(0, dot) : name;
	}

	/**
	 * The overview as text, embedded as one more chunk: "what does this project do?", "which endpoints are there?"
	 * and "what is the data model?" then find one place that answers them.
	 */
	public static String describe(String repositoryName, Overview overview) {
		return describe(repositoryName, overview, null);
	}

	/**
	 * @param routes for each endpoint, in the order of the endpoints, the lines that describe its way through the code
	 * ("POST /owners/new -> OwnerController.processCreationForm -> OwnerRepository.save"); null, or a null element,
	 * to list an endpoint with its handler only
	 */
	public static String describe(String repositoryName, Overview overview, List<List<String>> routes) {
		StringBuilder text = new StringBuilder("Repository overview of ").append(repositoryName).append("\n\n");
		if (!overview.languages().isEmpty()) {
			text.append("Languages: ")
				.append(overview.languages()
					.stream()
					.limit(8)
					.map(l -> l.name() + " (" + l.files() + " files)")
					.collect(Collectors.joining(", ")))
				.append('\n');
		}
		if (!overview.frameworks().isEmpty()) {
			text.append("Frameworks and libraries: ").append(String.join(", ", overview.frameworks())).append('\n');
		}
		if (!overview.infrastructure().isEmpty()) {
			text.append("Infrastructure (containers): ").append(String.join(", ", overview.infrastructure())).append('\n');
		}
		if (!overview.entryPoints().isEmpty()) {
			text.append("Entry points: ")
				.append(overview.entryPoints()
					.stream()
					.limit(10)
					.map(e -> e.name() + " (" + e.path() + ")")
					.collect(Collectors.joining("; ")))
				.append('\n');
		}
		if (!overview.endpoints().isEmpty()) {
			text.append("\nHTTP endpoints (").append(overview.endpoints().size())
				.append(routes == null ? "" : ", with what each one goes through").append("):\n");
			for (int i = 0; i < Math.min(60, overview.endpoints().size()); i++) {
				Endpoint e = overview.endpoints().get(i);
				List<String> route = routes == null || i >= routes.size() ? null : routes.get(i);
				List<String> lines = route == null || route.isEmpty()
						? List.of(e.method() + " " + e.path() + " -> " + e.handler()) : route;
				lines.forEach(line -> text.append(line).append('\n'));
			}
		}
		if (!overview.entities().isEmpty()) {
			text.append("\nData model (").append(overview.entities().size()).append(" entities):\n");
			for (Entity entity : overview.entities().stream().limit(40).toList()) {
				text.append(entity.name());
				if (entity.table() != null) {
					text.append(" [table ").append(entity.table()).append(']');
				}
				text.append(": ")
					.append(entity.fields().stream().limit(15).map(f -> f.name()).collect(Collectors.joining(", ")));
				List<Relation> relations = entity.relations();
				if (!relations.isEmpty()) {
					text.append("; ")
						.append(relations.stream()
							.map(r -> r.kind() + " " + r.target())
							.collect(Collectors.joining(", ")));
				}
				text.append('\n');
			}
		}
		if (overview.readme() != null && !overview.readme().isBlank()) {
			String readme = overview.readme().strip();
			text.append("\nREADME (start):\n").append(readme, 0, Math.min(readme.length(), 1500)).append('\n');
		}
		return text.toString().strip();
	}

}
