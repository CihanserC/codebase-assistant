package dev.codebase.assistant.ingestion.chunking;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.codebase.assistant.graph.Code;
import dev.codebase.assistant.graph.GraphExtractors;
import dev.codebase.assistant.graph.JavaGraphExtractor.TypeInfo;

/**
 * Splits Kotlin, C#, TypeScript, JavaScript and Python files along their declarations, as {@link JavaChunker} does
 * for Java, instead of fixed windows of lines:
 * <ul>
 * <li>a type (class, interface, enum, ...) is one chunk; a large one becomes an outline (its members without their
 * bodies) and one chunk per method</li>
 * <li>top-level functions and multi-line declarations (a React component, a config object) get a chunk each</li>
 * <li>the lines left over (imports, small constants) are kept together</li>
 * </ul>
 * The types and their line ranges come from the code graph's readers ({@link GraphExtractors}), so both agree on what
 * a file declares. Members are found with small per-language patterns on the code with comments and strings blanked
 * out. A file nothing is found in returns no chunks, and {@link PlainTextChunker} takes over.
 */
public class DeclarationChunker implements Chunker {

	private enum Language {

		TYPESCRIPT("typescript"), JAVASCRIPT("javascript"), KOTLIN("kotlin"), CSHARP("csharp"), PYTHON("python");

		final String label;

		Language(String label) {
			this.label = label;
		}

		static Language of(String path) {
			String lower = path.toLowerCase(Locale.ROOT);
			String extension = lower.substring(lower.lastIndexOf('.') + 1);
			return switch (extension) {
				case "ts", "tsx", "mts", "cts" -> TYPESCRIPT;
				case "js", "jsx", "mjs", "cjs" -> JAVASCRIPT;
				case "kt", "kts" -> KOTLIN;
				case "cs" -> CSHARP;
				case "py", "pyi" -> PYTHON;
				default -> null;
			};
		}

	}

	/** A method or function: its lines, and the line where its body starts (the rest is left out of an outline). */
	record Member(String name, int startLine, int bodyLine, int endLine) {
	}

	/** A method of a class in TypeScript or JavaScript: modifiers, a name, type parameters, the parameter list. */
	private static final Pattern SCRIPT_MEMBER = Pattern.compile("(?m)^[ \\t]*(?:(?:public|private|protected|static|"
			+ "async|abstract|override|readonly|get|set|declare)\\s+)*\\*?\\s*(?<name>#?[A-Za-z_$][\\w$]*)\\s*"
			+ "(?:<[^<>()]*>)?\\s*\\(");

	/** A method of a C# type: at least one modifier or a return type before the name. */
	private static final Pattern CSHARP_MEMBER = Pattern.compile("(?m)^[ \\t]*(?:[\\w<>\\[\\],.?]+[ \\t]+)+"
			+ "(?<name>[A-Za-z_]\\w*)\\s*(?:<[^<>()]*>)?\\s*\\(");

	/** A Kotlin function, also an extension function ("fun Owner.fullName()"). */
	private static final Pattern KOTLIN_FUNCTION = Pattern.compile("(?m)^[ \\t]*(?:(?:private|protected|internal|"
			+ "public|open|override|abstract|final|inline|suspend|operator|infix|tailrec|external|actual|expect)\\s+)*"
			+ "fun\\s+(?:<[^>]*>\\s*)?(?:[\\w.<>?]+\\.)?(?<name>\\w+)\\s*\\(");

	private static final Pattern PYTHON_DEF = Pattern.compile("(?m)^(?<indent>[ \\t]*)(?:async[ \\t]+)?def[ \\t]+"
			+ "(?<name>[A-Za-z_]\\w*)\\s*\\(");

	/** A top-level declaration in TypeScript or JavaScript, at the start of a line. */
	private static final Pattern SCRIPT_TOP_LEVEL = Pattern.compile("(?m)^(?:export\\s+)?(?:default\\s+)?"
			+ "(?:declare\\s+)?(?:(?:async\\s+)?function\\s*\\*?\\s*|const\\s+|let\\s+|var\\s+|type\\s+)"
			+ "(?<name>[A-Za-z_$][\\w$]*)");

