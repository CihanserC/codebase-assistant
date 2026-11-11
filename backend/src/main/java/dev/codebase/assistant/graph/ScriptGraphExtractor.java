package dev.codebase.assistant.graph;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.codebase.assistant.graph.JavaGraphExtractor.Imports;
import dev.codebase.assistant.graph.JavaGraphExtractor.TypeInfo;

/**
 * TypeScript and JavaScript. Classes, interfaces and enums become nodes; a file without any of them (a React
 * component, a set of functions) becomes one "module" node, so such code is not missing from the graph.
 * <p>
 * Names follow the same dotted scheme as Java so that the rest of the graph code does not care about the language:
 * the package is the directory ("src.components"), a type is named after its module ("src.app.user.service.User"),
 * and a type that is named like its file is just the module ("src.components.Button"). Relative imports are
 * resolved against the importing file; {@link GraphBuilder} picks the one that exists in the repository.
 */
public class ScriptGraphExtractor implements GraphExtractor {

	private static final Set<String> EXTENSIONS = Set.of("ts", "tsx", "js", "jsx", "mjs", "cjs", "mts", "cts");

	/** Imports of these are assets, not code. */
	private static final Set<String> ASSET_EXTENSIONS = Set.of("css", "scss", "sass", "less", "svg", "png", "jpg",
			"jpeg", "gif", "webp", "json", "html", "md", "txt", "ico", "woff", "woff2", "mp3", "wav", "ogg", "glb",
			"gltf", "obj", "mtl", "fbx");

	private static final Pattern DECLARATION = Pattern
		.compile("(?<![\\w$.])(class|interface|enum)\\s+([A-Za-z_$][\\w$]*)");

	/** import ... from '...', and the re-exports of barrel files: export { A } from '...' and export * from '...' */
	private static final Pattern IMPORT = Pattern.compile("(?m)^[ \\t]*(?:import\\s+(?:type\\s+)?([^;'\"]*?)"
			+ "|export\\s+(?:type\\s+)?(\\*(?:\\s+as\\s+[\\w$]+)?|\\{[^}]*\\}))\\s*from\\s*['\"]([^'\"\\n]+)['\"]");

	private static final Pattern REQUIRE = Pattern.compile(
			"(?m)^[ \\t]*(?:const|let|var)\\s+(\\{[^}]*\\}|[\\w$]+)\\s*=\\s*require\\(\\s*['\"]([^'\"\\n]+)['\"]\\s*\\)");

	private static final Pattern METHOD = Pattern.compile("(?m)^[ \\t]*(?:(?:public|private|protected|static|async|"
			+ "abstract|override|readonly|get|set)\\s+)*(#?[A-Za-z_$][\\w$]*)\\s*(?:<[^<>()]*>)?\\s*\\([^)]*\\)\\s*"
			+ "(?::\\s*[^{;=]+)?\\{");

	private static final Pattern FUNCTION = Pattern.compile("(?m)\\bfunction\\s*\\*?\\s*[A-Za-z_$][\\w$]*"
			+ "|^[ \\t]*(?:export\\s+)?(?:const|let|var)\\s+[A-Za-z_$][\\w$]*\\s*(?::[^=\\n]+)?=\\s*(?:async\\s*)?"
			+ "(?:\\([^)]*\\)|[A-Za-z_$][\\w$]*)\\s*(?::[^=\\n]+)?=>");

	private static final Set<String> NOT_METHODS = Set.of("if", "for", "while", "switch", "catch", "function", "return",
			"else", "with");

	@Override
	public boolean supports(String path) {
		String lower = path.toLowerCase(Locale.ROOT);
		int dot = lower.lastIndexOf('.');
		return dot > 0 && EXTENSIONS.contains(lower.substring(dot + 1)) && !lower.endsWith(".d.ts")
				&& !Code.isAssetOrVendored(path);
	}

