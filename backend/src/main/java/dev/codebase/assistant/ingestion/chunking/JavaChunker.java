package dev.codebase.assistant.ingestion.chunking;

import java.util.ArrayList;
import java.util.List;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ParserConfiguration.LanguageLevel;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.stmt.BlockStmt;

/**
 * Uses the Java AST instead of fixed-size windows:
 * <ul>
 * <li>one "outline" chunk per class (fields, annotations, method signatures without bodies)</li>
 * <li>one chunk per method / constructor, including its Javadoc</li>
 * </ul>
 * This way a chunk never cuts a method in half, and questions like "what does X do?" match a whole method.
 */
public class JavaChunker implements Chunker {

	private final JavaParser parser = new JavaParser(
			new ParserConfiguration().setLanguageLevel(LanguageLevel.JAVA_21));

	@Override
	public boolean supports(String path, String content) {
		return path.endsWith(".java");
	}

	@Override
	public List<CodeChunk> chunk(String path, String content) {
		ParseResult<CompilationUnit> result = parser.parse(content);
		if (!result.isSuccessful() || result.getResult().isEmpty()) {
			return List.of();
		}
		String[] lines = Lines.split(content);
		List<CodeChunk> chunks = new ArrayList<>();

		for (TypeDeclaration<?> type : result.getResult().get().findAll(TypeDeclaration.class)) {
			String typeName = type.getFullyQualifiedName().orElse(type.getNameAsString());
			chunks.add(new CodeChunk(path, "java", typeName + " (outline)", beginLine(type), endLine(type),
					outline(type)));

			for (var member : type.getMembers()) {
				if (member instanceof CallableDeclaration<?> callable) {
					// Start at the Javadoc if there is one, so the description is part of the chunk
					int start = callable.getComment().map(JavaChunker::beginLine).orElse(beginLine(callable));
					int end = endLine(callable);
					chunks.add(new CodeChunk(path, "java", type.getNameAsString() + "#" + callable.getNameAsString(),
							start, end, Lines.slice(lines, start, end)));
				}
			}
		}
		return chunks;
	}

	/** The class without method bodies and nested types: a compact overview of its API. */
	private static String outline(TypeDeclaration<?> type) {
		TypeDeclaration<?> copy = type.clone();
		copy.getMembers().removeIf(member -> member instanceof TypeDeclaration<?>);
		copy.findAll(MethodDeclaration.class).forEach(MethodDeclaration::removeBody);
		copy.findAll(ConstructorDeclaration.class).forEach(constructor -> constructor.setBody(new BlockStmt()));
		return copy.toString();
	}

	private static int beginLine(Node node) {
		return node.getRange().map(range -> range.begin.line).orElse(1);
	}

	private static int endLine(Node node) {
		return node.getRange().map(range -> range.end.line).orElse(1);
	}

}
