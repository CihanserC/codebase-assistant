package dev.codebase.assistant.overview;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.codebase.assistant.graph.Code;
import dev.codebase.assistant.overview.Overview.Endpoint;

/**
 * The types a handler method works with, read from its source: the types of the fields it uses
 * ({@code owners.save(owner)} with a field {@code OwnerRepository owners}), its parameter types, and the types it
 * names in its body. The code graph only knows that OwnerController uses OwnerRepository and PetTypeRepository; this
 * tells which of them one endpoint calls. Patterns, not a compiler: a type reached through a local variable whose
 * type is not written ({@code var x = factory.make()}) is not found.
 */
final class HandlerUses {

	/** Languages with braces, where a method body can be found by matching braces. */
	private static final Set<String> BRACE_LANGUAGES = Set.of("java", "kt", "cs", "ts", "tsx", "js", "jsx", "mjs");

	/** Java and C#: "private final OwnerRepository owners;", "OwnerRepository owners)" (a constructor parameter). */
	private static final Pattern TYPE_THEN_NAME = Pattern
		.compile("\\b([A-Z]\\w*)(?:<[^;{}()=]*>)?(?:\\[\\])?\\??\\s+(\\w+)\\s*[;=,)]");

	/** Kotlin and TypeScript: "private val owners: OwnerRepository", "private readonly owners: OwnerRepository". */
	private static final Pattern NAME_THEN_TYPE = Pattern.compile("\\b(\\w+)\\s*\\??\\s*:\\s*([A-Z]\\w*)");

	private static final Pattern ANNOTATION = Pattern.compile("@\\w+(?:\\([^)]*\\))?");

	private static final Pattern IDENTIFIER =Pattern.compile("(?<![\\w$.])[A-Za-z_$][\\w$]*");

	private HandlerUses() {
	}

	/**
	 * The simple names of the types the endpoint's handler uses, sorted; null when the handler's source cannot be
	 * read this way (another language, an inline handler, a method without a body).
	 */
	static List<String> of(String path, String content, Endpoint endpoint) {
		String extension = path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
		int hash = endpoint.handler().indexOf('#');
		if (!BRACE_LANGUAGES.contains(extension) || hash < 0) {
			return null;
		}
		String method = endpoint.handler().substring(hash + 1);
		String code = Code.blankNoise(content, Code.Style.C_LIKE);
		int[] lines = Code.lineStarts(code);
		int from = lines[Math.max(0, Math.min(endpoint.line(), lines.length) - 1)];
		Matcher declaration = Pattern.compile("\\b" + Pattern.quote(method) + "\\s*(?:<[^>(]*>\\s*)?\\(").matcher(code);
		if (!declaration.find(from)) {
			return null;
		}
		int open = declaration.end() - 1;
		int close = matchingParen(code, open);
		if (close < 0) {
			return null;
		}
		String body = body(code, close + 1);
		if (body == null) {
			return null;
		}
		Map<String, String> fieldTypes = fieldTypes(code);
		Set<String> types = new TreeSet<>();
		// "@Valid Owner owner": the annotation is not a type the handler works with
		String parameters = ANNOTATION.matcher(code.substring(open + 1, close)).replaceAll(" ");
		collect(parameters, fieldTypes, types, false);
		Set<String> read = new HashSet<>(Set.of(method));
		List<String> bodies = new ArrayList<>(List.of(body));
		// A handler often delegates to a helper of its own class (PetClinic's findPaginatedForOwnersLastName), whose
		// fields count as the handler's: follow such calls two levels deep
		for (int level = 0; level <= HELPER_DEPTH; level++) {
			List<String> helpers = new ArrayList<>();
			for (String text : bodies) {
				collect(text.replace("this.", "      "), fieldTypes, types, true);
				if (level < HELPER_DEPTH) {
					helpers.addAll(helperBodies(code, text, read));
				}
			}
			bodies = helpers;
		}
		return List.copyOf(types);
	}

	/** Helper methods followed from a handler: its calls, and their calls. */
	static final int HELPER_DEPTH = 2;

	/** Words before a name followed by "(" that make it a call, not a declaration. */
	private static final Set<String> CALL_KEYWORDS = Set.of("return", "new", "await", "throw", "else", "case", "yield",
			"if", "while", "for", "switch", "catch", "synchronized", "typeof", "in", "is", "as");

