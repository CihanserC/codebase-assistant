package dev.codebase.assistant.overview;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.codebase.assistant.graph.Code;
import dev.codebase.assistant.overview.Overview.Endpoint;

/**
 * Finds HTTP endpoints by their framework's conventions: Spring and JAX-RS annotations (Java, Kotlin), Express-style
 * routers and NestJS decorators (TypeScript, JavaScript), FastAPI, Flask and Django routes (Python), ASP.NET
 * attributes and minimal APIs (C#), and Gin/Echo-style routes (Go). Patterns, not a compiler: paths built at run time
 * are not found.
 */
public class EndpointExtractor {

	private static final Pattern SPRING_MAPPING = Pattern.compile(
			"@(Get|Post|Put|Delete|Patch|Request)Mapping\\b\\s*(\\((?:[^()]|\\([^()]*\\))*\\))?");

	private static final Pattern JAXRS_PATH = Pattern.compile("@Path\\s*\\(\\s*\"([^\"]*)\"\\s*\\)");

	private static final Pattern JAXRS_METHOD = Pattern.compile("@(GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS)\\b");

	/** A class with its own @Path: the prefix of its methods' paths. */
	private static final Pattern JAXRS_CLASS = Pattern.compile("@Path\\s*\\(\\s*\"([^\"]*)\"\\s*\\)\\s*"
			+ "(?:@\\w+(?:\\([^)]*\\))?\\s*)*(?:public\\s+)?class\\s+(\\w+)");

	private static final Pattern ANNOTATION = Pattern.compile("@\\w+(\\([^)]*\\))?");

	private static final Pattern CALL_NAME = Pattern.compile("\\b(\\w+)\\s*\\(");

	/** "class Name" or "fun name(" / "public X name(" after an annotation: what the annotation is on. */
	private static final Pattern NEXT_DECLARATION = Pattern.compile(
			"\\b(?:class|interface|object)\\s+(\\w+)|\\bfun\\s+(\\w+)\\s*\\(|\\b(\\w+)\\s*\\(");

	private static final Pattern STRING = Pattern.compile("\"([^\"]*)\"");

	private static final Pattern REQUEST_METHOD = Pattern.compile("RequestMethod\\.(\\w+)");

	private static final Pattern EXPRESS = Pattern.compile("\\b(\\w+)\\s*\\.\\s*(get|post|put|delete|patch|all)\\s*\\(\\s*"
			+ "['\"`](/[^'\"`]*)['\"`]");

	private static final Pattern NEST_CONTROLLER = Pattern.compile("@Controller\\s*\\(\\s*(?:['\"`]([^'\"`]*)['\"`])?");

	private static final Pattern NEST_ROUTE = Pattern.compile("@(Get|Post|Put|Delete|Patch|All)\\s*\\(\\s*"
			+ "(?:['\"`]([^'\"`]*)['\"`])?\\s*\\)\\s*(?:@\\w+\\([^)]*\\)\\s*)*(?:async\\s+)?(\\w+)\\s*\\(");

	private static final Pattern PY_ROUTE = Pattern.compile("(?m)^\\s*@(\\w+)\\.(get|post|put|delete|patch|route|api_route)"
			+ "\\(\\s*['\"]([^'\"]*)['\"]([^\\n]*)\\n(?:\\s*@[^\\n]*\\n)*\\s*(?:async\\s+)?def\\s+(\\w+)");

	private static final Pattern PY_METHODS = Pattern.compile("methods\\s*=\\s*\\[([^\\]]*)\\]");

	private static final Pattern PY_PREFIX = Pattern.compile("(\\w+)\\s*=\\s*(?:APIRouter|Blueprint)\\s*\\(([^)]*)\\)");

	private static final Pattern PY_PREFIX_VALUE = Pattern.compile("(?:prefix|url_prefix)\\s*=\\s*['\"]([^'\"]*)['\"]");

	private static final Pattern DJANGO = Pattern.compile("\\b(?:re_)?path\\s*\\(\\s*r?['\"]([^'\"]*)['\"]\\s*,\\s*([\\w.]+)");

