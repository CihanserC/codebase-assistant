package dev.codebase.assistant.graph;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ParserConfiguration.LanguageLevel;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.AnnotationDeclaration;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.type.ClassOrInterfaceType;

/**
 * Reads the type-level structure of one Java file: which types it declares, what they extend or implement, and
 * which other types they use. Names are kept as written in the source; {@link GraphBuilder} resolves them to fully
 * qualified names once every file of the repository is known.
 */
public class JavaGraphExtractor implements GraphExtractor {

	/** Imports of one file: simple name -> qualified name, plus the packages of wildcard imports. */
	public record Imports(Map<String, String> single, List<String> wildcards) {
	}

	/**
	 * One declared type with the raw names it refers to.
	 *
	 * @param uses raw type name -> how often it is referenced
	 */
	public record TypeInfo(String fqn, String name, String packageName, String kind, String path, int startLine,
			int endLine, int methodCount, List<String> extendsNames, List<String> implementsNames,
			Map<String, Integer> uses, List<String> enclosingFqns, Imports imports) {
	}

	private final JavaParser parser = new JavaParser(
			new ParserConfiguration().setLanguageLevel(LanguageLevel.JAVA_21));

	@Override
	public boolean supports(String path) {
		return path.endsWith(".java");
	}

	@Override
	public List<TypeInfo> extract(String path, String content) {
		ParseResult<CompilationUnit> result = parser.parse(content);
		if (!result.isSuccessful() || result.getResult().isEmpty()) {
			return List.of();
		}
		CompilationUnit unit = result.getResult().get();
		String packageName = unit.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
		Imports imports = imports(unit);

		List<TypeInfo> types = new ArrayList<>();
		for (TypeDeclaration<?> type : unit.findAll(TypeDeclaration.class)) {
			String fqn = type.getFullyQualifiedName().orElse(type.getNameAsString());
			List<String> extendsNames = new ArrayList<>();
			List<String> implementsNames = new ArrayList<>();
			if (type instanceof ClassOrInterfaceDeclaration declaration) {
				declaration.getExtendedTypes().forEach(t -> extendsNames.add(t.getNameWithScope()));
				declaration.getImplementedTypes().forEach(t -> implementsNames.add(t.getNameWithScope()));
			}
			else if (type instanceof EnumDeclaration declaration) {
				declaration.getImplementedTypes().forEach(t -> implementsNames.add(t.getNameWithScope()));
			}
			else if (type instanceof RecordDeclaration declaration) {
				declaration.getImplementedTypes().forEach(t -> implementsNames.add(t.getNameWithScope()));
			}

			types.add(new TypeInfo(fqn, type.getNameAsString(), packageName, kindOf(type), path, beginLine(type),
					endLine(type), (int) type.getMembers().stream().filter(m -> m instanceof CallableDeclaration).count(),
					extendsNames, implementsNames, uses(type, extendsNames, implementsNames), enclosingFqns(type),
					imports));
		}
		return types;
	}

	/** Type references inside this type, but not inside its nested types (those are separate nodes). */
	private static Map<String, Integer> uses(TypeDeclaration<?> type, List<String> extendsNames,
			List<String> implementsNames) {
		Set<String> inheritance = new LinkedHashSet<>(extendsNames);
		inheritance.addAll(implementsNames);
		Map<String, Integer> uses = new LinkedHashMap<>();

		for (ClassOrInterfaceType reference : type.findAll(ClassOrInterfaceType.class)) {
			if (ownerOf(reference) == type && !isInheritanceClause(reference, type)) {
				uses.merge(reference.getNameWithScope(), 1, Integer::sum);
			}
		}
		// Static calls such as OwnerValidator.check(...) refer to a type without mentioning it as a type
		for (MethodCallExpr call : type.findAll(MethodCallExpr.class)) {
			Optional<NameExpr> scope = call.getScope().filter(NameExpr.class::isInstance).map(NameExpr.class::cast);
			if (scope.isPresent() && ownerOf(call) == type) {
				String name = scope.get().getNameAsString();
				if (Character.isUpperCase(name.charAt(0))) {
					uses.merge(name, 1, Integer::sum);
				}
			}
		}
		inheritance.forEach(uses::remove);
		return uses;
	}

	private static boolean isInheritanceClause(ClassOrInterfaceType reference, TypeDeclaration<?> type) {
		// Only the top-level type in "extends X<Y>" is inheritance; the type argument Y is a normal use
		Node parent = reference.getParentNode().orElse(null);
		return parent == type;
	}

	private static TypeDeclaration<?> ownerOf(Node node) {
		return node.findAncestor(TypeDeclaration.class).orElse(null);
	}

	/** Fully qualified names of the types this one is nested in, innermost first. */
	private static List<String> enclosingFqns(TypeDeclaration<?> type) {
		List<String> result = new ArrayList<>();
		Node current = type.getParentNode().orElse(null);
		while (current != null) {
			if (current instanceof TypeDeclaration<?> outer) {
				outer.getFullyQualifiedName().ifPresent(result::add);
			}
			current = current.getParentNode().orElse(null);
		}
		return result;
	}

	private static Imports imports(CompilationUnit unit) {
		Map<String, String> single = new HashMap<>();
		List<String> wildcards = new ArrayList<>();
		for (ImportDeclaration declaration : unit.getImports()) {
			if (declaration.isStatic()) {
				continue;
			}
			String name = declaration.getNameAsString();
			if (declaration.isAsterisk()) {
				wildcards.add(name);
			}
			else {
				single.put(name.substring(name.lastIndexOf('.') + 1), name);
			}
		}
		return new Imports(single, wildcards);
	}

	private static String kindOf(TypeDeclaration<?> type) {
		if (type instanceof ClassOrInterfaceDeclaration declaration) {
			return declaration.isInterface() ? "interface" : "class";
		}
		if (type instanceof EnumDeclaration) {
			return "enum";
		}
		if (type instanceof RecordDeclaration) {
			return "record";
		}
		if (type instanceof AnnotationDeclaration) {
			return "annotation";
		}
		return "class";
	}

	private static int beginLine(Node node) {
		return node.getRange().map(range -> range.begin.line).orElse(1);
	}

	private static int endLine(Node node) {
		return node.getRange().map(range -> range.end.line).orElse(1);
	}

}
