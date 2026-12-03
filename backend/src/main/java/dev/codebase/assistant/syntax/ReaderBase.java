package dev.codebase.assistant.syntax;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import dev.codebase.assistant.graph.JavaCallExtractor.Receiver;
import dev.codebase.assistant.graph.JavaCallExtractor.RawCall;
import dev.codebase.assistant.graph.JavaCallExtractor.Result;
import dev.codebase.assistant.graph.JavaCallExtractor.TypeName;
import dev.codebase.assistant.graph.JavaGraphExtractor.Imports;
import dev.codebase.assistant.graph.JavaGraphExtractor.TypeInfo;

/** What the language readers share: how a type and a scope of variables are put together. */
abstract class ReaderBase implements LanguageReader {

	static final Imports NO_IMPORTS = new Imports(Map.of(), List.of());

	/** A name that a type or an identifier can have: letters, digits, underscores and dots after normalizing. */
	private static final Pattern SIMPLE_TYPE = Pattern.compile("[A-Za-z_][\\w.]*");

	/** The variables a method knows the type of, by name: parameters, typed locals and locals built by a call. */
	static final class Scope {

		final Map<String, Receiver> variables = new HashMap<>();

		/** The name that stands for the instance itself ("s" in a Go receiver); null where it is a keyword. */
		String selfName;

		void bind(String name, String rawType) {
			if (name != null && rawType != null && !name.equals("_")) {
				variables.put(name, new TypeName(rawType));
			}
		}

		void bindResult(String name, RawCall call) {
			if (name != null && call != null && !name.equals("_")) {
				variables.put(name, new Result(call));
			}
		}

	}

	/** The count of each name, in the order they were first seen; names equal to one of the excluded are left out. */
	static Map<String, Integer> count(Collection<String> names, Set<String> excluded) {
		Map<String, Integer> counts = new LinkedHashMap<>();
		for (String name : names) {
			if (name != null && !name.isBlank() && !excluded.contains(name)) {
				counts.merge(name, 1, Integer::sum);
			}
		}
		return counts;
	}

	static TypeInfo type(String fqn, String name, String packageName, String kind, String path, Ast node,
			int methodCount, List<String> extendsNames, List<String> implementsNames, Map<String, Integer> uses,
			List<String> enclosing, Imports imports) {
		return new TypeInfo(fqn, name, packageName, kind, path, node.startLine(), node.endLine(), methodCount,
				extendsNames, implementsNames, uses, enclosing, imports);
	}

	/**
	 * A type written in the source as something a variable can be of: a plain or dotted name, once pointers, references
	 * and generic arguments are taken off. Null for anything else (a slice, a map, a function type, a tuple).
	 */
	static String simpleType(String text) {
		if (text == null) {
			return null;
		}
		String name = text.strip()
			.replaceFirst("^(?:[*&]+|mut\\s+|dyn\\s+|impl\\s+|\\?)+", "")
			.replace("::", ".")
			.replace("\\", ".")
			.replaceFirst("^\\.", "");
		int generic = name.indexOf('<');
		if (generic > 0) {
			name = name.substring(0, generic);
		}
		int bracket = name.indexOf('[');
		if (bracket > 0 && !name.startsWith("[")) {
			name = name.substring(0, bracket);
		}
		return SIMPLE_TYPE.matcher(name).matches() ? name : null;
	}

	/** "a.b.C" -> "C" */
	static String last(String dotted) {
		return dotted.substring(dotted.lastIndexOf('.') + 1);
	}

	/** The names an import path may be known by in the repository: every tail of it, longest first. */
	static String tails(List<String> segments, int minimum) {
		List<String> tails = new ArrayList<>();
		for (int from = 0; from <= segments.size() - minimum; from++) {
			tails.add(String.join(".", segments.subList(from, segments.size())));
		}
		return String.join("|", tails);
	}

	/** The number of arguments of a call; -1 for languages where defaults and optional parameters are common. */
	static int arguments(Ast list, boolean exact) {
		return !exact || list == null ? -1 : (int) list.named().stream().filter(a -> !a.type().contains("comment")).count();
	}

}
