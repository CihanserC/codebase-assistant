package dev.codebase.assistant.graph;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ParserConfiguration.LanguageLevel;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.CastExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.SuperExpr;
import com.github.javaparser.ast.expr.ThisExpr;
import com.github.javaparser.ast.expr.TypeExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt;
import com.github.javaparser.ast.type.Type;

/**
 * Reads the methods of one Java file and the calls in their bodies, with what each call is made on, as far as the
 * file tells: a field, parameter or local variable of a known type, a type (static calls, {@code new}), this or
 * super, or the result of another call. {@link CallGraphBuilder} resolves these to methods once every file is read.
 */
public class JavaCallExtractor {

	/** What a call is made on, before type names are resolved. */
	public sealed interface Receiver {
	}

	/** No receiver, or {@code this}: the calling type (or a type it is nested in). */
	public record Self() implements Receiver {
	}

	public record Super() implements Receiver {
	}

	/** A type written in the source: of a variable, a static call, a {@code new}. */
	public record TypeName(String raw) implements Receiver {
	}

	/** A plain name that is no parameter, local variable or field of the type: an inherited field, or a type. */
	public record Name(String name) implements Receiver {
	}

	/** The value another call returns: {@code owners.findById(id).orElseThrow()}. */
	public record Result(RawCall call) implements Receiver {
	}

	public record Unknown() implements Receiver {
	}

	/** @param arguments -1 for a method reference, which matches any number */
	public record RawCall(Receiver receiver, String name, int arguments, int line) {
	}

	/** {@link #CONSTRUCTOR} as the name for a constructor; returnType is null for constructors and void. */
	public record MethodInfo(String typeFqn, String name, List<String> parameterTypes, String returnType,
			boolean isStatic, String path, int startLine, int endLine, List<RawCall> calls) {
	}

	public record FieldInfo(String typeFqn, String name, String rawType) {
	}

	public record FileCalls(List<MethodInfo> methods, List<FieldInfo> fields) {
	}

	public static final String CONSTRUCTOR = "<init>";

	private final JavaParser parser = new JavaParser(
			new ParserConfiguration().setLanguageLevel(LanguageLevel.JAVA_21));

	public FileCalls extract(String path, String content) {
		ParseResult<CompilationUnit> result = parser.parse(content);
		if (!result.isSuccessful() || result.getResult().isEmpty()) {
			return new FileCalls(List.of(), List.of());
		}
		CompilationUnit unit = result.getResult().get();
		List<MethodInfo> methods = new ArrayList<>();
		List<FieldInfo> fields = new ArrayList<>();
		for (TypeDeclaration<?> type : unit.findAll(TypeDeclaration.class)) {
			String fqn = type.getFullyQualifiedName().orElse(type.getNameAsString());
			for (FieldDeclaration field : type.getFields()) {
				for (VariableDeclarator variable : field.getVariables()) {
					String raw = rawType(variable.getType());
					if (raw != null) {
						fields.add(new FieldInfo(fqn, variable.getNameAsString(), raw));
					}
				}
			}
			if (type instanceof RecordDeclaration record) {
				for (Parameter component : record.getParameters()) {
					String raw = rawType(component.getType());
					if (raw != null) {
						fields.add(new FieldInfo(fqn, component.getNameAsString(), raw));
					}
				}
			}
			for (CallableDeclaration<?> callable : type.getMembers()
				.stream()
				.filter(CallableDeclaration.class::isInstance)
				.map(member -> (CallableDeclaration<?>) member)
				.toList()) {
				methods.add(method(fqn, path, callable, fieldTypes(type)));
			}
		}
		return new FileCalls(methods, fields);
	}

	/** The fields of a type and of the types it is nested in, nearest first. */
	private static Map<String, Receiver> fieldTypes(TypeDeclaration<?> type) {
		Map<String, Receiver> fields = new HashMap<>();
		Node current = type;
		while (current != null) {
			if (current instanceof TypeDeclaration<?> declaration) {
				for (FieldDeclaration field : declaration.getFields()) {
					for (VariableDeclarator variable : field.getVariables()) {
						String raw = rawType(variable.getType());
						if (raw != null) {
							fields.putIfAbsent(variable.getNameAsString(), new TypeName(raw));
						}
					}
				}
				if (declaration instanceof RecordDeclaration record) {
					for (Parameter component : record.getParameters()) {
						String raw = rawType(component.getType());
						if (raw != null) {
							fields.putIfAbsent(component.getNameAsString(), new TypeName(raw));
						}
					}
				}
			}
			current = current.getParentNode().orElse(null);
		}
		return fields;
	}

