package dev.codebase.assistant.ingestion;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dev.codebase.assistant.calls.TextCallExtractor;
import dev.codebase.assistant.graph.CallGraphBuilder;
import dev.codebase.assistant.graph.CallGraphBuilder.CallGraph;
import dev.codebase.assistant.graph.GraphBuilder;
import dev.codebase.assistant.graph.GraphBuilder.Graph;
import dev.codebase.assistant.graph.GraphExtractors;
import dev.codebase.assistant.graph.JavaCallExtractor;
import dev.codebase.assistant.graph.JavaGraphExtractor.TypeInfo;
import dev.codebase.assistant.syntax.TreeSitter;

/**
 * The code graph and the call graph of a set of files held in memory, built the way indexing builds them but without
 * storing anything: for a commit read from the Git history (a branch to compare, the code whose history is read).
 */
public record CodeModel(Graph graph, CallGraph calls) {

	public static CodeModel of(Map<String, String> files) {
		GraphExtractors extractors = new GraphExtractors();
		GraphBuilder types = new GraphBuilder();
		Map<String, List<TypeInfo>> typesByPath = new HashMap<>();
		files.forEach((path, content) -> {
			if (extractors.supports(path)) {
				List<TypeInfo> fileTypes = extractors.extract(path, content);
				typesByPath.put(path, fileTypes);
				types.add(fileTypes);
			}
		});
		Graph graph = types.build();
		JavaCallExtractor javaCalls = new JavaCallExtractor();
		TextCallExtractor textCalls = new TextCallExtractor();
		CallGraphBuilder calls = new CallGraphBuilder(types);
		files.forEach((path, content) -> {
			try {
				if (path.endsWith(".java")) {
					calls.add(javaCalls.extract(path, content), content);
				}
				else if (textCalls.supports(path)) {
					calls.add(textCalls.extract(path, content, typesByPath.getOrDefault(path, List.of())), content);
				}
				else if (TreeSitter.supports(path)) {
					calls.add(TreeSitter.read(path, content).calls(), content);
				}
			}
			catch (RuntimeException ex) {
				// One odd file must not take the call graph of the whole commit down
			}
		});
		return new CodeModel(graph, calls.build());
	}

}
