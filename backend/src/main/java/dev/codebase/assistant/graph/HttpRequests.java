package dev.codebase.assistant.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The HTTP requests a test sends to its own application, read from its text. A test that drives a controller
 * through MockMvc ({@code perform(post("/owners/new"))}) never calls the handler method, so the call graph alone
 * misses it; its requests tie it to the endpoints instead. Read: MockMvc and RestAssured
 * ({@code get("/x")}), WebTestClient ({@code .get().uri("/x")}), RestTemplate and TestRestTemplate
 * ({@code getForEntity("/x")}, {@code exchange("/x", HttpMethod.PUT, ...)}), {@code request(HttpMethod.GET, "/x")},
 * supertest and test clients ({@code .get('/x')}), Go's {@code httptest.NewRequest("GET", "/x", nil)}.
 *
 * <p>
 * A path is a string literal that starts with "/" (or a URL); what is concatenated or interpolated into it becomes
 * a path variable: {@code "/owners/" + id + "/edit"} is {@code /owners/{}/edit}.
 */
public final class HttpRequests {

	/** @param offset where the request starts in the text that was read */
	public record Found(String method, String path, int offset) {
	}

	private static final String METHODS = "get|post|put|patch|delete|head|options";

	private static final Set<String> METHOD_NAMES = Set.of(METHODS.toUpperCase(Locale.ROOT).split("\\|"));

	/** {@code get("/x")}, {@code .post('/x')}, {@code MockMvcRequestBuilders.put("/x")}, {@code client.get(f"/x")} */
	private static final Pattern SHORTHAND = Pattern.compile("(?<![\\w$])(" + METHODS + ")\\s*\\(\\s*");

	/** {@code getForEntity("/x")}, {@code postForObject("/x", ...)} */
	private static final Pattern REST_TEMPLATE = Pattern
		.compile("(?<![\\w$])(get|post|put|patch|delete)For(?:Entity|Object|Location)\\s*\\(\\s*");

	/** {@code .get().uri("/x")} */
	private static final Pattern WEB_TEST_CLIENT = Pattern
		.compile("\\.(" + METHODS + ")\\s*\\(\\s*\\)\\s*\\.uri\\s*\\(\\s*");

	/** {@code request(HttpMethod.GET, "/x")}, {@code httptest.NewRequest("GET", "/x", nil)} */
	private static final Pattern WITH_METHOD = Pattern.compile(
			"(?<![\\w$])(?:request|NewRequest|NewRequestWithContext)\\s*\\(\\s*(?:\\w+\\s*,\\s*)?(?:HttpMethod\\.|http\\.Method|\")(\\w+)\"?\\s*,\\s*");

	/** {@code exchange("/x", HttpMethod.PUT, ...)}: the method comes after the path */
	private static final Pattern EXCHANGE = Pattern.compile("(?<![\\w$])exchange\\s*\\(\\s*");

	private static final Pattern EXCHANGE_METHOD = Pattern.compile("\\s*,\\s*HttpMethod\\.(\\w+)");

	private HttpRequests() {
	}

	/** The requests in the text, in order. */
	public static List<Found> find(CharSequence text) {
		List<Found> found = new ArrayList<>();
		for (Pattern pattern : List.of(SHORTHAND, REST_TEMPLATE, WEB_TEST_CLIENT, WITH_METHOD)) {
			Matcher matcher = pattern.matcher(text);
			while (matcher.find()) {
				Parsed parsed = path(text, matcher.end());
				String method = matcher.group(1).toUpperCase(Locale.ROOT);
				if (parsed != null && METHOD_NAMES.contains(method)) {
					found.add(new Found(method, parsed.path(), matcher.start()));
				}
			}
		}
		Matcher exchange = EXCHANGE.matcher(text);
		while (exchange.find()) {
			Parsed parsed = path(text, exchange.end());
			if (parsed != null) {
				Matcher method = EXCHANGE_METHOD.matcher(text).region(parsed.end(), text.length());
				if (method.lookingAt()) {
					found.add(new Found(method.group(1).toUpperCase(Locale.ROOT), parsed.path(), exchange.start()));
				}
			}
		}
		found.sort((a, b) -> Integer.compare(a.offset(), b.offset()));
		return found;
	}

	private record Parsed(String path, int end) {
	}