	/** A top-level arrow function or function expression: "export const useOwners = (id: string) =>". */
	private static final Pattern SCRIPT_ARROW = Pattern.compile("(?m)^(?:export\\s+)?(?:const|let|var)\\s+"
			+ "(?<name>[A-Za-z_$][\\w$]*)\\s*(?::[^=\\n]+)?=\\s*(?:async\\s+)?(?:<[^<>()]*>\\s*)?(?:\\(|function\\b)");

	/** A top-level function or property in Kotlin. */
	private static final Pattern KOTLIN_TOP_LEVEL = Pattern.compile("(?m)^(?:(?:private|internal|public|inline|"
			+ "suspend|operator|infix|tailrec|actual|expect|const)\\s+)*(?:fun|val|var)\\s+(?:<[^>]*>\\s*)?"
			+ "(?:[\\w.<>?]+\\.)?(?<name>\\w+)");

	/** Control-flow words that look like a call followed by a block: "if (x) {". */
	private static final Set<String> KEYWORDS = Set.of("if", "for", "foreach", "while", "switch", "catch", "with",
			"return", "else", "do", "try", "function", "new", "typeof", "await", "using", "lock", "fixed", "when",
			"sizeof", "nameof", "base", "this", "super", "throw", "yield", "in", "is", "as", "get", "set");

	/** A leftover piece of a file this small (imports of one name, "export default App") is not worth a vector. */
	private static final int MIN_LEFTOVER_CHARS = 80;

	private final GraphExtractors extractors = new GraphExtractors();

	@Override
	public boolean supports(String path, String content) {
		return Language.of(path) != null && extractors.supports(path);
	}

	@Override
	public List<CodeChunk> chunk(String path, String content) {
		Language language = Language.of(path);
		List<TypeInfo> types = extractors.extract(path, content);
		if (language == null || types.isEmpty()) {
			return List.of(); // unreadable, generated or vendored: plain windows
		}
		String code = Code.blankNoise(content, language == Language.PYTHON ? Code.Style.PYTHON : Code.Style.C_LIKE);
		Source source = new Source(path, language, lines(content), lines(code), code, Code.lineStarts(code));

		List<CodeChunk> chunks = new ArrayList<>();
		boolean[] covered = new boolean[source.lines.length + 2];
		// Outermost by lines: the readers also list the file's module as an enclosing scope
		List<TypeInfo> declared = types.stream().filter(type -> !"module".equals(type.kind())).toList();
		List<TypeInfo> outermost = declared.stream()
			.filter(type -> declared.stream()
				.noneMatch(other -> other != type && other.startLine() <= type.startLine()
						&& other.endLine() >= type.endLine()
						&& (other.startLine() < type.startLine() || other.endLine() > type.endLine())))
			.sorted(Comparator.comparingInt(TypeInfo::startLine))
			.toList();
		for (TypeInfo type : outermost) {
			int start = source.withLeadingComments(type.startLine());
			int end = Math.min(type.endLine(), source.lines.length);
			if (start > end || covered[type.startLine()]) {
				continue;
			}
			mark(covered, start, end);
			chunkType(source, type.name(), start, end, chunks);
		}
		for (Member function : source.topLevel(covered)) {
			mark(covered, function.startLine(), function.endLine());
			chunks.add(source.chunk(function.name(), function.startLine(), function.endLine()));
		}
		chunks.addAll(source.leftovers(covered));
		chunks.sort(Comparator.comparingInt(CodeChunk::startLine));
		return chunks;
	}

	/**
	 * A method or function of a file, for the call graph.
	 *
	 * @param typeFqn the type it is declared in; for a top-level function, the file's module (which may have no node
	 * in the code graph when the file also declares types)
	 * @param headerLine the line of its name; bodyLine where its body starts
	 */
	public record Callable(String typeFqn, String name, boolean topLevel, int headerLine, int bodyLine, int endLine) {
	}

