package dev.codebase.assistant.calls;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.codebase.assistant.graph.Code;
import dev.codebase.assistant.graph.JavaCallExtractor;
import dev.codebase.assistant.graph.JavaCallExtractor.FieldInfo;
import dev.codebase.assistant.graph.JavaCallExtractor.FileCalls;
import dev.codebase.assistant.graph.JavaCallExtractor.MethodInfo;
import dev.codebase.assistant.graph.JavaCallExtractor.Name;
import dev.codebase.assistant.graph.JavaCallExtractor.RawCall;
import dev.codebase.assistant.graph.JavaCallExtractor.Receiver;
import dev.codebase.assistant.graph.JavaCallExtractor.Result;
import dev.codebase.assistant.graph.JavaCallExtractor.Self;
import dev.codebase.assistant.graph.JavaCallExtractor.Super;
import dev.codebase.assistant.graph.JavaCallExtractor.TypeName;
import dev.codebase.assistant.graph.JavaCallExtractor.Unknown;
import dev.codebase.assistant.graph.JavaGraphExtractor.TypeInfo;
import dev.codebase.assistant.ingestion.chunking.DeclarationChunker;
import dev.codebase.assistant.ingestion.chunking.DeclarationChunker.Callable;

/**
 * The calls of Kotlin, C#, TypeScript, JavaScript and Python files, in the same raw form as
 * {@link JavaCallExtractor}'s, for {@link dev.codebase.assistant.graph.CallGraphBuilder} to resolve. There is no
 * parser: the methods and functions come from {@link DeclarationChunker#callables}, and in each body every
 * {@code name(} is a call whose receiver is read backwards ({@code this.repo.save(}, {@code owners.find(id).name(},
 * {@code new Owner(}). Variable types come from declarations ({@code Owner owner}, {@code owner: Owner}) and from
 * assignments of a constructor call ({@code val owner = Owner(...)}, {@code self.repo = repo}). Calls carry no number
 * of arguments: default and optional parameters are common in these languages, so methods are matched by name.
 */
public class TextCallExtractor {

	private enum Language {

		KOTLIN, CSHARP, SCRIPT, PYTHON;

		static Language of(String path) {
			String extension = path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
			return switch (extension) {
				case "kt", "kts" -> KOTLIN;
				case "cs" -> CSHARP;
				case "ts", "tsx", "mts", "cts", "js", "jsx", "mjs", "cjs" -> SCRIPT;
				case "py", "pyi" -> PYTHON;
				default -> null;
			};
		}

	}

	/** C#: "IOwnerRepository repository," "private readonly OwnerRepository _owners;" */
	private static final Pattern TYPE_THEN_NAME = Pattern
		.compile("\\b([A-Z][\\w.]*)(?:<[^;{}()=]*>)?(?:\\[\\])?\\??\\s+(@?\\w+)\\s*[;=,)]");

	/** Kotlin, TypeScript, Python: "val owners: OwnerRepository", "owners: OwnerRepository", "owner: Owner = ..." */
	private static final Pattern NAME_THEN_TYPE = Pattern.compile("\\b([A-Za-z_$][\\w$]*)\\s*[?!]?\\s*:\\s*([A-Z][\\w.]*)");

	/** "x = new Owner(", "val x = Owner(", "const x = new Owner(", "self.x = Owner(", "var x = await Owner.load(" */
	private static final Pattern CONSTRUCTED = Pattern.compile(
			"(?:\\b(?:this|self)\\s*\\.\\s*)?\\b([A-Za-z_$][\\w$]*)\\s*(?::[^=\\n;]+)?=\\s*(?:new\\s+)?([A-Z][\\w$.]*)\\s*(?:<[^<>()]*>)?\\s*\\(");

	/** "self.owners = owners", "this.owners = owners": a field that takes a parameter's type. */
	private static final Pattern FIELD_FROM_NAME = Pattern
		.compile("\\b(?:this|self)\\s*\\.\\s*([A-Za-z_$][\\w$]*)\\s*=\\s*([A-Za-z_$][\\w$]*)\\s*[;\\n]");

	private static final Pattern CALL = Pattern.compile("([A-Za-z_$][\\w$]*)\\s*(?:<[^<>()\\n]*>)?\\s*\\(");

