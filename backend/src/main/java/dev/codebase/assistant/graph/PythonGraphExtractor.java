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
 * Python. Classes become nodes, named after their module ("shop.models.Owner"); a module without classes becomes
 * one "module" node, so scripts and function libraries are part of the graph too. Relative imports are resolved
 * against the package of the importing file. The indentation decides where a class ends.
 */
public class PythonGraphExtractor implements GraphExtractor {

	private static final Pattern CLASS = Pattern.compile("(?m)^([ \\t]*)class[ \\t]+([A-Za-z_]\\w*)[ \\t]*"
			+ "(?:\\(([^)]*)\\))?[ \\t]*:");

	private static final Pattern FROM_IMPORT = Pattern.compile(
			"(?m)^[ \\t]*from[ \\t]+(\\.*)([\\w.]*)[ \\t]+import[ \\t]+(?:\\(([^)]*)\\)|([^\\n]*))");

	private static final Pattern IMPORT = Pattern.compile("(?m)^[ \\t]*import[ \\t]+([^\\n]+)");

	private static final Pattern METHOD = Pattern.compile("(?m)^[ \\t]+(?:async[ \\t]+)?def[ \\t]");

	private static final Pattern FUNCTION = Pattern.compile("(?m)^(?:async[ \\t]+)?def[ \\t]");

	private static final Set<String> ENUM_BASES = Set.of("Enum", "IntEnum", "StrEnum", "Flag", "IntFlag");

	/** Bases that say nothing about the design of the code. */
	private static final Set<String> IGNORED_BASES = Set.of("object", "ABC", "Generic");

	@Override
	public boolean supports(String path) {
		return (path.endsWith(".py") || path.endsWith(".pyi")) && !Code.isAssetOrVendored(path);
	}

	@Override
	public List<TypeInfo> extract(String path, String content) {
		String normalized = path.replace('\\', '/');
		String code = Code.blankNoise(content, Code.Style.PYTHON);
		if (code.isBlank()) {
			return List.of();
		}
		String module = moduleOf(normalized);
		if (module.isEmpty()) {
			return List.of(); // the __init__.py at the root of the repository
		}
		boolean isPackageInit = normalized.endsWith("/__init__.py") || normalized.equals("__init__.py");
		String packageName = isPackageInit ? module : Code.parent(module);
		Imports imports = imports(content, packageName);

		String[] lines = code.split("\n", -1);
		List<ClassBlock> classes = classes(code, lines);
		if (classes.isEmpty()) {
			Map<String, Integer> uses = Code.identifiers(code, imports.single()::containsKey);
			int functions = (int) FUNCTION.matcher(code).results().count();
			return List.of(new TypeInfo(module, Code.lastSegment(module), packageName, "module", normalized, 1,
					lines.length, functions, List.of(), List.of(), uses, List.of(), imports));
		}

		List<TypeInfo> types = new ArrayList<>();
		for (ClassBlock block : classes) {
			// The text of the class itself, without the classes nested in it
			StringBuilder own = new StringBuilder();
			for (int line = block.startLine; line <= block.endLine; line++) {
				int current = line;
				boolean inNested = classes.stream()
					.anyMatch(other -> other != block && other.parent == block && current >= other.startLine
							&& current <= other.endLine);
				if (!inNested) {
					own.append(lines[line - 1]).append('\n');
				}
			}
			List<String> enclosing = new ArrayList<>();
			for (ClassBlock outer = block.parent; outer != null; outer = outer.parent) {
				enclosing.add(fqn(module, outer));
			}
			enclosing.add(module);

			Map<String, Integer> uses = Code.identifiers(own,
					name -> imports.single().containsKey(name) || Code.isPascalCase(name));
			uses.remove(block.name);
			block.bases.forEach(base -> uses.remove(base.split("\\.")[0])); // "models.Base" mentions "models"
			types.add(new TypeInfo(fqn(module, block), block.name, packageName, block.kind, normalized, block.startLine,
					block.endLine, (int) METHOD.matcher(own).results().count(), block.bases, List.of(), uses, enclosing,
					imports));
		}
		return types;
	}

	private static String fqn(String module, ClassBlock block) {
		return block.parent == null ? module + "." + block.name : fqn(module, block.parent) + "." + block.name;
	}

	private static final class ClassBlock {

		String name;

		int indent;

		int startLine;

		int endLine;

		String kind = "class";

		List<String> bases = new ArrayList<>();

		ClassBlock parent;

	}