	private static final Pattern ASPNET_ROUTE = Pattern.compile("\\[Route\\(\\s*\"([^\"]*)\"\\s*\\)\\]");

	private static final Pattern ASPNET_CLASS = Pattern.compile("\\bclass\\s+(\\w+)");

	private static final Pattern ASPNET_METHOD = Pattern.compile("\\[Http(Get|Post|Put|Delete|Patch)(?:\\(\\s*\"([^\"]*)\"[^)]*\\))?\\]"
			+ "(?:\\s*\\[[^\\]]*\\])*\\s*(?:public\\s+)?(?:async\\s+)?(?:[\\w<>\\[\\],.?]+\\s+)?(\\w+)\\s*\\(");

	private static final Pattern MINIMAL_API = Pattern.compile("\\.Map(Get|Post|Put|Delete|Patch)\\s*\\(\\s*\"([^\"]*)\"");

	private static final Pattern GO_ROUTE = Pattern.compile("\\.\\s*(GET|POST|PUT|DELETE|PATCH|Get|Post|Put|Delete|Patch)"
			+ "\\s*\\(\\s*\"(/[^\"]*)\"");

	/** Receivers of .get("/...") that are not routers: maps, caches, HTTP clients. */
	private static final java.util.Set<String> NOT_ROUTERS = java.util.Set.of("axios", "http", "https", "fetch", "map",
			"cache", "params", "searchParams", "headers", "client", "request", "superagent", "localStorage",
			"sessionStorage", "store", "config", "this", "api", "$http", "cy", "page");

	public List<Endpoint> extract(String path, String content) {
		String lower = path.toLowerCase(Locale.ROOT);
		if (isTest(lower)) {
			return List.of();
		}
		List<Endpoint> endpoints = new ArrayList<>();
		int[] lines = Code.lineStarts(content);
		if (lower.endsWith(".java") || lower.endsWith(".kt")) {
			// Annotations and declarations are found in the code without comments and strings (a comment saying
			// "this class always ..." is not a class); the paths are then read from the original text
			spring(path, content, Code.blankNoise(content, Code.Style.C_LIKE), lines, endpoints);
			jaxRs(path, content, lines, endpoints);
		}
		else if (lower.matches(".*\\.(ts|tsx|js|jsx|mjs|cjs|mts|cts)$")) {
			nest(path, content, lines, endpoints);
			if (endpoints.isEmpty()) {
				express(path, content, lines, endpoints);
			}
		}
		else if (lower.endsWith(".py")) {
			python(path, content, lines, endpoints);
			if (lower.endsWith("urls.py")) {
				django(path, content, lines, endpoints);
			}
		}
		else if (lower.endsWith(".cs")) {
			aspNet(path, content, lines, endpoints);
		}
		else if (lower.endsWith(".go")) {
			GO_ROUTE.matcher(content).results().forEach(m -> endpoints.add(new Endpoint(
					m.group(1).toUpperCase(Locale.ROOT), m.group(2), fileName(path), "go", path, line(lines, m.start()))));
		}
		return endpoints;
	}

	/** Class-level @RequestMapping is a prefix for the method-level mappings of that class. */
	private static void spring(String path, String content, String code, int[] lines, List<Endpoint> endpoints) {
		String className = null;
		String prefix = "";
		Matcher matcher = SPRING_MAPPING.matcher(code);
		while (matcher.find()) {
			String args = matcher.group(2) == null ? "" : content.substring(matcher.start(2), matcher.end(2));
			Matcher next = NEXT_DECLARATION.matcher(code);
			next.region(matcher.end(), code.length());
			// Skip other annotations and modifiers between the mapping and what it is on
			String target = null;
			boolean onClass = false;
			while (next.find()) {
				String before = code.substring(next.start() > 0 ? next.start() - 1 : 0, next.start());
				if (before.equals("@")) {
					continue;
				}
				if (next.group(1) != null) {
					target = next.group(1);
					onClass = true;
				}
				else {
					target = next.group(2) != null ? next.group(2) : next.group(3);
				}
				break;
			}
			List<String> paths = paths(args);
			if (onClass) {
				className = target;
				prefix = paths.isEmpty() ? "" : paths.get(0);
				continue;
			}
			String method = matcher.group(1).equals("Request") ? requestMethod(args)
					: matcher.group(1).toUpperCase(Locale.ROOT);
			String handler = (className != null ? className : fileName(path)) + "#" + target;
			for (String route : paths.isEmpty() ? List.of("") : paths) {
				endpoints.add(new Endpoint(method, join(prefix, route), handler, "spring", path,
						line(lines, matcher.start())));
			}
		}
	}