	/** Words followed by "(" that are no calls. */
	private static final Set<String> KEYWORDS = Set.of("if", "for", "foreach", "while", "switch", "catch", "return",
			"function", "typeof", "sizeof", "nameof", "when", "lock", "using", "fixed", "elif", "and", "or", "not",
			"in", "is", "as", "print", "lambda", "yield", "await", "assert", "with", "except", "default", "checked",
			"unchecked", "constructor", "super", "base", "fun", "def", "async", "get", "set", "init");

	/** Types that wrap the value a method returns: the chain continues with what they hold. */
	private static final Set<String> WRAPPERS = Set.of("Promise", "Task", "ValueTask", "Optional", "Mono",
			"Observable", "Deferred", "Awaitable", "Coroutine");

	public boolean supports(String path) {
		return Language.of(path) != null;
	}

	/** @param types the file's types from the code graph's reader */
	public FileCalls extract(String path, String content, List<TypeInfo> types) {
		Language language = Language.of(path);
		List<Callable> callables = language == null ? List.of() : DeclarationChunker.callables(path, content, types);
		if (callables.isEmpty()) {
			return new FileCalls(List.of(), List.of());
		}
		String code = Code.blankNoise(content, language == Language.PYTHON ? Code.Style.PYTHON : Code.Style.C_LIKE);
		int[] lineStarts = Code.lineStarts(code);

		// The fields of each type: declarations and assignments anywhere in its text
		Map<String, Map<String, String>> fieldsByType = new HashMap<>();
		List<FieldInfo> fields = new ArrayList<>();
		for (TypeInfo type : types) {
			if ("module".equals(type.kind())) {
				continue;
			}
			String text = code.substring(index(lineStarts, type.startLine(), code),
					index(lineStarts, type.endLine() + 1, code));
			Map<String, String> typeFields = variableTypes(text, language, Map.of());
			fieldsByType.put(type.fqn(), typeFields);
			typeFields.forEach((name, raw) -> fields.add(new FieldInfo(type.fqn(), name, raw)));
		}

		List<MethodInfo> methods = new ArrayList<>();
		for (Callable callable : callables) {
			int headerStart = index(lineStarts, callable.headerLine(), code);
			Matcher name = Pattern.compile("(?<![\\w$])#?" + Pattern.quote(callable.name()) + "\\s*(?:<[^<>()]*>)?\\s*\\(")
				.matcher(code);
			boolean found = name.find(headerStart) && name.start() < index(lineStarts, callable.headerLine() + 1, code);
			if (!found && language == Language.SCRIPT) {
				// An arrow function or a function expression: "const useOwners = async (id: string): Owner[] =>"
				name = Pattern.compile("(?<![\\w$])" + Pattern.quote(callable.name())
						+ "\\s*(?::[^=\\n]+)?=\\s*(?:async\\s+)?(?:function\\s*\\*?\\s*[\\w$]*\\s*)?(?:<[^<>()]*>\\s*)?\\(")
					.matcher(code);
				found = name.find(headerStart) && name.start() < index(lineStarts, callable.headerLine() + 1, code);
			}
			if (!found) {
				continue;
			}
			int open = name.end() - 1;
			int close = matching(code, open);
			if (close < 0) {
				continue;
			}
			int end = index(lineStarts, callable.endLine() + 1, code);
			if (close >= end) {
				continue;
			}
			String parameters = code.substring(open + 1, close);
			String header = code.substring(headerStart, open);
			String afterParameters = code.substring(close + 1, Math.min(end, close + 200));
			String body = code.substring(close + 1, end);

			Map<String, String> typeFields = fieldsByType.getOrDefault(callable.typeFqn(), Map.of());
			Map<String, String> declaredTypes = new HashMap<>(typeFields);
			declaredTypes.putAll(variableTypes(parameters + "\n" + body, language, declaredTypes));
			Map<String, Receiver> variables = new HashMap<>();
			declaredTypes.forEach((variable, type) -> variables.put(variable, new TypeName(type)));
			callResults(code, close + 1, end, lineStarts, variables, language);
			List<String> parameterTypes = parameterTypes(parameters, language);

			String methodName = isConstructor(callable, language) ? JavaCallExtractor.CONSTRUCTOR : callable.name();
			methods.add(new MethodInfo(callable.typeFqn(), methodName, parameterTypes,
					returnType(header, afterParameters, language), isStatic(header, content, lineStarts, callable),
					path.replace('\\', '/'), callable.headerLine(), callable.endLine(),
					calls(body, close + 1, code, lineStarts, variables, language)));
		}
		return new FileCalls(methods, fields);
	}

