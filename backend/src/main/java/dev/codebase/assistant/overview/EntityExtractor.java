package dev.codebase.assistant.overview;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ParserConfiguration.LanguageLevel;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;
import dev.codebase.assistant.graph.Code;
import dev.codebase.assistant.overview.Overview.Entity;
import dev.codebase.assistant.overview.Overview.Field;
import dev.codebase.assistant.overview.Overview.Relation;

/**
 * Finds the data model: JPA entities (Java, through the AST), SQL CREATE TABLE statements, Django and SQLAlchemy
 * models, Prisma models, and the entity types of an Entity Framework DbContext.
 */
public class EntityExtractor {

	private static final Map<String, String> JPA_RELATIONS = Map.of("OneToMany", "one-to-many", "ManyToOne",
			"many-to-one", "OneToOne", "one-to-one", "ManyToMany", "many-to-many");

	private static final Pattern CREATE_TABLE = Pattern.compile(
			"(?i)CREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?[`\"\\[]?([\\w.]+)[`\"\\]]?\\s*\\(");

	private static final Pattern REFERENCES = Pattern.compile("(?i)REFERENCES\\s+[`\"\\[]?([\\w.]+)");

	private static final Pattern PY_CLASS = Pattern.compile("(?m)^class\\s+(\\w+)\\s*\\(([^)]*)\\)\\s*:");

	private static final Pattern DJANGO_FIELD = Pattern.compile("(?m)^\\s+(\\w+)\\s*=\\s*models\\.(\\w+)\\(([^\\n]*)");

	private static final Pattern SQLALCHEMY_FIELD = Pattern.compile(
			"(?m)^\\s+(\\w+)\\s*(?::\\s*[^=\\n]+)?=\\s*(?:db\\.)?(Column|mapped_column|relationship)\\(([^\\n]*)");

	private static final Pattern TABLENAME = Pattern.compile("__tablename__\\s*=\\s*['\"](\\w+)['\"]");

	private static final Pattern PRISMA_MODEL = Pattern.compile("(?m)^model\\s+(\\w+)\\s*\\{([^}]*)\\}");

	private static final Pattern PRISMA_FIELD = Pattern.compile("(?m)^\\s*(\\w+)\\s+(\\w+)(\\[\\])?(\\?)?([^\\n]*)");

	private static final Pattern DBSET = Pattern.compile("DbSet<(\\w+)>\\s+(\\w+)");

	private static final Pattern QUOTED_OR_NAME = Pattern.compile("^\\s*['\"]?([\\w.]+)['\"]?");

	private final JavaParser parser = new JavaParser(new ParserConfiguration().setLanguageLevel(LanguageLevel.JAVA_21));

	public List<Entity> extract(String path, String content) {
		String lower = path.toLowerCase(Locale.ROOT);
		if (lower.contains("/test/") || lower.contains("/tests/")) {
			return List.of();
		}
		if (lower.endsWith(".java") && (content.contains("@Entity") || content.contains("@MappedSuperclass"))) {
			return jpa(path, content);
		}
		if (lower.endsWith(".sql")) {
			return sql(path, content);
		}
		if (lower.endsWith(".py") && (content.contains("models.Model") || content.contains("Column(")
				|| content.contains("mapped_column("))) {
			return python(path, content);
		}
		if (lower.endsWith(".prisma")) {
			return prisma(path, content);
		}
		if (lower.endsWith(".cs") && content.contains("DbSet<")) {
			int[] lines = Code.lineStarts(content);
			return DBSET.matcher(content)
				.results()
				.map(m -> new Entity(m.group(1), m.group(2), "efcore", path, Code.lineOf(lines, m.start()), List.of(),
						List.of()))
				.toList();
		}
		return List.of();
	}

