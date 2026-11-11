package dev.codebase.assistant.graph;

import java.util.List;

import dev.codebase.assistant.graph.JavaGraphExtractor.TypeInfo;

/**
 * Reads the type-level structure of the source files of one language: which types (or, for languages and files
 * without classes, which modules) they declare, and which other names they refer to. {@link GraphBuilder} then
 * resolves those names to the types of the whole repository.
 */
public interface GraphExtractor {

	/** Whether this extractor reads the file; decided by the path only. */
	boolean supports(String path);

	/** The types declared in a file. Never throws for source it cannot read: it returns what it found. */
	List<TypeInfo> extract(String path, String content);

}
