package dev.codebase.assistant.graph;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Small helpers for reading source code without a parser: blanking comments and string literals (so that a class
 * named in a comment is not a reference), finding the end of a block, and collecting the names a piece of code uses.
 */
public final class Code {

	public enum Style {

		/** Java, Kotlin, C#, JavaScript and TypeScript: // and slash-star comments, quotes, backticks */
		C_LIKE,

		/** Python: # comments, single and triple quotes */
		PYTHON

	}

	private static final Pattern IDENTIFIER = Pattern.compile("(?<![\\w$.])[A-Za-z_$][\\w$]*");

	private static final Pattern GENERICS = Pattern.compile("<[^<>]*>");

	private Code() {
	}

	/**
	 * The source with the content of comments and string literals replaced by spaces. Line breaks and the length
	 * stay the same, so an index or a line number in the result is also valid in the original.
	 */
	public static String blankNoise(String source, Style style) {
		return style == Style.PYTHON ? blankPython(source) : blankCLike(source);
	}

	private static String blankCLike(String src) {
		StringBuilder out = new StringBuilder(src.length());
		int i = 0;
		int n = src.length();
		while (i < n) {
			char c = src.charAt(i);
			char next = i + 1 < n ? src.charAt(i + 1) : 0;
			if (c == '/' && next == '/') {
				while (i < n && src.charAt(i) != '\n') {
					out.append(' ');
					i++;
				}
			}
			else if (c == '/' && next == '*') {
				out.append("  ");
				i += 2;
				while (i < n && !(src.charAt(i) == '*' && i + 1 < n && src.charAt(i + 1) == '/')) {
					out.append(src.charAt(i) == '\n' ? '\n' : ' ');
					i++;
				}
				if (i < n) {
					out.append("  ");
					i += 2;
				}
			}
			else if (c == '"' || c == '\'' || c == '`') {
				out.append(c);
				i++;
				boolean mayContinue = c == '`'; // only template literals run over several lines
				while (i < n) {
					char e = src.charAt(i);
					if (e == '\\' && i + 1 < n) {
						out.append(' ').append(src.charAt(i + 1) == '\n' ? '\n' : ' ');
						i += 2;
					}
					else if (e == c || (e == '\n' && !mayContinue)) {
						break;
					}
					else {
						out.append(e == '\n' ? '\n' : ' ');
						i++;
					}
				}
				if (i < n && src.charAt(i) == c) {
					out.append(c);
					i++;
				}
			}
			else {
				out.append(c);
				i++;
			}
		}
		return out.toString();
	}

	private static String blankPython(String src) {
		StringBuilder out = new StringBuilder(src.length());
		int i = 0;
		int n = src.length();
		while (i < n) {
			char c = src.charAt(i);
			if (c == '#') {
				while (i < n && src.charAt(i) != '\n') {
					out.append(' ');
					i++;
				}
			}
			else if (c == '"' || c == '\'') {
				boolean triple = src.startsWith(String.valueOf(c).repeat(3), i);
				String quote = triple ? String.valueOf(c).repeat(3) : String.valueOf(c);
				out.append(quote);
				i += quote.length();
				while (i < n) {
					char e = src.charAt(i);
					if (e == '\\' && i + 1 < n) {
						out.append(' ').append(src.charAt(i + 1) == '\n' ? '\n' : ' ');
						i += 2;
					}
					else if (src.startsWith(quote, i) || (e == '\n' && !triple)) {
						break;
					}
					else {
						out.append(e == '\n' ? '\n' : ' ');
						i++;
					}
				}
				if (src.startsWith(quote, i)) {
					out.append(quote);
					i += quote.length();
				}
			}
			else {
				out.append(c);
				i++;
			}
		}
		return out.toString();
	}

	/** The index of every line start, so a character index can be turned into a line number. */
	public static int[] lineStarts(String text) {
		List<Integer> starts = new ArrayList<>();
		starts.add(0);
		for (int i = 0; i < text.length(); i++) {
			if (text.charAt(i) == '\n') {
				starts.add(i + 1);
			}
		}
		return starts.stream().mapToInt(Integer::intValue).toArray();
	}

	/** The 1-based line of a character index. */
	public static int lineOf(int[] lineStarts, int index) {
		int at = Arrays.binarySearch(lineStarts, index);
		return (at >= 0 ? at : -at - 2) + 1;
	}