	private static List<ClassBlock> classes(String code, String[] lines) {
		List<ClassBlock> blocks = new ArrayList<>();
		Matcher matcher = CLASS.matcher(code);
		int[] lineStarts = Code.lineStarts(code);
		while (matcher.find()) {
			ClassBlock block = new ClassBlock();
			block.name = matcher.group(2);
			block.indent = matcher.group(1).replace("\t", "    ").length();
			block.startLine = Code.lineOf(lineStarts, matcher.start(2));
			block.endLine = endOfBlock(lines, block.startLine, block.indent);
			String bases = matcher.group(3);
			if (bases != null) {
				for (String part : Code.splitTopLevel(bases)) {
					String base = Code.leadingName(Code.withoutBrackets(part));
					if (part.contains("=") || base == null) {
						continue; // metaclass=..., or something that is not a name
					}
					String simple = Code.lastSegment(base);
					if (ENUM_BASES.contains(simple)) {
						block.kind = "enum";
					}
					else if (simple.equals("Protocol")) {
						block.kind = "interface";
					}
					if (!IGNORED_BASES.contains(simple) && !simple.equals("Protocol")) {
						block.bases.add(base);
					}
				}
			}
			blocks.add(block);
		}
		for (ClassBlock block : blocks) {
			// The nearest class before this one that is still open and less indented
			for (int i = blocks.indexOf(block) - 1; i >= 0; i--) {
				ClassBlock other = blocks.get(i);
				if (other.indent < block.indent && other.endLine >= block.endLine) {
					block.parent = other;
					break;
				}
			}
		}
		return blocks;
	}

	/** The last line of the block: before the next non-blank line that is not indented deeper than the header. */
	private static int endOfBlock(String[] lines, int headerLine, int indent) {
		int last = headerLine;
		for (int line = headerLine + 1; line <= lines.length; line++) {
			String text = lines[line - 1];
			if (text.isBlank()) {
				continue;
			}
			int current = text.length() - text.stripLeading().length();
			if (current <= indent) {
				break;
			}
			last = line;
		}
		return last;
	}

	/** "shop/models.py" -> "shop.models"; "shop/__init__.py" -> "shop". */
	static String moduleOf(String path) {
		String dotted = Code.dottedPath(path);
		return dotted.equals("__init__") ? "" : dotted.replaceAll("\\.__init__$", "");
	}

	/**
	 * Local name -> the dotted names it may point to, separated by "|" (see {@link GraphBuilder#resolve}):
	 * {@code from shop.models import Owner} gives shop.models.Owner (a class of that module, or a module of that
	 * package) and shop.models (a module, or a class of the package itself).
	 */
	static Imports imports(String content, String packageName) {
		Map<String, String> single = new LinkedHashMap<>();
		Matcher from = FROM_IMPORT.matcher(content);
		while (from.find()) {
			String module = absolute(from.group(1).length(), from.group(2), packageName);
			String names = from.group(3) != null ? from.group(3) : from.group(4);
			for (String part : names.replaceAll("#.*", "").split(",")) {
				String[] words = part.strip().split("\\s+as\\s+");
				String imported = words[0].strip();
				String local = words.length > 1 ? words[1].strip() : imported;
				if (imported.matches("[A-Za-z_]\\w*") && local.matches("[A-Za-z_]\\w*")) {
					single.put(local, module.isEmpty() ? imported : module + "." + imported + "|" + module);
				}
			}
		}
		Matcher plain = IMPORT.matcher(content);
		while (plain.find()) {
			for (String part : plain.group(1).replaceAll("#.*", "").split(",")) {
				String[] words = part.strip().split("\\s+as\\s+");
				if (words.length == 2 && words[0].matches("[\\w.]+") && words[1].strip().matches("[A-Za-z_]\\w*")) {
					single.put(words[1].strip(), words[0]); // import shop.models as models
				}
			}
		}
		return new Imports(single, List.of());
	}

	/** {@code from ..util import x} in package a.b.c: the leading dots climb out of the package. */
	private static String absolute(int dots, String module, String packageName) {
		if (dots == 0) {
			return module;
		}
		List<String> base = new ArrayList<>(packageName.isEmpty() ? List.of() : List.of(packageName.split("\\.")));
		for (int i = 1; i < dots && !base.isEmpty(); i++) {
			base.remove(base.size() - 1);
		}
		String prefix = String.join(".", base);
		return prefix.isEmpty() ? module : module.isEmpty() ? prefix : prefix + "." + module;
	}

}