	/** Declared and constructed variables of a piece of code, by name: the raw type name. */
	static Map<String, String> variableTypes(String text, Language language, Map<String, String> known) {
		Map<String, String> types = new HashMap<>();
		Matcher matcher = (language == Language.CSHARP ? TYPE_THEN_NAME : NAME_THEN_TYPE).matcher(text);
		while (matcher.find()) {
			String name = language == Language.CSHARP ? matcher.group(2) : matcher.group(1);
			String type = language == Language.CSHARP ? matcher.group(1) : matcher.group(2);
			types.putIfAbsent(name.replace("@", ""), type);
		}
		matcher = CONSTRUCTED.matcher(text);
		while (matcher.find()) {
			types.put(matcher.group(1), matcher.group(2));
		}
		matcher = FIELD_FROM_NAME.matcher(text);
		while (matcher.find()) {
			String type = types.getOrDefault(matcher.group(2), known.get(matcher.group(2)));
			if (type != null) {
				types.putIfAbsent(matcher.group(1), type);
			}
		}
		return types;
	}

	/** The type of each parameter as a signature shows it, without Python's self and cls. */
	private static List<String> parameterTypes(String parameters, Language language) {
		List<String> types = new ArrayList<>();
		for (String parameter : splitTopLevel(parameters)) {
			String text = parameter.strip().replaceAll("^(?:@\\w+(?:\\([^)]*\\))?\\s*)+", "");
			if (text.isEmpty() || (language == Language.PYTHON && (text.equals("self") || text.equals("cls")))) {
				continue;
			}
			text = text.replaceAll("=.*$", "").strip();
			String type;
			if (language == Language.CSHARP) {
				String[] words = text.replaceAll("<[^<>]*>", "").split("\\s+");
				type = words.length > 1 ? words[words.length - 2] : words[0];
			}
			else {
				int colon = text.indexOf(':');
				type = colon < 0 ? "any" : text.substring(colon + 1).strip().replaceAll("<.*$", "");
			}
			types.add(signatureType(type));
		}
		return types;
	}

	/** A type as a signature shows it, on one line: "{ id: string; ... }" is "object", "(x) => void" "function". */
	static String signatureType(String type) {
		String text = type.strip().replaceAll("\\s+", " ");
		if (text.isEmpty()) {
			return "any";
		}
		if (text.startsWith("{")) {
			return "object";
		}
		if (text.startsWith("(") || text.contains("=>")) {
			return "function";
		}
		return text.length() > 40 ? text.substring(0, 40).strip() + "…" : text;
	}

	/** The raw type a method returns, unwrapped from Promise, Task and the like; null when not written. */
	private static String returnType(String header, String afterParameters, Language language) {
		String written = null;
		if (language == Language.CSHARP) {
			Matcher matcher = Pattern.compile("([\\w.]+(?:<[^()]*>)?)\\s+[\\w$]+\\s*(?:<[^<>()]*>)?\\s*$").matcher(header);
			if (matcher.find()) {
				written = matcher.group(1);
			}
		}
		else {
			Matcher matcher = Pattern.compile(language == Language.PYTHON ? "^\\s*->\\s*([\\w.]+(?:\\[[^\\]]*\\])?)"
					: "^\\s*:\\s*([\\w.]+(?:<[^{}=]*>)?)(\\s*\\[\\s*\\])?").matcher(afterParameters);
			if (matcher.find()) {
				if (language != Language.PYTHON && matcher.group(2) != null) {
					return null; // "Owner[]": an array, whose methods are no Owner's
				}
				written = matcher.group(1);
			}
		}
		if (written == null) {
			return null;
		}
		Matcher generic = Pattern.compile("^([\\w.]+)\\s*[<\\[]\\s*([\\w.]+)").matcher(written);
		if (generic.find() && WRAPPERS.contains(generic.group(1))) {
			return generic.group(2);
		}
		String raw = written.replaceAll("[<\\[].*$", "");
		return raw.equals("void") || raw.equals("None") || raw.equals("Unit") || raw.isEmpty() ? null : raw;
	}

	private static boolean isConstructor(Callable callable, Language language) {
		String name = callable.name();
		return switch (language) {
			case SCRIPT, KOTLIN -> name.equals("constructor");
			case PYTHON -> name.equals("__init__");
			case CSHARP -> name.equals(lastSegment(callable.typeFqn()));
		};
	}