	/**
	 * The methods of every type of the file (each in its innermost type) and its top-level functions, found the same
	 * way as for chunks. Empty for a language this chunker does not read.
	 *
	 * @param types the file's types from the code graph's reader
	 */
	public static List<Callable> callables(String path, String content, List<TypeInfo> types) {
		Language language = Language.of(path);
		if (language == null || types.isEmpty()) {
			return List.of();
		}
		String code = Code.blankNoise(content, language == Language.PYTHON ? Code.Style.PYTHON : Code.Style.C_LIKE);
		Source source = new Source(path, language, lines(content), lines(code), code, Code.lineStarts(code));
		List<TypeInfo> declared = types.stream().filter(type -> !"module".equals(type.kind())).toList();
		Map<Integer, Callable> byHeader = new java.util.TreeMap<>();
		boolean[] covered = new boolean[source.lines.length + 2];
		for (TypeInfo type : declared) {
			mark(covered, type.startLine(), Math.min(type.endLine(), source.lines.length));
			List<Member> members = new ArrayList<>(
					source.members(type.startLine(), Math.min(type.endLine(), source.lines.length)));
			// Interface and abstract methods have no body, but calls go to them
			members.addAll(source.bodiless(type.startLine(), Math.min(type.endLine(), source.lines.length), members));
			for (Member member : members) {
				int header = source.headerLine(member);
				// The innermost type holding the method: an outer type's search also finds its nested types' methods
				TypeInfo owner = declared.stream()
					.filter(other -> other.startLine() < header && other.endLine() >= member.endLine())
					.min(Comparator.comparingInt(other -> other.endLine() - other.startLine()))
					.orElse(type);
				byHeader.put(header, new Callable(owner.fqn(), member.name(), false, header, member.bodyLine(),
						member.endLine()));
			}
		}
		String module = types.stream()
			.filter(type -> "module".equals(type.kind()))
			.map(TypeInfo::fqn)
			.findFirst()
			.orElseGet(() -> declared.get(0).enclosingFqns().isEmpty() ? null
					: declared.get(0).enclosingFqns().get(declared.get(0).enclosingFqns().size() - 1));
		if (module != null && language != Language.CSHARP) {
			for (Member function : source.topLevel(covered)) {
				int header = source.headerLine(function);
				byHeader.putIfAbsent(header, new Callable(module, function.name(), true, header, function.bodyLine(),
						function.endLine()));
			}
			if (language == Language.TYPESCRIPT || language == Language.JAVASCRIPT) {
				// Arrow functions on one line, which chunks leave with the small lines: they are functions all the same
				Matcher arrow = SCRIPT_ARROW.matcher(code);
				while (arrow.find()) {
					int header = source.lineOf(arrow.start("name"));
					if (header < covered.length && !covered[header] && !byHeader.containsKey(header)) {
						int end = source.lineOf(statementEnd(code, arrow.end()));
						byHeader.put(header, new Callable(module, arrow.group("name"), true, header, header, end));
					}
				}
			}
		}
		return List.copyOf(byHeader.values());
	}

	/** One chunk for a type that fits, else an outline plus one chunk per member. */
	private static void chunkType(Source source, String name, int start, int end, List<CodeChunk> chunks) {
		String text = Lines.slice(source.lines, start, end);
		List<Member> members = text.length() <= ChunkingService.MAX_CHARS ? List.of() : source.members(start, end);
		if (members.isEmpty()) {
			chunks.add(new CodeChunk(source.path, source.language.label, name, start, end, text));
			return;
		}
		chunks.add(new CodeChunk(source.path, source.language.label, name + " (outline)", start, end,
				source.outline(start, end, members)));
		for (Member member : members) {
			chunks.add(source.chunk(name + "#" + member.name(), member.startLine(), member.endLine()));
		}
	}

	private static void mark(boolean[] covered, int start, int end) {
		for (int line = start; line <= end && line < covered.length; line++) {
			covered[line] = true;
		}
	}