	private MethodInfo method(String typeFqn, String path, CallableDeclaration<?> callable,
			Map<String, Receiver> fields) {
		Map<String, Receiver> variables = new HashMap<>(fields);
		List<String> parameterTypes = new ArrayList<>();
		for (Parameter parameter : callable.getParameters()) {
			String raw = rawType(parameter.getType());
			parameterTypes.add(simpleName(parameter.getType()));
			variables.put(parameter.getNameAsString(), raw == null ? new Unknown() : new TypeName(raw));
		}
		// Local variables of the whole body, which hide fields of the same name; a name declared twice in separate
		// blocks keeps its last type
		for (VariableDeclarationExpr declaration : callable.findAll(VariableDeclarationExpr.class)) {
			for (VariableDeclarator variable : declaration.getVariables()) {
				Receiver type;
				if (variable.getType().isVarType()) {
					type = variable.getInitializer().map(init -> receiver(init, variables)).orElse(new Unknown());
				}
				else {
					String raw = rawType(variable.getType());
					type = raw == null ? new Unknown() : new TypeName(raw);
				}
				variables.put(variable.getNameAsString(), type);
			}
		}

		List<RawCall> calls = new ArrayList<>();
		for (Node node : callable.findAll(Node.class)) {
			RawCall call = switch (node) {
				case MethodCallExpr expr -> call(expr, variables);
				case ObjectCreationExpr expr -> new RawCall(new TypeName(expr.getType().getNameWithScope()), CONSTRUCTOR,
						expr.getArguments().size(), line(expr));
				case MethodReferenceExpr expr -> new RawCall(reference(expr.getScope(), variables),
						expr.getIdentifier().equals("new") ? CONSTRUCTOR : expr.getIdentifier(), -1, line(expr));
				case ExplicitConstructorInvocationStmt stmt -> new RawCall(stmt.isThis() ? new Self() : new Super(),
						CONSTRUCTOR, stmt.getArguments().size(), line(stmt));
				default -> null;
			};
			if (call != null) {
				calls.add(call);
			}
		}

		boolean constructor = callable instanceof ConstructorDeclaration;
		String returnType = callable instanceof MethodDeclaration method ? rawType(method.getType()) : null;
		return new MethodInfo(typeFqn, constructor ? CONSTRUCTOR : callable.getNameAsString(), parameterTypes,
				returnType, callable.isStatic(), path, line(callable),
				callable.getRange().map(range -> range.end.line).orElse(line(callable)), calls);
	}

	private RawCall call(MethodCallExpr expr, Map<String, Receiver> variables) {
		Receiver receiver = expr.getScope().map(scope -> receiver(scope, variables)).orElse(new Self());
		return new RawCall(receiver, expr.getNameAsString(), expr.getArguments().size(), line(expr));
	}

	private Receiver reference(Expression scope, Map<String, Receiver> variables) {
		if (scope instanceof TypeExpr type) {
			String raw = rawType(type.getType());
			return raw == null ? new Unknown() : new TypeName(raw);
		}
		return receiver(scope, variables);
	}

	/** What an expression is, as a receiver. */
	Receiver receiver(Expression expression, Map<String, Receiver> variables) {
		return switch (expression) {
			case ThisExpr self -> self.getTypeName().<Receiver>map(name -> new TypeName(name.asString())).orElse(new Self());
			case SuperExpr ignored -> new Super();
			case NameExpr name -> variables.getOrDefault(name.getNameAsString(), new Name(name.getNameAsString()));
			case FieldAccessExpr access -> fieldAccess(access, variables);
			case MethodCallExpr call -> new Result(call(call, variables));
			case ObjectCreationExpr creation -> new TypeName(creation.getType().getNameWithScope());
			case EnclosedExpr enclosed -> receiver(enclosed.getInner(), variables);
			case CastExpr cast -> {
				String raw = rawType(cast.getType());
				yield raw == null ? new Unknown() : new TypeName(raw);
			}
			default -> new Unknown();
		};
	}

	/** this.owners, or a qualified type name such as Owner.Kind or org.shop.Owner. */
	private Receiver fieldAccess(FieldAccessExpr access, Map<String, Receiver> variables) {
		if (access.getScope() instanceof ThisExpr) {
			return variables.getOrDefault(access.getNameAsString(), new Name(access.getNameAsString()));
		}
		String text = access.toString();
		if (text.matches("[\\w.]+") && Character.isUpperCase(access.getNameAsString().charAt(0))) {
			return new TypeName(text);
		}
		return new Unknown();
	}

	/** "List<Owner>" -> "List", "Owner[]" -> "Owner", "Map.Entry" stays; null for primitives and void. */
	static String rawType(Type type) {
		Type element = type.getElementType();
		if (element.isClassOrInterfaceType()) {
			return element.asClassOrInterfaceType().getNameWithScope();
		}
		return null;
	}

	/** The type as a signature shows it: "Owner", "int", "List", "String[]". */
	private static String simpleName(Type type) {
		if (type.isClassOrInterfaceType()) {
			return type.asClassOrInterfaceType().getNameAsString();
		}
		if (type.isArrayType()) {
			return simpleName(type.asArrayType().getComponentType()) + "[]";
		}
		return type.asString();
	}

	private static int line(Node node) {
		return node.getRange().map(range -> range.begin.line).orElse(1);
	}

}
