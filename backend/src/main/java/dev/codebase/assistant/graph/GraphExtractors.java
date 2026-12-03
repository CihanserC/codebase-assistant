package dev.codebase.assistant.graph;

import java.util.List;

import dev.codebase.assistant.graph.JavaGraphExtractor.TypeInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The extractors of all supported languages; a file goes to the first one that supports it. */
public class GraphExtractors {

	private static final Logger log = LoggerFactory.getLogger(GraphExtractors.class);

	private final List<GraphExtractor> extractors = List.of(new JavaGraphExtractor(), new ScriptGraphExtractor(),
			new PythonGraphExtractor(), new KotlinGraphExtractor(), new CSharpGraphExtractor(),
			new TreeSitterGraphExtractor());

	public boolean supports(String path) {
		return extractors.stream().anyMatch(extractor -> extractor.supports(path));
	}

	/** A line this long was not written by a person: minified or generated code, such as a bundled WASM loader. */
	static final int GENERATED_LINE_LENGTH = 2000;

	/** The types of a file; empty for an unsupported language, or for a file that could not be read. */
	public List<TypeInfo> extract(String path, String content) {
		if (looksGenerated(content)) {
			return List.of();
		}
		for (GraphExtractor extractor : extractors) {
			if (extractor.supports(path)) {
				try {
					return extractor.extract(path, content);
				}
				catch (RuntimeException ex) {
					// One odd file must not take the graph of the whole repository down
					log.debug("Could not read {} for the code graph: {}", path, ex.toString());
					return List.of();
				}
			}
		}
		return List.of();
	}

	public static boolean looksGenerated(String content) {
		int lineStart = 0;
		for (int i = 0; i <= content.length(); i++) {
			if (i == content.length() || content.charAt(i) == '\n') {
				if (i - lineStart > GENERATED_LINE_LENGTH) {
					return true;
				}
				lineStart = i + 1;
			}
		}
		return false;
	}

}