	/** One file: its lines, and the same lines with comments and strings blanked out. */
	private record Source(String path, Language language, String[] lines, String[] codeLines, String code,
			int[] lineStarts) {

		CodeChunk chunk(String symbol, int start, int end) {
			return new CodeChunk(path, language.label, symbol, start, end, Lines.slice(lines, start, end));
		}

		/**
		 * Method declarations without a body in the lines of a type (interface and abstract methods): a parameter
		 * list, perhaps a return type, then ";" or the end of the line. Lines inside the given members are skipped.
		 */
		List<Member> bodiless(int start, int end, List<Member> withBody) {
			if (language == Language.PYTHON) {
				return List.of(); // Python methods always have a body
			}
			Pattern pattern = switch (language) {
				case TYPESCRIPT, JAVASCRIPT -> SCRIPT_MEMBER;
				case CSHARP -> CSHARP_MEMBER;
				default -> KOTLIN_FUNCTION;
			};
			List<Member> found = new ArrayList<>();
			Matcher matcher = pattern.matcher(code).region(indexOfLine(Math.min(start + 1, end)), indexOfLine(end + 1));
			while (matcher.find()) {
				int line = lineOf(matcher.start("name"));
				boolean inside = withBody.stream().anyMatch(m -> line >= m.startLine() && line <= m.endLine());
				if (inside || KEYWORDS.contains(matcher.group("name"))) {
					continue;
				}
				int close = matching(code, matcher.end() - 1, '(', ')');
				if (close > 0 && !hasBody(close + 1)) {
					found.add(new Member(matcher.group("name"), line, line, lineOf(close)));
				}
			}
			return found;
		}

		/** Whether a body ("{", "=", "=>") follows a parameter list, also on the next line (C#'s own-line braces). */
		private boolean hasBody(int from) {
			int depth = 0;
			for (int i = from; i < code.length(); i++) {
				char c = code.charAt(i);
				if (c == '<' || c == '(' || c == '[') {
					depth++;
				}
				else if ((c == '>' && (i == 0 || code.charAt(i - 1) != '=')) || c == ')' || c == ']') {
					depth = Math.max(0, depth - 1);
				}
				else if (depth == 0 && (c == '{' || c == '=')) {
					return true;
				}
				else if (depth == 0 && (c == ';' || c == '}')) {
					return false;
				}
				else if (depth == 0 && c == '\n') {
					int next = i + 1;
					while (next < code.length() && Character.isWhitespace(code.charAt(next))) {
						next++;
					}
					return next < code.length() && (code.charAt(next) == '{' || code.charAt(next) == '='
							|| code.charAt(next) == ':');
				}
			}
			return false;
		}

		/** The line of a member's name: its start line may include the comments and decorators above it. */
		int headerLine(Member member) {
			for (int line = member.startLine(); line <= member.bodyLine() && line <= codeLines.length; line++) {
				if (Pattern.compile("(?<![\\w$#])#?" + Pattern.quote(member.name()) + "\\b")
					.matcher(codeLines[line - 1])
					.find()) {
					return line;
				}
			}
			return member.bodyLine();
		}

		/** The 1-based line of a character index of {@link #code}. */
		int lineOf(int index) {
			return Code.lineOf(lineStarts, index);
		}

		int indexOfLine(int line) {
			return line - 1 < lineStarts.length ? lineStarts[line - 1] : code.length();
		}

		/** The start line moved up over the doc comments, decorators and attributes right above a declaration. */
		int withLeadingComments(int line) {
			int start = line;
			while (start > 1) {
				String previous = lines[start - 2].strip();
				boolean attached = language == Language.PYTHON ? previous.startsWith("@") || previous.startsWith("#")
						: previous.startsWith("//") || previous.startsWith("/*") || previous.startsWith("*")
								|| previous.startsWith("@") || (language == Language.CSHARP && previous.startsWith("["));
				if (previous.isEmpty() || !attached) {
					break;
				}
				start--;
			}
			return start;
		}

		/** The methods directly inside the lines of a type (a method's own nested functions stay in it). */
		List<Member> members(int start, int end) {
			Pattern pattern = switch (language) {
				case TYPESCRIPT, JAVASCRIPT -> SCRIPT_MEMBER;
				case CSHARP -> CSHARP_MEMBER;
				case KOTLIN -> KOTLIN_FUNCTION;
				case PYTHON -> PYTHON_DEF;
			};
			// From the line after the type's header, so the class itself is not taken for a method
			int from = indexOfLine(Math.min(start + 1, end));
			int to = indexOfLine(end + 1);
			List<Member> members = new ArrayList<>();
			Matcher matcher = pattern.matcher(code).region(from, to);
			int cursor = from;
			while (matcher.find()) {
				if (matcher.start() < cursor || KEYWORDS.contains(matcher.group("name"))) {
					continue;
				}
				Member member = language == Language.PYTHON ? pythonBlock(matcher) : braceMember(matcher, to);
				if (member != null && member.endLine() <= end) {
					members.add(member);
					cursor = indexOfLine(member.endLine() + 1);
				}
			}
			return members;
		}

		/** A C-like member: the parameter list, then a "{ ... }" body or an expression body ("=" or "=>"). */
		private Member braceMember(Matcher matcher, int limit) {
			int open = matcher.end() - 1;
			int close = matching(code, open, '(', ')');
			if (close < 0) {
				return null;
			}
			// Between the parameters and the body: a return type, "where" clauses, a base constructor call
			for (int i = close + 1; i < Math.min(limit, close + 300); i++) {
				char c = code.charAt(i);
				if (c == ';' || c == '}') {
					return null; // a declaration without a body: abstract, an interface method, a call
				}
				if (c == '{') {
					int bodyEnd = Code.matchingBrace(code, i);
					return bodyEnd < 0 ? null : member(matcher, lineOf(i), lineOf(bodyEnd));
				}
				if (c == '=' && i + 1 < code.length() && code.charAt(i + 1) != '=') {
					int bodyEnd = expressionEnd(code, i + 1);
					return member(matcher, lineOf(i), lineOf(bodyEnd));
				}
			}
			return null;
		}

		private Member member(Matcher matcher, int bodyLine, int endLine) {
			int headerLine = lineOf(matcher.start("name"));
			return new Member(matcher.group("name"), withLeadingComments(headerLine), bodyLine, endLine);
		}

		/** A Python def: the signature, then every line indented deeper than the def. */
		private Member pythonBlock(Matcher matcher) {
			int headerLine = lineOf(matcher.start("name"));
			int close = matching(code, matcher.end() - 1, '(', ')');
			int signatureEnd = close < 0 ? headerLine : lineOf(close);
			int indent = indentOf(codeLines[headerLine - 1]);
			int last = signatureEnd;
			for (int line = signatureEnd + 1; line <= codeLines.length; line++) {
				String text = codeLines[line - 1];
				if (text.isBlank()) {
					continue;
				}
				if (indentOf(text) <= indent) {
					break;
				}
				last = line;
			}
			return new Member(matcher.group("name"), withLeadingComments(headerLine), signatureEnd, last);
		}

		/** The type with the bodies of its members replaced by "…": a compact overview of its API. */
		String outline(int start, int end, List<Member> members) {
			StringBuilder outline = new StringBuilder();
			int line = start;
			for (Member member : members) {
				append(outline, line, member.bodyLine());
				int hiddenEnd = language == Language.PYTHON ? member.endLine() : member.endLine() - 1;
				if (hiddenEnd > member.bodyLine()) {
					String indent = lines[member.bodyLine() - 1].substring(0, indentOf(lines[member.bodyLine() - 1]));
					outline.append(indent).append("    …\n");
				}
				line = Math.max(hiddenEnd, member.bodyLine()) + 1;
			}
			append(outline, line, end);
			return outline.toString().stripTrailing();
		}

		private void append(StringBuilder text, int from, int to) {
			for (int line = from; line <= to && line <= lines.length; line++) {
				text.append(lines[line - 1]).append('\n');
			}
		}

		/** Functions and multi-line declarations outside the types. */
		List<Member> topLevel(boolean[] covered) {
			List<Member> found = new ArrayList<>();
			if (language == Language.CSHARP) {
				return found; // C# code lives in types
			}
			Pattern pattern = switch (language) {
				case TYPESCRIPT, JAVASCRIPT -> SCRIPT_TOP_LEVEL;
				case KOTLIN -> KOTLIN_TOP_LEVEL;
				default -> PYTHON_DEF;
			};
			Matcher matcher = pattern.matcher(code);
			int cursor = 0;
			while (matcher.find()) {
				int headerLine = lineOf(matcher.start("name"));
				if (matcher.start() < cursor || covered[headerLine]) {
					continue;
				}
				Member member;
				if (language == Language.PYTHON) {
					if (!matcher.group("indent").isEmpty()) {
						continue; // a method, or a function nested in one
					}
					member = pythonBlock(matcher);
				}
				else {
					int end = statementEnd(code, matcher.end());
					member = new Member(matcher.group("name"), withLeadingComments(headerLine), headerLine, lineOf(end));
				}
				// A one-line constant is left with the other small lines
				if (member.endLine() > headerLine && !anyCovered(covered, member.startLine(), member.endLine())) {
					found.add(member);
					cursor = indexOfLine(member.endLine() + 1);
				}
			}
			return found;
		}

		private static boolean anyCovered(boolean[] covered, int start, int end) {
			for (int line = start; line <= end && line < covered.length; line++) {
				if (covered[line]) {
					return true;
				}
			}
			return false;
		}

		/** The lines no declaration took, one chunk per run of lines; tiny runs are dropped. */
		List<CodeChunk> leftovers(boolean[] covered) {
			List<CodeChunk> chunks = new ArrayList<>();
			String name = path.substring(path.lastIndexOf('/') + 1);
			int line = 1;
			while (line <= lines.length) {
				if (covered[line]) {
					line++;
					continue;
				}
				int start = line;
				while (line <= lines.length && !covered[line]) {
					line++;
				}
				int end = line - 1;
				while (start <= end && lines[start - 1].isBlank()) {
					start++;
				}
				while (end >= start && lines[end - 1].isBlank()) {
					end--;
				}
				if (start <= end) {
					String text = Lines.slice(lines, start, end);
					if (text.strip().length() >= MIN_LEFTOVER_CHARS) {
						chunks.add(new CodeChunk(path, language.label, name + " (top level)", start, end, text));
					}
				}
			}
			return chunks;
		}

	}