	@Override
	public List<TypeInfo> extract(String path, String content) {
		String normalized = path.replace('\\', '/');
		String code = Code.blankNoise(content, Code.Style.C_LIKE);
		if (code.isBlank()) {
			return List.of();
		}
		int[] lineStarts = Code.lineStarts(code);
		String module = Code.dottedPath(normalized);
		String base = Code.lastSegment(module);
		int slash = normalized.lastIndexOf('/');
		String packageName = slash < 0 ? "" : Code.dotted(normalized.substring(0, slash));
		Imports imports = imports(normalized, content);

		List<Declaration> declarations = declarations(code, lineStarts, module, base);
		if (declarations.isEmpty()) {
			return List.of(moduleNode(normalized, code, lineStarts, module, base, packageName, imports));
		}

		List<TypeInfo> types = new ArrayList<>();
		for (Declaration declaration : declarations) {
			List<int[]> nested = declarations.stream()
				.filter(other -> other != declaration && other.from > declaration.from && other.to <= declaration.to)
				.map(other -> new int[] { other.from, other.to })
				.toList();
			String own = Code.without(code, declaration.from, declaration.to, nested);

			List<String> enclosing = new ArrayList<>();
			declarations.stream()
				.filter(other -> other != declaration && other.from < declaration.from && other.to >= declaration.to)
				.sorted((a, b) -> Integer.compare(b.from, a.from)) // innermost first
				.forEach(other -> enclosing.add(other.fqn));
			enclosing.add(module);

			Map<String, Integer> uses = Code.identifiers(own,
					name -> imports.single().containsKey(name) || Code.isPascalCase(name));
			uses.remove(declaration.name);
			declaration.extendsNames.forEach(uses::remove);
			declaration.implementsNames.forEach(uses::remove);

			types.add(new TypeInfo(declaration.fqn, declaration.name, packageName, declaration.kind, normalized,
					Code.lineOf(lineStarts, declaration.from), Code.lineOf(lineStarts, declaration.to),
					count(METHOD, own, true), declaration.extendsNames, declaration.implementsNames, uses, enclosing,
					imports));
		}
		return types;
	}

	/** A file without types: one node, using what it imports. */
	private static TypeInfo moduleNode(String path, String code, int[] lineStarts, String module, String base,
			String packageName, Imports imports) {
		Map<String, Integer> uses = Code.identifiers(code, imports.single()::containsKey);
		return new TypeInfo(module, base, packageName, "module", path, 1, lineStarts.length, count(FUNCTION, code, false),
				List.of(), List.of(), uses, List.of(), imports);
	}

	private record Declaration(String fqn, String name, String kind, int from, int to, List<String> extendsNames,
			List<String> implementsNames) {
	}

	private static List<Declaration> declarations(String code, int[] lineStarts, String module, String base) {
		List<Declaration> found = new ArrayList<>();
		Matcher matcher = DECLARATION.matcher(code);
		while (matcher.find()) {
			String kind = matcher.group(1);
			String name = matcher.group(2);
			int open = code.indexOf('{', matcher.end());
			int semicolon = code.indexOf(';', matcher.end());
			boolean hasBody = open >= 0 && (semicolon < 0 || open < semicolon);
			int to = code.length();
			String header = "";
			if (hasBody) {
				int close = Code.matchingBrace(code, open);
				to = close < 0 ? code.length() : close + 1;
				header = Code.withoutGenerics(code.substring(matcher.end(), open)).replaceAll("\\s+", " ");
			}
			else {
				to = semicolon < 0 ? matcher.end() : semicolon + 1;
			}

			List<String> extendsNames = new ArrayList<>();
			List<String> implementsNames = new ArrayList<>();
			Matcher implementsClause = Pattern.compile("\\bimplements\\s+(.*)$").matcher(header);
			String beforeImplements = header;
			if (implementsClause.find()) {
				names(implementsClause.group(1), implementsNames);
				beforeImplements = header.substring(0, implementsClause.start());
			}
			Matcher extendsClause = Pattern.compile("\\bextends\\s+(.*)$").matcher(beforeImplements);
			if (extendsClause.find()) {
				names(extendsClause.group(1), extendsNames);
			}
			if (kind.equals("class") && extendsNames.size() > 1) {
				extendsNames.subList(1, extendsNames.size()).clear(); // a class has one superclass
			}

			String fqn = name.equals(base) ? module : module + "." + name;
			found.add(new Declaration(fqn, name, kind, matcher.start(), to, extendsNames, implementsNames));
		}
		return found;
	}

	private static void names(String list, List<String> into) {
		for (String part : Code.splitTopLevel(list)) {
			String name = Code.leadingName(part);
			if (name != null && !into.contains(name)) {
				into.add(name);
			}
		}
	}