	/** A static method, or a Python @staticmethod / @classmethod. */
	private static boolean isStatic(String header, String content, int[] lineStarts, Callable callable) {
		if (header.matches("(?s).*\\bstatic\\b.*")) {
			return true;
		}
		int line = callable.headerLine() - 1;
		if (line >= 1) {
			String previous = content.substring(lineStarts[line - 1], lineStarts[line]).strip();
			return previous.startsWith("@staticmethod") || previous.startsWith("@classmethod");
		}
		return false;
	}

	/** "owner = ", "const owner: Owner = ", "val owner = await ": the start of an assignment. */
	private static final Pattern ASSIGNED = Pattern
		.compile("(?<![\\w$.])([A-Za-z_$][\\w$]*)\\s*(?::[^=\\n;]+)?=(?![=>])\\s*(?:await\\s+)?");

	/**
	 * Variables assigned the value of a call ({@code const owner = await this.service.create(name)}) that have no
	 * declared type: their type is what that call returns, known once the call graph is resolved.
	 */
	private static void callResults(String code, int from, int to, int[] lineStarts, Map<String, Receiver> variables,
			Language language) {
		Matcher matcher = ASSIGNED.matcher(code).region(from, to);
		while (matcher.find()) {
			String name = matcher.group(1);
			if (variables.containsKey(name)) {
				continue;
			}
			// The expression ends at a ";" or a line break outside brackets
			int depth = 0;
			int end = matcher.end();
			for (; end < to; end++) {
				char c = code.charAt(end);
				if (c == '(' || c == '[' || c == '{') {
					depth++;
				}
				else if (c == ')' || c == ']' || c == '}') {
					if (--depth < 0) {
						break;
					}
				}
				else if (depth == 0 && (c == ';' || c == '\n' || c == ',')) {
					break;
				}
			}
			int last = skipBack(code, end - 1);
			if (last > matcher.end() && code.charAt(last) == ')') {
				Receiver value = receiver(code, last, lineStarts, variables, language, 0);
				if (!(value instanceof Unknown)) {
					variables.put(name, value);
				}
			}
		}
	}

	/** Every call in a body: "name(" with what it is made on. */
	private static List<RawCall> calls(String body, int offset, String code, int[] lineStarts,
			Map<String, Receiver> variables, Language language) {
		List<RawCall> calls = new ArrayList<>();
		Matcher matcher = CALL.matcher(body);
		while (matcher.find()) {
			String name = matcher.group(1);
			int at = offset + matcher.start();
			// "super(...)" in a TypeScript or JavaScript constructor: the parent's constructor
			if (name.equals("super") && language == Language.SCRIPT && code.charAt(skipBack(code, at - 1)) != '.') {
				calls.add(new RawCall(new Super(), JavaCallExtractor.CONSTRUCTOR, -1, Code.lineOf(lineStarts, at)));
				continue;
			}
			if (KEYWORDS.contains(name) || isDeclaration(body, matcher.start())) {
				continue;
			}
			calls.add(callAt(code, at, name, lineStarts, variables, language));
		}
		return calls;
	}

	private static RawCall callAt(String code, int nameStart, String name, int[] lineStarts,
			Map<String, Receiver> variables, Language language) {
		int line = Code.lineOf(lineStarts, nameStart);
		int before = skipBack(code, nameStart - 1);
		if (before >= 2 && code.startsWith("new", before - 2) && !isIdentifierPart(code, before - 3)) {
			return new RawCall(new TypeName(name), JavaCallExtractor.CONSTRUCTOR, -1, line);
		}
		if (before >= 0 && code.charAt(before) == '.') {
			int receiverEnd = skipBack(code, before - 1);
			// "?." and "!!." of Kotlin, TypeScript and C#
			while (receiverEnd >= 0 && (code.charAt(receiverEnd) == '?' || code.charAt(receiverEnd) == '!')) {
				receiverEnd = skipBack(code, receiverEnd - 1);
			}
			// Python's constructor is __init__: super().__init__() calls the parent's
			String called = language == Language.PYTHON && name.equals("__init__") ? JavaCallExtractor.CONSTRUCTOR : name;
			return new RawCall(receiver(code, receiverEnd, lineStarts, variables, language, 0), called, -1, line);
		}
		return new RawCall(new Self(), name, -1, line);
	}