	private List<Entity> jpa(String path, String content) {
		ParseResult<CompilationUnit> result = parser.parse(content);
		if (result.getResult().isEmpty()) {
			return List.of();
		}
		List<Entity> entities = new ArrayList<>();
		for (ClassOrInterfaceDeclaration type : result.getResult().get().findAll(ClassOrInterfaceDeclaration.class)) {
			boolean entity = type.isAnnotationPresent("Entity");
			boolean mapped = type.isAnnotationPresent("MappedSuperclass");
			if (!entity && !mapped) {
				continue;
			}
			String table = type.getAnnotationByName("Table").flatMap(EntityExtractor::nameAttribute).orElse(null);
			List<Field> fields = new ArrayList<>();
			List<Relation> relations = new ArrayList<>();
			for (ClassOrInterfaceType extended : type.getExtendedTypes()) {
				relations.add(new Relation(null, extended.getNameAsString(), "extends"));
			}
			for (FieldDeclaration field : type.getFields()) {
				if (field.isStatic() || field.isAnnotationPresent("Transient")) {
					continue;
				}
				Optional<String> relation = field.getAnnotations()
					.stream()
					.map(AnnotationExpr::getNameAsString)
					.filter(JPA_RELATIONS::containsKey)
					.findFirst()
					.map(JPA_RELATIONS::get);
				for (VariableDeclarator variable : field.getVariables()) {
					fields.add(new Field(variable.getNameAsString(), variable.getType().asString()));
					relation.ifPresent(kind -> relations
						.add(new Relation(variable.getNameAsString(), elementType(variable.getType()), kind)));
				}
			}
			int line = type.getName().getRange().map(range -> range.begin.line).orElse(1);
			entities.add(new Entity(type.getNameAsString(), table, mapped ? "mapped-superclass" : "jpa", path, line,
					fields, relations));
		}
		return entities;
	}

	/** "Set<Pet>" -> "Pet", "Owner" -> "Owner". */
	private static String elementType(Type type) {
		if (type instanceof ClassOrInterfaceType classType && classType.getTypeArguments().isPresent()
				&& !classType.getTypeArguments().get().isEmpty()) {
			List<Type> arguments = classType.getTypeArguments().get();
			return arguments.get(arguments.size() - 1).asString();
		}
		return type.asString();
	}

	/** @Table(name = "owners") or @Table("owners"). */
	private static Optional<String> nameAttribute(AnnotationExpr annotation) {
		if (annotation instanceof SingleMemberAnnotationExpr single) {
			return Optional.of(single.getMemberValue().toString().replace("\"", ""));
		}
		if (annotation instanceof NormalAnnotationExpr normal) {
			return normal.getPairs()
				.stream()
				.filter(pair -> pair.getNameAsString().equals("name"))
				.map(MemberValuePair::getValue)
				.map(value -> value.toString().replace("\"", ""))
				.findFirst();
		}
		return Optional.empty();
	}

	private static List<Entity> sql(String path, String content) {
		String code = content.replaceAll("--[^\\n]*", "");
		int[] lines = Code.lineStarts(content);
		List<Entity> entities = new ArrayList<>();
		Matcher table = CREATE_TABLE.matcher(code);
		while (table.find()) {
			int open = table.end() - 1;
			int close = matchingParen(code, open);
			if (close < 0) {
				continue;
			}
			List<Field> fields = new ArrayList<>();
			List<Relation> relations = new ArrayList<>();
			for (String part : splitTopLevel(code.substring(open + 1, close))) {
				String definition = part.strip();
				String upper = definition.toUpperCase(Locale.ROOT);
				Matcher reference = REFERENCES.matcher(definition);
				if (upper.startsWith("CONSTRAINT") || upper.startsWith("PRIMARY") || upper.startsWith("FOREIGN")
						|| upper.startsWith("UNIQUE") || upper.startsWith("INDEX") || upper.startsWith("KEY")
						|| upper.startsWith("CHECK")) {
					if (reference.find()) {
						Matcher column = Pattern.compile("(?i)FOREIGN\\s+KEY\\s*\\(\\s*[`\"]?(\\w+)").matcher(definition);
						relations.add(new Relation(column.find() ? column.group(1) : null, reference.group(1),
								"foreign-key"));
					}
					continue;
				}
				String[] words = definition.split("\\s+", 3);
				if (words.length >= 2) {
					String name = words[0].replaceAll("[`\"\\[\\]]", "");
					fields.add(new Field(name, words[1].replaceAll(",$", "")));
					if (reference.find()) {
						relations.add(new Relation(name, reference.group(1), "foreign-key"));
					}
				}
			}
			entities.add(new Entity(table.group(1), table.group(1), "sql", path, Code.lineOf(lines, table.start()), fields,
					relations));
		}
		return entities;
	}