	private static int count(Pattern pattern, String text, boolean methods) {
		int count = 0;
		Matcher matcher = pattern.matcher(text);
		while (matcher.find()) {
			if (!methods || !NOT_METHODS.contains(matcher.group(1))) {
				count++;
			}
		}
		return count;
	}

	/**
	 * Local name -> the dotted names the import may point to, separated by "|" (see {@link GraphBuilder#resolve}).
	 * For {@code import { A } from './x'} in src/app/y.ts these are src.app.x.A, src.app.x, src.app.x.index.A and
	 * src.app.x.index: the type A of x, the module x itself (a type named like its file, or a file of functions),
	 * and the same two for a folder with an index file.
	 */
	static Imports imports(String path, String content) {
		Map<String, String> single = new LinkedHashMap<>();
		Matcher matcher = IMPORT.matcher(content);
		while (matcher.find()) {
			bind(single, path, matcher.group(1) != null ? matcher.group(1) : matcher.group(2), matcher.group(3));
		}
		Matcher require = REQUIRE.matcher(content);
		while (require.find()) {
			bind(single, path, require.group(1), require.group(2));
		}
		return new Imports(single, List.of());
	}

	private static void bind(Map<String, String> single, String path, String clause, String specifier) {
		String module = moduleOf(path, specifier);
		if (module == null) {
			return;
		}
		String text = clause.strip();
		Map<String, String> bindings = new HashMap<>(); // local name -> exported name
		Matcher namespace = Pattern.compile("\\*\\s*as\\s+([\\w$]+)").matcher(text);
		if (namespace.find()) {
			single.put(namespace.group(1), alternatives(module, null));
			text = text.replace(namespace.group(), "");
		}
		int open = text.indexOf('{');
		int close = text.indexOf('}');
		if (open >= 0 && close > open) {
			for (String part : text.substring(open + 1, close).split(",")) {
				String[] words = part.strip().replaceFirst("^type\\s+", "").split("\\s+as\\s+");
				String exported = words[0].strip();
				String local = words.length > 1 ? words[1].strip() : exported;
				if (!exported.isEmpty() && !local.isEmpty()) {
					bindings.put(local, exported.equals("default") ? local : exported);
				}
			}
			text = text.substring(0, open) + " " + text.substring(close + 1);
		}
		String defaultImport = text.replace(",", " ").strip();
		if (defaultImport.matches("[\\w$]+")) {
			bindings.put(defaultImport, defaultImport);
		}
		bindings.forEach((local, exported) -> single.put(local, alternatives(module, exported)));
	}

	private static String alternatives(String module, String exported) {
		List<String> options = new ArrayList<>();
		if (exported != null) {
			options.add(module + "." + exported);
		}
		options.add(module);
		if (exported != null) {
			options.add(module + ".index." + exported);
		}
		options.add(module + ".index");
		return String.join("|", options);
	}

	/**
	 * The dotted module an import specifier points to, or null for assets and for packages from outside the repository
	 * that cannot be told apart from a folder of it ("react" yields "react", which matches nothing and is dropped).
	 */
	static String moduleOf(String importingPath, String specifier) {
		String spec = specifier.strip();
		int dot = spec.lastIndexOf('.');
		int slash = spec.lastIndexOf('/');
		if (dot > slash && dot > 0) {
			String extension = spec.substring(dot + 1).toLowerCase(Locale.ROOT);
			if (ASSET_EXTENSIONS.contains(extension)) {
				return null;
			}
			if (EXTENSIONS.contains(extension)) {
				spec = spec.substring(0, dot);
			}
		}
		List<String> segments = new ArrayList<>();
		if (spec.startsWith(".")) {
			int last = importingPath.lastIndexOf('/');
			if (last >= 0) {
				segments.addAll(List.of(importingPath.substring(0, last).split("/")));
			}
		}
		else if (spec.startsWith("@/") || spec.startsWith("~/")) {
			spec = "src/" + spec.substring(2); // the usual path alias for the source folder
		}
		else {
			spec = spec.replaceFirst("^@", "");
		}
		for (String part : spec.split("/")) {
			if (part.isEmpty() || part.equals(".")) {
				continue;
			}
			if (part.equals("..")) {
				if (!segments.isEmpty()) {
					segments.remove(segments.size() - 1);
				}
			}
			else {
				segments.add(part);
			}
		}
		return segments.isEmpty() ? null : Code.dotted(String.join("/", segments));
	}

}
