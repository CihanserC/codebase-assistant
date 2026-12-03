package dev.codebase.assistant.graph;

import java.util.List;

import dev.codebase.assistant.graph.JavaGraphExtractor.TypeInfo;
import dev.codebase.assistant.syntax.TreeSitter;

/** Go, Rust, PHP, Ruby and Swift: their types come from their tree-sitter syntax trees (see {@link TreeSitter}). */
public class TreeSitterGraphExtractor implements GraphExtractor {

	@Override
	public boolean supports(String path) {
		return TreeSitter.supports(path);
	}

	@Override
	public List<TypeInfo> extract(String path, String content) {
		return TreeSitter.read(path, content).types();
	}

}