	private static List<Entity> python(String path, String content) {
		int[] lines = Code.lineStarts(content);
		List<Entity> entities = new ArrayList<>();
		Matcher type = PY_CLASS.matcher(content);
		List<int[]> bounds = new ArrayList<>();
		List<String[]> heads = new ArrayList<>();
		while (type.find()) {
			bounds.add(new int[] { type.start(), type.end() });
			heads.add(new String[] { type.group(1), type.group(2) });
		}
		for (int i = 0; i < bounds.size(); i++) {
			String bases = heads.get(i)[1];
			boolean django = bases.contains("models.Model");
			boolean alchemy = bases.matches(".*\\b(Base|db\\.Model|DeclarativeBase|SQLModel)\\b.*");
			if (!django && !alchemy) {
				continue;
			}
			int end = i + 1 < bounds.size() ? bounds.get(i + 1)[0] : content.length();
			String body = content.substring(bounds.get(i)[1], end);
			List<Field> fields = new ArrayList<>();
			List<Relation> relations = new ArrayList<>();
			Matcher field = (django ? DJANGO_FIELD : SQLALCHEMY_FIELD).matcher(body);
			while (field.find()) {
				String name = field.group(1);
				String kind = field.group(2);
				String args = field.group(3);
				if (django && (kind.equals("ForeignKey") || kind.equals("OneToOneField") || kind.equals("ManyToManyField"))) {
					relations.add(new Relation(name, target(args), switch (kind) {
						case "ForeignKey" -> "many-to-one";
						case "OneToOneField" -> "one-to-one";
						default -> "many-to-many";
					}));
				}
				else if (!django && kind.equals("relationship")) {
					relations.add(new Relation(name, target(args), "relationship"));
					continue;
				}
				else if (!django) {
					Matcher foreign = Pattern.compile("ForeignKey\\(\\s*['\"]([\\w]+)").matcher(args);
					if (foreign.find()) {
						relations.add(new Relation(name, foreign.group(1), "foreign-key"));
					}
				}
				fields.add(new Field(name, django ? kind : args.split("[,)]", 2)[0].strip()));
			}
			Matcher tablename = TABLENAME.matcher(body);
			entities.add(new Entity(heads.get(i)[0], tablename.find() ? tablename.group(1) : null,
					django ? "django" : "sqlalchemy", path, Code.lineOf(lines, bounds.get(i)[0]), fields, relations));
		}
		return entities;
	}

	private static String target(String args) {
		Matcher matcher = QUOTED_OR_NAME.matcher(args);
		return matcher.find() ? matcher.group(1) : "?";
	}

	private static List<Entity> prisma(String path, String content) {
		int[] lines = Code.lineStarts(content);
		List<Entity> entities = new ArrayList<>();
		Matcher model = PRISMA_MODEL.matcher(content);
		while (model.find()) {
			List<Field> fields = new ArrayList<>();
			List<Relation> relations = new ArrayList<>();
			Matcher field = PRISMA_FIELD.matcher(model.group(2));
			while (field.find()) {
				String name = field.group(1);
				String type = field.group(2);
				if (name.startsWith("@@")) {
					continue;
				}
				fields.add(new Field(name, type + (field.group(3) == null ? "" : "[]") + (field.group(4) == null ? "" : "?")));
				if (Character.isUpperCase(type.charAt(0)) && !List.of("String", "Int", "BigInt", "Float", "Decimal",
						"Boolean", "DateTime", "Json", "Bytes").contains(type)) {
					relations.add(new Relation(name, type, field.group(3) != null ? "one-to-many" : "many-to-one"));
				}
			}
			entities.add(new Entity(model.group(1), null, "prisma", path, Code.lineOf(lines, model.start()), fields,
					relations));
		}
		return entities;
	}

	private static int matchingParen(String text, int open) {
		int depth = 0;
		for (int i = open; i < text.length(); i++) {
			if (text.charAt(i) == '(') {
				depth++;
			}
			else if (text.charAt(i) == ')' && --depth == 0) {
				return i;
			}
		}
		return -1;
	}

	private static List<String> splitTopLevel(String list) {
		List<String> parts = new ArrayList<>();
		int depth = 0;
		int from = 0;
		for (int i = 0; i < list.length(); i++) {
			char c = list.charAt(i);
			if (c == '(') {
				depth++;
			}
			else if (c == ')') {
				depth--;
			}
			else if (c == ',' && depth == 0) {
				parts.add(list.substring(from, i));
				from = i + 1;
			}
		}
		parts.add(list.substring(from));
		return parts;
	}

}