	private static void jaxRs(String path, String content, int[] lines, List<Endpoint> endpoints) {
		if (!content.contains("javax.ws.rs") && !content.contains("jakarta.ws.rs")) {
			return;
		}
		Matcher classPath = JAXRS_CLASS.matcher(content);
		String prefix = "";
		String className = fileName(path);
		if (classPath.find()) {
			prefix = classPath.group(1);
			className = classPath.group(2);
		}
		Matcher method = JAXRS_METHOD.matcher(content);
		while (method.find()) {
			// The method's own @Path and its name follow the HTTP method annotation
			String window = content.substring(method.end(), Math.min(content.length(), method.end() + 300));
			Matcher sub = JAXRS_PATH.matcher(window);
			Matcher name = CALL_NAME.matcher(ANNOTATION.matcher(window).replaceAll(" "));
			endpoints.add(new Endpoint(method.group(1), join(prefix, sub.find() ? sub.group(1) : ""),
					className + "#" + (name.find() ? name.group(1) : "?"), "jax-rs", path, line(lines, method.start())));
		}
	}

	private static void nest(String path, String content, int[] lines, List<Endpoint> endpoints) {
		Matcher controller = NEST_CONTROLLER.matcher(content);
		if (!controller.find()) {
			return;
		}
		String prefix = controller.group(1) == null ? "" : controller.group(1);
		Matcher className = Pattern.compile("class\\s+(\\w+)").matcher(content);
		String owner = className.find(controller.end()) ? className.group(1) : fileName(path);
		Matcher route = NEST_ROUTE.matcher(content);
		while (route.find()) {
			endpoints.add(new Endpoint(route.group(1).toUpperCase(Locale.ROOT),
					join(prefix, route.group(2) == null ? "" : route.group(2)), owner + "#" + route.group(3), "nestjs",
					path, line(lines, route.start())));
		}
	}

	private static void express(String path, String content, int[] lines, List<Endpoint> endpoints) {
		Matcher matcher = EXPRESS.matcher(content);
		while (matcher.find()) {
			String receiver = matcher.group(1);
			if (NOT_ROUTERS.contains(receiver)) {
				continue;
			}
			String method = matcher.group(2).equals("all") ? "ANY" : matcher.group(2).toUpperCase(Locale.ROOT);
			endpoints.add(new Endpoint(method, matcher.group(3), fileName(path), "express", path,
					line(lines, matcher.start())));
		}
	}

	private static void python(String path, String content, int[] lines, List<Endpoint> endpoints) {
		Map<String, String> prefixes = new HashMap<>();
		Matcher router = PY_PREFIX.matcher(content);
		while (router.find()) {
			Matcher value = PY_PREFIX_VALUE.matcher(router.group(2));
			prefixes.put(router.group(1), value.find() ? value.group(1) : "");
		}
		Matcher matcher = PY_ROUTE.matcher(content);
		while (matcher.find()) {
			String verb = matcher.group(2);
			List<String> methods;
			String framework;
			if (verb.equals("route") || verb.equals("api_route")) {
				Matcher listed = PY_METHODS.matcher(matcher.group(4));
				methods = listed.find() ? quotedMethods(listed.group(1)) : List.of("GET");
				framework = verb.equals("route") ? "flask" : "fastapi";
			}
			else {
				methods = List.of(verb.toUpperCase(Locale.ROOT));
				framework = content.contains("fastapi") || content.contains("APIRouter") ? "fastapi" : "flask";
			}
			String route = join(prefixes.getOrDefault(matcher.group(1), ""), matcher.group(3));
			for (String method : methods) {
				endpoints.add(new Endpoint(method, route, fileName(path) + "#" + matcher.group(5), framework, path,
						line(lines, matcher.start())));
			}
		}
	}