	private static final Pattern CALL = Pattern.compile("(?<![\\w$.])([a-z_$][\\w$]*)\\s*\\(");

	/** The bodies of the methods of this file that the text calls without a receiver, read once each. */
	private static List<String> helperBodies(String code, String text, Set<String> read) {
		List<String> bodies = new ArrayList<>();
		Matcher call = CALL.matcher(text.replace("this.", "      "));
		while (call.find()) {
			String name = call.group(1);
			if (CALL_KEYWORDS.contains(name) || !read.add(name)) {
				continue;
			}
			Matcher candidate = Pattern.compile("\\b" + Pattern.quote(name) + "\\s*(?:<[^>(]*>\\s*)?\\(").matcher(code);
			while (candidate.find()) {
				if (!isDeclaration(code, candidate.start())) {
					continue;
				}
				int close = matchingParen(code, candidate.end() - 1);
				String body = close < 0 ? null : body(code, close + 1);
				if (body != null) {
					bodies.add(body);
					break;
				}
			}
		}
		return bodies;
	}

	/**
	 * Whether a name followed by "(" declares a method: it comes after a return type, a modifier or "fun"
	 * ("Page<Owner> findPaginated(", "private fun list(", "async load("), not after "(", "=", "." or "return".
	 */
	private static boolean isDeclaration(String code, int nameStart) {
		int i = nameStart - 1;
		while (i >= 0 && Character.isWhitespace(code.charAt(i))) {
			i--;
		}
		if (i < 0) {
			return false;
		}
		char before = code.charAt(i);
		if (before == '>' || before == ']' || before == '?') {
			return true;
		}
		if (!Character.isJavaIdentifierPart(before)) {
			return false;
		}
		int end = i + 1;
		while (i >= 0 && Character.isJavaIdentifierPart(code.charAt(i))) {
			i--;
		}
		return !CALL_KEYWORDS.contains(code.substring(i + 1, end));
	}

	/**
	 * The body after a parameter list: a block in braces, or the expression of a Kotlin "= ..." or an arrow
	 * function's "=> ...", up to the end of the statement. Null for a declaration without a body.
	 */
	private static String body(String code, int from) {
		for (int i = from; i < code.length(); i++) {
			char c = code.charAt(i);
			if (c == '{') {
				int end = Code.matchingBrace(code, i);
				return end < 0 ? null : code.substring(i + 1, end);
			}
			if (c == '=') {
				int end = code.indexOf('\n', i);
				int blank = code.indexOf("\n\n", i);
				return code.substring(i + 1, blank > 0 ? blank : end > 0 ? end : code.length());
			}
			if (c == ';') {
				return null;
			}
		}
		return null;
	}

	/** Field and constructor parameter names with their types, for the whole file. */
	private static Map<String, String> fieldTypes(String code) {
		Map<String, String> types = new HashMap<>();
		Matcher matcher = TYPE_THEN_NAME.matcher(code);
		while (matcher.find()) {
			types.putIfAbsent(matcher.group(2), matcher.group(1));
		}
		matcher = NAME_THEN_TYPE.matcher(code);
		while (matcher.find()) {
			types.putIfAbsent(matcher.group(1), matcher.group(2));
		}
		return types;
	}

	/** Types named in the text, and (for a body) the types of the fields it refers to. */
	private static void collect(String text, Map<String, String> fieldTypes, Set<String> types, boolean fields) {
		Matcher matcher = IDENTIFIER.matcher(text);
		while (matcher.find()) {
			String name = matcher.group();
			if (Character.isUpperCase(name.charAt(0)) && name.chars().anyMatch(Character::isLowerCase)) {
				types.add(name);
			}
			else if (fields && fieldTypes.containsKey(name)) {
				types.add(fieldTypes.get(name));
			}
		}
	}

	private static int matchingParen(String code, int open) {
		int depth = 0;
		for (int i = open; i < code.length(); i++) {
			char c = code.charAt(i);
			if (c == '(') {
				depth++;
			}
			else if (c == ')' && --depth == 0) {
				return i;
			}
		}
		return -1;
	}

}