	/** Split on line feeds only, as {@link Code#lineStarts} counts lines, so line numbers agree. */
	private static String[] lines(String text) {
		String[] lines = text.split("\n", -1);
		for (int i = 0; i < lines.length; i++) {
			if (lines[i].endsWith("\r")) {
				lines[i] = lines[i].substring(0, lines[i].length() - 1);
			}
		}
		return lines;
	}

	private static int indentOf(String line) {
		int indent = 0;
		while (indent < line.length() && (line.charAt(indent) == ' ' || line.charAt(indent) == '\t')) {
			indent++;
		}
		return indent;
	}

	/** The index of the bracket that closes the one at {@code open}, or -1. */
	static int matching(String code, int open, char opening, char closing) {
		int depth = 0;
		for (int i = open; i < code.length(); i++) {
			char c = code.charAt(i);
			if (c == opening) {
				depth++;
			}
			else if (c == closing && --depth == 0) {
				return i;
			}
		}
		return -1;
	}

	/**
	 * The end of an expression body ("= 42", "=> a + b"): a ";" or a line break outside brackets, once the expression
	 * has started.
	 */
	static int expressionEnd(String code, int from) {
		int depth = 0;
		boolean started = false;
		for (int i = from; i < code.length(); i++) {
			char c = code.charAt(i);
			if (c == '(' || c == '[' || c == '{') {
				depth++;
			}
			else if (c == ')' || c == ']' || c == '}') {
				if (--depth < 0) {
					return i - 1; // the end of the enclosing block
				}
			}
			else if (depth == 0 && (c == ';' || (c == '\n' && started))) {
				return c == '\n' ? i - 1 : i;
			}
			if (!Character.isWhitespace(c) && c != '>') {
				started = true;
			}
		}
		return code.length() - 1;
	}