	private static List<String> quotedMethods(String list) {
		List<String> methods = new ArrayList<>();
		Matcher quoted = Pattern.compile("['\"](\\w+)['\"]").matcher(list);
		while (quoted.find()) {
			methods.add(quoted.group(1).toUpperCase(Locale.ROOT));
		}
		return methods.isEmpty() ? List.of("GET") : methods;
	}

	private static void django(String path, String content, int[] lines, List<Endpoint> endpoints) {
		Matcher matcher = DJANGO.matcher(content);
		while (matcher.find()) {
			if (matcher.group(2).equals("include")) {
				continue;
			}
			endpoints.add(new Endpoint("ANY", "/" + matcher.group(1).replaceAll("^\\^|\\$$", ""), matcher.group(2),
					"django", path, line(lines, matcher.start())));
		}
	}

	private static void aspNet(String path, String content, int[] lines, List<Endpoint> endpoints) {
		Matcher classMatcher = ASPNET_CLASS.matcher(content);
		boolean hasClass = classMatcher.find();
		String className = hasClass ? classMatcher.group(1) : fileName(path);
		// A [Route] before the class is the prefix of its actions
		Matcher classRoute = ASPNET_ROUTE.matcher(content);
		String prefix = "";
		if (hasClass && classRoute.find() && classRoute.start() < classMatcher.start()) {
			prefix = classRoute.group(1).replace("[controller]", className.replaceAll("Controller$", ""));
		}
		Matcher method = ASPNET_METHOD.matcher(content);
		while (method.find()) {
			String route = method.group(2) == null ? "" : method.group(2);
			endpoints.add(new Endpoint(method.group(1).toUpperCase(Locale.ROOT),
					route.startsWith("/") || route.startsWith("~/") ? route.replace("~", "") : join(prefix, route),
					className + "#" + method.group(3), "aspnet", path, line(lines, method.start())));
		}
		MINIMAL_API.matcher(content).results().forEach(m -> endpoints.add(new Endpoint(
				m.group(1).toUpperCase(Locale.ROOT), m.group(2), fileName(path), "aspnet", path, line(lines, m.start()))));
	}

	/** The paths of an annotation's arguments: its string literals, unless they belong to another attribute. */
	static List<String> paths(String args) {
		List<String> paths = new ArrayList<>();
		// Strings of produces/consumes/params/headers/name are not paths
		String cleaned = args.replaceAll("(produces|consumes|params|headers|name)\\s*=\\s*(\\{[^}]*\\}|\"[^\"]*\"|[\\w.]+)", "");
		Matcher strings = STRING.matcher(cleaned);
		while (strings.find()) {
			paths.add(strings.group(1));
		}
		return paths;
	}

	private static String requestMethod(String args) {
		Matcher matcher = REQUEST_METHOD.matcher(args);
		return matcher.find() ? matcher.group(1) : "ANY";
	}

	/** "/owners" + "{id}/edit" -> "/owners/{id}/edit"; never empty. */
	static String join(String prefix, String route) {
		String head = prefix.replaceAll("^/+|/+$", "");
		String tail = route.replaceAll("^/+", "");
		String joined = (head.isEmpty() ? "" : "/" + head) + (tail.isEmpty() ? "" : "/" + tail);
		return joined.isEmpty() ? "/" : joined.replaceAll("/{2,}", "/");
	}

	private static boolean isTest(String lower) {
		return lower.contains("/test/") || lower.contains("/tests/") || lower.contains("__tests__")
				|| lower.matches(".*(test|tests|spec)\\.[a-z]+$") || lower.matches(".*/test_[^/]*\\.py$");
	}

	private static int line(int[] lines, int index) {
		return Code.lineOf(lines, index);
	}

	private static String fileName(String path) {
		String name = path.substring(path.lastIndexOf('/') + 1);
		int dot = name.lastIndexOf('.');
		return dot > 0 ? name.substring(0, dot) : name;
	}

}
