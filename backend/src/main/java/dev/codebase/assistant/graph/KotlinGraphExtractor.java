package dev.codebase.assistant.graph;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.codebase.assistant.graph.JavaGraphExtractor.Imports;
import dev.codebase.assistant.graph.JavaGraphExtractor.TypeInfo;

/**
 * Kotlin: the same package and import rules as Java. In a supertype list, a name with constructor arguments
 * ({@code Base()}) is the superclass and the others are interfaces.
 */
public class KotlinGraphExtractor implements GraphExtractor {

	private static final Pattern PACKAGE = Pattern.compile("(?m)^[ \\t]*package[ \\t]+([\\w.]+)");

	private static final Pattern IMPORT = Pattern
		.compile("(?m)^[ \\t]*import[ \\t]+([\\w.]+?)(\\.\\*)?(?:[ \\t]+as[ \\t]+(\\w+))?[ \\t]*$");

	private static final Pattern DECLARATION = Pattern.compile("(?<![\\w.])(class|interface|object)\\s+(\\w+)");

	private static final Pattern FUNCTION = Pattern.compile("\\bfun\\s+");

	@Override
	public boolean supports(String path) {
		return path.endsWith(".kt") || path.endsWith(".kts");
	}

	@Override
	public List<TypeInfo> extract(String path, String content) {
		String code = Code.blankNoise(content, Code.Style.C_LIKE);
		if (code.isBlank()) {
			return List.of();
		}
		int[] lineStarts = Code.lineStarts(code);
		Matcher packageMatch = PACKAGE.matcher(code);
		String packageName = packageMatch.find() ? packageMatch.group(1) : "";
		Imports imports = imports(code);

		List<Block> blocks = new ArrayList<>();
		Matcher matcher = DECLARATION.matcher(code);
		while (matcher.find()) {
			String before = code.substring(Math.max(0, matcher.start() - 40), matcher.start());
			if (before.matches("(?s).*\\bcompanion\\s+$") || before.endsWith("::")) {
				continue; // "companion object Factory" belongs to its class; "Foo::class" is a reference
			}
			blocks.add(block(code, matcher, before));
		}

		List<TypeInfo> types = new ArrayList<>();
		for (Block block : blocks) {
			List<int[]> nested = blocks.stream()
				.filter(other -> other != block && other.from > block.from && other.to <= block.to)
				.map(other -> new int[] { other.from, other.to })
				.toList();
			String own = Code.without(code, block.from, block.to, nested);

			List<Block> outers = blocks.stream()
				.filter(other -> other != block && other.from < block.from && other.to >= block.to)
				.sorted((a, b) -> Integer.compare(b.from, a.from)) // innermost first
				.toList();
			String prefix = outers.isEmpty() ? packageName : qualified(packageName, outers.get(0), blocks);
			String fqn = prefix.isEmpty() ? block.name : prefix + "." + block.name;
			List<String> enclosing = outers.stream().map(outer -> qualified(packageName, outer, blocks)).toList();

			Map<String, Integer> uses = Code.identifiers(own,
					name -> imports.single().containsKey(name) || Code.isPascalCase(name));
			uses.remove(block.name);
			block.extendsNames.forEach(uses::remove);
			block.implementsNames.forEach(uses::remove);

			types.add(new TypeInfo(fqn, block.name, packageName, block.kind, path.replace('\\', '/'),
					Code.lineOf(lineStarts, block.from), Code.lineOf(lineStarts, block.to),
					(int) FUNCTION.matcher(own).results().count(), block.extendsNames, block.implementsNames, uses,
					enclosing, imports));
		}
		return types;
	}

	private static String qualified(String packageName, Block block, List<Block> blocks) {
		List<Block> outers = blocks.stream()
			.filter(other -> other != block && other.from < block.from && other.to >= block.to)
			.sorted((a, b) -> Integer.compare(b.from, a.from))
			.toList();
		String prefix = outers.isEmpty() ? packageName : qualified(packageName, outers.get(0), blocks);
		return prefix.isEmpty() ? block.name : prefix + "." + block.name;
	}

	private record Block(String name, String kind, int from, int to, List<String> extendsNames,
			List<String> implementsNames) {
	}

	private static Block block(String code, Matcher matcher, String before) {
		String keyword = matcher.group(1);
		String name = matcher.group(2);
		String kind = switch (keyword) {
			case "interface" -> "interface";
			case "object" -> "class";
			default -> before.matches("(?s).*\\benum\\s+$") ? "enum"
					: before.matches("(?s).*\\bannotation\\s+$") ? "annotation"
							: before.matches("(?s).*\\bdata\\s+$") ? "record" : "class";
		};

		// The header runs up to the body, or to the end of the line when there is none; a supertype list may also
		// start on the next line
		int depth = 0;
		int end = matcher.end();
		int bodyStart = -1;
		for (int i = matcher.end(); i < code.length(); i++) {
			char c = code.charAt(i);
			if (c == '(' || c == '<' || c == '[') {
				depth++;
			}
			else if (c == ')' || c == '>' || c == ']') {
				depth--;
			}
			else if (depth <= 0 && c == '{') {
				bodyStart = i;
				break;
			}
			else if (depth <= 0 && c == '\n') {
				String rest = code.substring(i + 1).stripLeading();
				if (!rest.startsWith(":") && !rest.startsWith("where")) {
					break;
				}
			}
			end = i + 1;
		}
		String header = code.substring(matcher.end(), end);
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
			for (String part : Code.splitTopLevel(list)) {
				String supertype = Code.leadingName(Code.withoutGenerics(part.replaceAll("\\s+by\\s+.*$", "")));
				if (supertype == null) {
					continue;
				}
				boolean constructorCall = part.strip().matches("^[\\w.]+\\s*(<[^()]*>)?\\s*\\(.*");
				if (kind.equals("interface") || !constructorCall) {
					(kind.equals("interface") ? extendsNames : implementsNames).add(supertype);
				}
				else {
					extendsNames.add(supertype);
				}
			}
		}
		return new Block(name, kind, matcher.start(), to, extendsNames, implementsNames);
	}

	/** The ':' that starts the supertype list: not inside the constructor's parentheses or a generic list. */
	private static int topLevelColon(String header) {
		int depth = 0;
		for (int i = 0; i < header.length(); i++) {
			char c = header.charAt(i);
			if (c == '(' || c == '<' || c == '[') {
				depth++;
			}
			else if (c == ')' || c == '>' || c == ']') {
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
		Matcher matcher = IMPORT.matcher(code);
		while (matcher.find()) {
			String name = matcher.group(1);
			if (matcher.group(2) != null) {
				wildcards.add(name);
			}
			else {
				String local = matcher.group(3) != null ? matcher.group(3) : Code.lastSegment(name);
				single.put(local, name);
			}
		}
		return new Imports(single, wildcards);
	}

}
