package dev.codebase.assistant.graph;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.codebase.assistant.graph.JavaGraphExtractor.Imports;
import dev.codebase.assistant.graph.JavaGraphExtractor.TypeInfo;

/**
 * C#: a namespace is a package, a {@code using} directive is a wildcard import of that namespace. A base list does
 * not say which entry is the class, so by the usual naming rule an entry called IName is an interface.
 */
public class CSharpGraphExtractor implements GraphExtractor {

	private static final Pattern NAMESPACE = Pattern.compile("(?m)^[ \\t]*namespace[ \\t]+([\\w.]+)");

	private static final Pattern USING = Pattern
		.compile("(?m)^[ \\t]*(?:global[ \\t]+)?using[ \\t]+(?:(\\w+)[ \\t]*=[ \\t]*)?([\\w.]+)[ \\t]*;");

	private static final Pattern DECLARATION = Pattern.compile("(?<![\\w.])(class|interface|struct|enum|record)\\s+(\\w+)");

	private static final Pattern METHOD = Pattern
		.compile("\\b([A-Za-z_]\\w*)\\s*(?:<[^<>()]*>)?\\s*\\([^()]*\\)\\s*(?:where\\s[^{;=]*)?(?:\\{|=>)");

	private static final Set<String> NOT_METHODS = Set.of("if", "for", "foreach", "while", "switch", "catch", "using",
			"lock", "fixed", "return", "typeof", "nameof", "sizeof", "when", "new", "get", "set", "init", "checked",
			"unchecked", "stackalloc", "default");

	@Override
	public boolean supports(String path) {
		return path.endsWith(".cs");
	}

	@Override
	public List<TypeInfo> extract(String path, String content) {
		String code = Code.blankNoise(content, Code.Style.C_LIKE);
		if (code.isBlank()) {
			return List.of();
		}
		int[] lineStarts = Code.lineStarts(code);
		List<int[]> namespaces = new ArrayList<>();
		List<String> namespaceNames = new ArrayList<>();
		Matcher namespaceMatch = NAMESPACE.matcher(code);
		while (namespaceMatch.find()) {
			namespaces.add(new int[] { namespaceMatch.start() });
			namespaceNames.add(namespaceMatch.group(1));
		}
		Imports imports = imports(code);

		List<Block> blocks = new ArrayList<>();
		Matcher matcher = DECLARATION.matcher(code);
		while (matcher.find()) {
			String before = code.substring(Math.max(0, matcher.start() - 40), matcher.start()).stripTrailing();
			String name = matcher.group(2);
			if (before.endsWith(":") || before.endsWith(",") || name.equals("where") || name.equals("new")) {
				continue; // a generic constraint ("where T : class"), not a declaration
			}
			blocks.add(block(code, matcher));
		}

		List<TypeInfo> types = new ArrayList<>();
		for (Block block : blocks) {
			String namespace = "";
			for (int i = 0; i < namespaces.size(); i++) {
				if (namespaces.get(i)[0] <= block.from) {
					namespace = namespaceNames.get(i);
				}
			}
			String packageName = namespace;
			List<int[]> nested = blocks.stream()
				.filter(other -> other != block && other.from > block.from && other.to <= block.to)
				.map(other -> new int[] { other.from, other.to })
				.toList();
			String own = Code.without(code, block.from, block.to, nested);

			String fqn = qualified(packageName, block, blocks);
			List<String> enclosing = new ArrayList<>();
			blocks.stream()
				.filter(other -> other != block && other.from < block.from && other.to >= block.to)
				.sorted((a, b) -> Integer.compare(b.from, a.from)) // innermost first
				.forEach(outer -> enclosing.add(qualified(packageName, outer, blocks)));

			Map<String, Integer> uses = Code.identifiers(own,
					name -> imports.single().containsKey(name) || Code.isPascalCase(name));
			uses.remove(block.name);
			block.extendsNames.forEach(uses::remove);
			block.implementsNames.forEach(uses::remove);

			int methods = 0;
			Matcher method = METHOD.matcher(own);
			while (method.find()) {
				if (!NOT_METHODS.contains(method.group(1))) {
					methods++;
				}
			}
			types.add(new TypeInfo(fqn, block.name, packageName, block.kind, path.replace('\\', '/'),
					Code.lineOf(lineStarts, block.from), Code.lineOf(lineStarts, block.to), methods, block.extendsNames,
					block.implementsNames, uses, enclosing, imports));
		}
		return types;
	}

