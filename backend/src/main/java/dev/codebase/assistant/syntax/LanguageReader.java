package dev.codebase.assistant.syntax;

import org.treesitter.TSLanguage;

/** Reads the files of one language from their tree-sitter syntax tree. */
interface LanguageReader {

	/** Chunk and graph label of the language: "go", "rust". */
	String label();

	/** Decided by the path only. */
	boolean supports(String path);

	TSLanguage grammar();

	/** Never throws for source it cannot read: it returns what it found. */
	Reading read(String path, Ast root);

}