	/** The index of the brace that closes the one at {@code open}, or -1 if the code ends first. */
	public static int matchingBrace(String text, int open) {
		int depth = 0;
		for (int i = open; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '{') {
				depth++;
			}
			else if (c == '}' && --depth == 0) {
				return i;
			}
		}
		return -1;
	}

	/** "Base[T]" -> "Base": Python's way of writing type arguments. */
	static String withoutBrackets(String text) {
		String current = text;
		for (String previous = null; !current.equals(previous);) {
			previous = current;
			current = current.replaceAll("\\[[^\\[\\]]*\\]", "");
		}
		return current;
	}

	/** "Base<T>" -> "Base", also for nested generics. */
	static String withoutGenerics(String text) {
		String current = text;
		for (String previous = null; !current.equals(previous);) {
			previous = current;
			current = GENERICS.matcher(current).replaceAll("");
		}
		return current;
	}

	/** Splits at commas that are not inside (), [], {} or <>. */
	static List<String> splitTopLevel(String list) {
		List<String> parts = new ArrayList<>();
		int depth = 0;
		int from = 0;
		for (int i = 0; i < list.length(); i++) {
			char c = list.charAt(i);
			if ("([{<".indexOf(c) >= 0) {
				depth++;
			}
			else if (")]}>".indexOf(c) >= 0) {
				depth--;
			}
			else if (c == ',' && depth == 0) {
				parts.add(list.substring(from, i));
				from = i + 1;
			}
		}
		parts.add(list.substring(from));
		return parts.stream().map(String::strip).filter(part -> !part.isEmpty()).toList();
	}

	/** The qualified name at the start of a type expression: "a.b.Base<T>(x)" -> "a.b.Base"; null if there is none. */
	static String leadingName(String typeExpression) {
		Matcher matcher = Pattern.compile("^[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*").matcher(typeExpression.strip());
		return matcher.find() ? matcher.group() : null;
	}

	/**
	 * How often each name that passes {@code keep} occurs as a plain identifier. A name after a dot is a member of
	 * something else (an object, a namespace), not a reference to a type, and is left out.
	 */
	static Map<String, Integer> identifiers(CharSequence text, Predicate<String> keep) {
		Map<String, Integer> counts = new LinkedHashMap<>();
		Matcher matcher = IDENTIFIER.matcher(text);
		while (matcher.find()) {
			String name = matcher.group();
			if (keep.test(name)) {
				counts.merge(name, 1, Integer::sum);
			}
		}
		return counts;
	}

	/** Type names are written in PascalCase in every language read here. */
	static boolean isPascalCase(String name) {
		return name.length() > 1 && Character.isUpperCase(name.charAt(0)) && name.chars().anyMatch(Character::isLowerCase);
	}

	/** The text of {@code text} between two indexes, with the given nested ranges (start, end) cut out. */
	static String without(String text, int from, int to, List<int[]> cutOut) {
		StringBuilder result = new StringBuilder();
		int position = from;
		for (int[] range : cutOut.stream().sorted((a, b) -> Integer.compare(a[0], b[0])).toList()) {
			if (range[0] >= position && range[1] <= to) {
				result.append(text, position, range[0]);
				position = range[1];
			}
		}
		result.append(text, position, to);
		return result.toString();
	}

	/** Folders of served assets and vendored code in web and script projects: not the code of the project itself. */
	private static final Set<String> ASSET_FOLDERS = Set.of("public", "static", "assets", "vendor", "third_party",
			"thirdparty", "wwwroot", "site-packages");

	/** A file in a folder of assets or vendored libraries, or a minified bundle. */
	public static boolean isAssetOrVendored(String path) {
		String[] segments = path.replace('\\', '/').toLowerCase(Locale.ROOT).split("/");
		for (int i = 0; i < segments.length - 1; i++) {
			if (ASSET_FOLDERS.contains(segments[i])) {
				return true;
			}
		}
		String file = segments[segments.length - 1];
		return file.contains(".min.") || file.contains(".bundle.");
	}

	/** "src/app/user.service.ts" -> "src.app.user.service": the path as dotted names, without the extension. */
	public static String dottedPath(String path) {
		String withoutExtension = path.replaceAll("\\.[A-Za-z0-9]+$", "");
		return dotted(withoutExtension);
	}

	public static String dotted(String slashed) {
		return slashed.replace('\\', '/').replaceAll("^/+|/+$", "").replace('/', '.');
	}

	/** "src.app.user" -> "src.app"; "user" -> "". */
	public static String parent(String dotted) {
		int dot = dotted.lastIndexOf('.');
		return dot < 0 ? "" : dotted.substring(0, dot);
	}

	public static String lastSegment(String dotted) {
		return dotted.substring(dotted.lastIndexOf('.') + 1);
	}

}