	/** What the expression that ends at {@code end} stands for, as the receiver of a call. */
	private static Receiver receiver(String code, int end, int[] lineStarts, Map<String, Receiver> variables,
			Language language, int depth) {
		if (end < 0 || depth > 8) {
			return new Unknown();
		}
		char last = code.charAt(end);
		if (last == ')') {
			int open = matchingBack(code, end);
			int nameEnd = open < 0 ? -1 : skipBack(code, open - 1);
			// Type arguments of a generic call: "find<Owner>("
			if (nameEnd >= 0 && code.charAt(nameEnd) == '>') {
				int lt = code.lastIndexOf('<', nameEnd);
				nameEnd = lt < 0 ? -1 : skipBack(code, lt - 1);
			}
			if (nameEnd < 0 || !isIdentifierPart(code, nameEnd)) {
				return new Unknown(); // a parenthesized expression
			}
			int nameStart = identifierStart(code, nameEnd);
			String name = code.substring(nameStart, nameEnd + 1);
			if (name.equals("super")) {
				return new Super(); // Python's super().save()
			}
			return new Result(callAt(code, nameStart, name, lineStarts, variables, language));
		}
		if (!isIdentifierPart(code, end)) {
			return new Unknown();
		}
		int start = identifierStart(code, end);
		String word = code.substring(start, end + 1);
		int before = skipBack(code, start - 1);
		if (before >= 0 && code.charAt(before) == '.') {
			Receiver left = receiver(code, skipBack(code, before - 1), lineStarts, variables, language, depth + 1);
			if (left instanceof Self) {
				// this.owners, self.owners: a field
				Receiver field = variables.get(word);
				return field != null ? field : new Name(word);
			}
			if (Character.isUpperCase(word.charAt(0)) && left instanceof TypeName qualifier) {
				return new TypeName(qualifier.raw() + "." + word); // Shop.Owners.Repository
			}
			return new Unknown();
		}
		return switch (word) {
			case "this", "self", "cls" -> new Self();
			case "base", "super" -> new Super();
			default -> {
				Receiver known = variables.get(word);
				yield known != null ? known : new Name(word);
			}
		};
	}

	/** "def name(", "fun name(", "function name(": a nested declaration, not a call. */
	private static boolean isDeclaration(String text, int nameStart) {
		int before = skipBack(text, nameStart - 1);
		if (before < 0 || !isIdentifierPart(text, before)) {
			return false;
		}
		String word = text.substring(identifierStart(text, before), before + 1);
		return word.equals("def") || word.equals("fun") || word.equals("function");
	}

	private static int skipBack(String code, int from) {
		int i = from;
		while (i >= 0 && Character.isWhitespace(code.charAt(i))) {
			i--;
		}
		return i;
	}

	private static boolean isIdentifierPart(String code, int index) {
		if (index < 0 || index >= code.length()) {
			return false;
		}
		char c = code.charAt(index);
		return Character.isLetterOrDigit(c) || c == '_' || c == '$';
	}

	private static int identifierStart(String code, int end) {
		int start = end;
		while (start > 0 && isIdentifierPart(code, start - 1)) {
			start--;
		}
		return start;
	}

	private static int matching(String code, int open) {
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

	private static int matchingBack(String code, int close) {
		int depth = 0;
		for (int i = close; i >= 0; i--) {
			char c = code.charAt(i);
			if (c == ')') {
				depth++;
			}
			else if (c == '(' && --depth == 0) {
				return i;
			}
		}
		return -1;
	}

	private static List<String> splitTopLevel(String text) {
		List<String> parts = new ArrayList<>();
		int depth = 0;
		int start = 0;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '(' || c == '<' || c == '[' || c == '{') {
				depth++;
			}
			else if (c == ')' || c == '>' || c == ']' || c == '}') {
				depth = Math.max(0, depth - 1);
			}
			else if (c == ',' && depth == 0) {
				parts.add(text.substring(start, i));
				start = i + 1;
			}
		}
		if (start < text.length()) {
			parts.add(text.substring(start));
		}
		return parts;
	}

	private static int index(int[] lineStarts, int line, String code) {
		return line - 1 < lineStarts.length ? lineStarts[Math.max(0, line - 1)] : code.length();
	}

	private static String lastSegment(String fqn) {
		return fqn.substring(fqn.lastIndexOf('.') + 1);
	}

}