	/**
	 * The end of a top-level statement: a ";" outside brackets, or a line break outside brackets after which the next
	 * line starts at the margin with something that does not continue the expression.
	 */
	static int statementEnd(String code, int from) {
		int depth = 0;
		for (int i = from; i < code.length(); i++) {
			char c = code.charAt(i);
			if (c == '(' || c == '[' || c == '{') {
				depth++;
			}
			else if (c == ')' || c == ']' || c == '}') {
				depth = Math.max(0, depth - 1);
			}
			else if (depth == 0 && c == ';') {
				return i;
			}
			else if (depth == 0 && c == '\n' && startsNewStatement(code, i + 1)) {
				return i - 1;
			}
		}
		return code.length() - 1;
	}

	/** Whether the next non-blank line starts at the margin and does not continue an expression. */
	private static boolean startsNewStatement(String code, int from) {
		int i = from;
		while (i < code.length()) {
			int lineEnd = code.indexOf('\n', i);
			String line = code.substring(i, lineEnd < 0 ? code.length() : lineEnd);
			if (!line.isBlank()) {
				char first = line.charAt(0);
				return !Character.isWhitespace(first) && ".?:)]}|&+-*/,=<>".indexOf(first) < 0;
			}
			if (lineEnd < 0) {
				return true;
			}
			i = lineEnd + 1;
		}
		return true;
	}

}