	/**
	 * The path at {@code start}: string literals joined with "+", where what is not a literal becomes a variable.
	 * Null when it does not start with a literal that is a path or a URL.
	 */
	private static Parsed path(CharSequence text, int start) {
		StringBuilder out = new StringBuilder();
		int i = start;
		boolean first = true;
		while (true) {
			i = skipSpace(text, i);
			if (i + 1 < text.length() && text.charAt(i) == 'f' && isQuote(text.charAt(i + 1))) {
				i++; // a Python f-string: its {name} is already a variable
			}
			if (i < text.length() && isQuote(text.charAt(i))) {
				char quote = text.charAt(i);
				int end = i + 1;
				while (end < text.length() && text.charAt(end) != quote && text.charAt(end) != '\n') {
					end += text.charAt(end) == '\\' ? 2 : 1;
				}
				if (end >= text.length() || text.charAt(end) != quote) {
					return null;
				}
				out.append(text, i + 1, end);
				i = end + 1;
			}
			else if (!first) {
				int begin = i;
				int depth = 0;
				while (i < text.length()) {
					char c = text.charAt(i);
					if (c == '(' || c == '[' || c == '{') {
						depth++;
					}
					else if (c == ')' || c == ']' || c == '}') {
						if (depth == 0) {
							break;
						}
						depth--;
					}
					else if (depth == 0 && (c == '+' || c == ',' || c == ';' || c == '\n')) {
						break;
					}
					i++;
				}
				if (i == begin) {
					return null;
				}
				out.append("{}");
			}
			else {
				return null;
			}
			first = false;
			int next = skipSpace(text, i);
			if (next < text.length() && text.charAt(next) == '+') {
				i = next + 1;
				continue;
			}
			String path = normalize(out.toString());
			return path == null ? null : new Parsed(path, i);
		}
	}

	/** Interpolations become variables; the scheme and host, the query and a trailing slash go. */
	static String normalize(String raw) {
		String path = raw.replaceAll("\\$\\{[^}]*}", "{}").replaceAll("\\$[A-Za-z_]\\w*", "{}");
		path = path.replaceFirst("^https?://[^/]*", "");
		if (!path.startsWith("/")) {
			return null;
		}
		int query = indexOfAny(path, '?', '#');
		if (query >= 0) {
			path = path.substring(0, query);
		}
		if (path.length() > 1 && path.endsWith("/")) {
			path = path.substring(0, path.length() - 1);
		}
		return path;
	}

	/**
	 * How well a request path fits an endpoint's path: -1 when it does not, else a score where more is a closer fit.
	 * An equal segment scores 2, a variable of the endpoint 1, and a variable of the request against a fixed segment
	 * of the endpoint 0: {@code /owners/new} goes to that endpoint rather than to {@code /owners/{ownerId}}, and
	 * {@code "/owners/" + id} the other way round. A segment of the endpoint ({@code {id}}, {@code :id},
	 * {@code <int:id>}, {@code [id]}, {@code *}) or of the request ({@code {}}, {@code {ownerId}}, {@code %d}) can be
	 * a variable.
	 */
	public static int fit(String endpointPath, String requestPath) {
		String[] endpoint = segments(endpointPath);
		String[] request = segments(requestPath);
		if (endpoint.length != request.length) {
			return -1;
		}
		int score = 0;
		for (int i = 0; i < endpoint.length; i++) {
			if (endpoint[i].equals(request[i])) {
				score += 2;
			}
			else if (isVariable(endpoint[i])) {
				score += 1;
			}
			else if (!request[i].contains("{") && !request[i].contains("%")) {
				return -1;
			}
		}
		return score;
	}

	/** Whether a request with this method reaches an endpoint with that one ("ANY" takes every method). */
	public static boolean sameMethod(String endpointMethod, String requestMethod) {
		String method = endpointMethod.toUpperCase(Locale.ROOT);
		return method.equals("ANY") || method.equals("*") || method.contains(requestMethod.toUpperCase(Locale.ROOT));
	}

	private static String[] segments(String path) {
		String trimmed = path.replaceAll("^/+|/+$", "");
		return trimmed.isEmpty() ? new String[0] : trimmed.split("/+");
	}

	private static boolean isVariable(String segment) {
		return segment.startsWith("{") || segment.startsWith(":") || segment.startsWith("<")
				|| segment.startsWith("[") || segment.equals("*");
	}

	private static int skipSpace(CharSequence text, int i) {
		while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
			i++;
		}
		return i;
	}

	private static boolean isQuote(char c) {
		return c == '"' || c == '\'' || c == '`';
	}

	private static int indexOfAny(String text, char a, char b) {
		int first = text.indexOf(a);
		int second = text.indexOf(b);
		return first < 0 ? second : second < 0 ? first : Math.min(first, second);
	}

}