	private static String qualified(String packageName, Block block, List<Block> blocks) {
		Block outer = blocks.stream()
			.filter(other -> other != block && other.from < block.from && other.to >= block.to)
			.reduce((a, b) -> a.from > b.from ? a : b)
			.orElse(null);
		String prefix = outer == null ? packageName : qualified(packageName, outer, blocks);
		return prefix.isEmpty() ? block.name : prefix + "." + block.name;
	}

	private record Block(String name, String kind, int from, int to, List<String> extendsNames,
			List<String> implementsNames) {
	}

	private static Block block(String code, Matcher matcher) {
		String keyword = matcher.group(1);
		String name = matcher.group(2);
		String kind = switch (keyword) {
			case "interface" -> "interface";
			case "enum" -> "enum";
			case "record" -> "record";
			default -> "class";
		};

		// The header ends at the body, or at a semicolon for a record without one
		int depth = 0;
		int end = code.length();
		int bodyStart = -1;
		for (int i = matcher.end(); i < code.length(); i++) {
			char c = code.charAt(i);
			if (c == '(' || c == '<') {
				depth++;
			}
			else if (c == ')' || c == '>') {
				depth--;
			}
			else if (depth <= 0 && c == '{') {
				bodyStart = i;
				end = i;
				break;
			}
			else if (depth <= 0 && c == ';') {
				end = i + 1;
				break;
			}
		}
		String header = code.substring(matcher.end(), Math.min(end, code.length()));
		int to = end;
		if (bodyStart >= 0) {
			int close = Code.matchingBrace(code, bodyStart);
			to = close < 0 ? code.length() : close + 1;
		}

		List<String> extendsNames = new ArrayList<>();
		List<String> implementsNames = new ArrayList<>();
		int colon = topLevelColon(header);
		if (colon >= 0) {
			String list = header.substring(colon + 1).replaceAll("\\bwhere\\b.*$", "").replaceAll("\\s+", " ");
			boolean first = true;
			for (String part : Code.splitTopLevel(list)) {
				String baseType = Code.leadingName(Code.withoutGenerics(part));
				if (baseType == null) {
					continue;
				}
				String simple = Code.lastSegment(baseType);
				boolean interfaceLike = simple.matches("I[A-Z].*");
				if (kind.equals("interface")) {
					extendsNames.add(baseType);
				}
				else if (first && !interfaceLike && !keyword.equals("struct") && !keyword.equals("enum")) {
					extendsNames.add(baseType);
				}
				else {
					implementsNames.add(baseType);
				}
				first = false;
			}
		}
		return new Block(name, kind, matcher.start(), to, extendsNames, implementsNames);
	}

	private static int topLevelColon(String header) {
		int depth = 0;
		for (int i = 0; i < header.length(); i++) {
			char c = header.charAt(i);
			if (c == '(' || c == '<') {
				depth++;
			}
			else if (c == ')' || c == '>') {
				depth--;
			}
			else if (c == ':' && depth == 0) {
				return i;
			}
		}
		return -1;
	}

	private static Imports imports(String code) {
		Map<String, String> single = new LinkedHashMap<>();
		List<String> wildcards = new ArrayList<>();
		Matcher matcher = USING.matcher(code);
		while (matcher.find()) {
			if (matcher.group(1) != null) {
				single.put(matcher.group(1), matcher.group(2)); // using Alias = A.B.C;
			}
			else {
				wildcards.add(matcher.group(2));
			}
		}
		return new Imports(single, wildcards);
	}

}
