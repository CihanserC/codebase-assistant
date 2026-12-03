package dev.codebase.assistant.syntax;

import java.util.List;

import dev.codebase.assistant.graph.JavaCallExtractor.FileCalls;
import dev.codebase.assistant.graph.JavaGraphExtractor.TypeInfo;

/**
 * What a tree-sitter reader finds in one file: the types for the code graph, the methods with their calls for the
 * call graph, and the declarations for chunking.
 *
 * @param blocks the top-level declarations in source order (types, with their members, and functions)
 */
public record Reading(List<TypeInfo> types, FileCalls calls, List<Block> blocks) {

	/** A member of a type, as a chunk of its own. */
	public record Member(String name, int startLine, int endLine) {
	}

	/**
	 * A declaration that is chunked: a type, or a function.
	 *
	 * @param name "OwnerService", or "OwnerService.Register" for a Go method
	 */
	public record Block(String name, int startLine, int endLine, List<Member> members) {
	}

	public static final Reading EMPTY = new Reading(List.of(), new FileCalls(List.of(), List.of()), List.of());

}
