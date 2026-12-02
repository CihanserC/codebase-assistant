package dev.codebase.assistant.overview;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.codebase.assistant.overview.Overview.BuildFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads build and dependency files (pom.xml, build.gradle, package.json, requirements.txt, pyproject.toml, *.csproj,
 * go.mod, Cargo.toml) and names the well-known frameworks among their dependencies. Container images in a Compose
 * file are reported as infrastructure.
 */
public class StackDetector {

	/** A dependency name (or the start of one) and the framework it stands for, by ecosystem. */
	private static final Map<String, String> JVM = known("spring-boot-starter-webflux", "Spring WebFlux",
			"spring-boot-starter-web", "Spring MVC", "spring-boot-starter-data-jpa", "Spring Data JPA",
			"spring-boot-starter-security", "Spring Security", "spring-boot-starter-thymeleaf", "Thymeleaf",
			"spring-boot", "Spring Boot", "org.springframework.boot", "Spring Boot", "spring-ai", "Spring AI", "spring-kafka", "Kafka", "hibernate", "Hibernate",
			"quarkus", "Quarkus", "micronaut", "Micronaut", "ktor", "Ktor", "junit-jupiter", "JUnit 5", "junit", "JUnit",
			"mockito", "Mockito", "testcontainers", "Testcontainers", "postgresql", "PostgreSQL", "mysql", "MySQL",
			"h2", "H2", "flyway", "Flyway", "liquibase", "Liquibase", "lombok", "Lombok", "jackson", "Jackson",
			"org.eclipse.jgit", "JGit", "javaparser", "JavaParser", "micrometer", "Micrometer");

	private static final Map<String, String> NPM = known("next", "Next.js", "react-native", "React Native", "react",
			"React", "nuxt", "Nuxt", "vue", "Vue", "@angular/core", "Angular", "svelte", "Svelte", "@nestjs/core",
			"NestJS", "express", "Express", "fastify", "Fastify", "koa", "Koa", "vite", "Vite", "webpack", "webpack",
			"typescript", "TypeScript", "jest", "Jest", "vitest", "Vitest", "@playwright/test", "Playwright", "cypress",
			"Cypress", "@prisma/client", "Prisma", "prisma", "Prisma", "typeorm", "TypeORM", "sequelize", "Sequelize",
			"mongoose", "Mongoose", "tailwindcss", "Tailwind CSS", "@reduxjs/toolkit", "Redux", "redux", "Redux",
			"three", "Three.js", "electron", "Electron", "socket.io", "Socket.IO", "graphql", "GraphQL",
			"cytoscape", "Cytoscape.js");

	private static final Map<String, String> PYTHON = known("django", "Django", "flask", "Flask", "fastapi", "FastAPI",
			"sqlalchemy", "SQLAlchemy", "pydantic", "Pydantic", "pytest", "pytest", "celery", "Celery", "pandas",
			"pandas", "numpy", "NumPy", "torch", "PyTorch", "tensorflow", "TensorFlow", "scikit-learn", "scikit-learn",
			"langchain", "LangChain", "openai", "OpenAI SDK", "anthropic", "Anthropic SDK", "streamlit", "Streamlit");

	private static final Map<String, String> DOTNET = known("Microsoft.AspNetCore", "ASP.NET Core",
			"Microsoft.EntityFrameworkCore", "Entity Framework Core", "xunit", "xUnit", "NUnit", "NUnit", "Moq", "Moq",
			"MediatR", "MediatR", "AutoMapper", "AutoMapper", "Serilog", "Serilog", "Dapper", "Dapper");

	private static final Map<String, String> GO = known("github.com/gin-gonic/gin", "Gin", "github.com/labstack/echo",
			"Echo", "github.com/gofiber/fiber", "Fiber", "gorm.io/gorm", "GORM", "github.com/spf13/cobra", "Cobra");

	private static final Map<String, String> CARGO = known("actix-web", "Actix Web", "axum", "Axum", "tokio", "Tokio",
			"serde", "Serde", "diesel", "Diesel", "sqlx", "SQLx", "clap", "clap");

	private static final Map<String, String> IMAGES = known("postgres", "PostgreSQL", "pgvector", "PostgreSQL (pgvector)",
			"mysql", "MySQL", "mariadb", "MariaDB", "mongo", "MongoDB", "redis", "Redis", "rabbitmq", "RabbitMQ",
			"kafka", "Kafka", "elasticsearch", "Elasticsearch", "ollama", "Ollama", "nginx", "nginx", "minio", "MinIO",
			"keycloak", "Keycloak", "prom/prometheus", "Prometheus", "grafana", "Grafana");

	private static final Pattern POM_DEPENDENCY = Pattern.compile("<(?:dependency|parent|plugin)>(.*?)</(?:dependency|parent|plugin)>",
			Pattern.DOTALL);

	private static final Pattern ARTIFACT = Pattern.compile("<artifactId>\\s*([^<\\s]+)\\s*</artifactId>");

	private static final Pattern GRADLE_DEPENDENCY = Pattern.compile("\\b(?:implementation|api|compileOnly|runtimeOnly|"
			+ "testImplementation|testRuntimeOnly|kapt|ksp|annotationProcessor|developmentOnly)\\s*\\(?\\s*[\"']"
			+ "([^\"':]+):([^\"':]+)");

	private static final Pattern GRADLE_PLUGIN = Pattern.compile("\\bid\\s*\\(?\\s*[\"']([^\"']+)[\"']");

	private static final Pattern CSPROJ_PACKAGE = Pattern.compile("<PackageReference\\s+Include=\"([^\"]+)\"");

	private static final Pattern GO_REQUIRE = Pattern.compile("(?m)^\\s*(?:require\\s+)?([a-z0-9.-]+\\.[a-z]+/[^\\s]+)\\s+v");

	private static final Pattern TOML_SECTION = Pattern.compile("(?m)^\\s*\\[([^\\]]+)\\]\\s*$");

	private static final Pattern TOML_KEY = Pattern.compile("(?m)^\\s*([A-Za-z0-9_.-]+)\\s*=");

	private static final Pattern QUOTED = Pattern.compile("[\"']([A-Za-z0-9_.\\-\\[\\]]+)");

	private static final Pattern COMPOSE_IMAGE = Pattern.compile("(?m)^\\s*image:\\s*[\"']?([^\\s\"':]+)");

	private final JsonMapper json = JsonMapper.builder().build();

	private final List<BuildFile> buildFiles = new ArrayList<>();

	private final Set<String> infrastructure = new LinkedHashSet<>();

	/** Whether the file is one this detector reads; decided by the name only. */
	public static boolean reads(String path) {
		String name = fileName(path);
		return name.equals("pom.xml") || name.equals("build.gradle") || name.equals("build.gradle.kts")
				|| name.equals("package.json") || name.startsWith("requirements") && name.endsWith(".txt")
				|| name.equals("pyproject.toml") || name.endsWith(".csproj") || name.equals("go.mod")
				|| name.equals("cargo.toml") || name.startsWith("docker-compose") || name.startsWith("compose.");
	}

	public void add(String path, String content) {
		String name = fileName(path);
		if (path.contains("node_modules/")) {
			return;
		}
		if (name.equals("pom.xml")) {
			List<String> deps = new ArrayList<>();
			Matcher block = POM_DEPENDENCY.matcher(content);
			while (block.find()) {
				Matcher artifact = ARTIFACT.matcher(block.group(1));
				if (artifact.find()) {
					deps.add(artifact.group(1));
				}
			}
			addBuildFile(path, "maven", deps, JVM);
		}
		else if (name.startsWith("build.gradle")) {
			List<String> deps = new ArrayList<>();
			GRADLE_DEPENDENCY.matcher(content).results().forEach(m -> deps.add(m.group(2)));
			GRADLE_PLUGIN.matcher(content).results().forEach(m -> deps.add(m.group(1)));
			addBuildFile(path, "gradle", deps, JVM);
		}
		else if (name.equals("package.json")) {
			addBuildFile(path, "npm", packageJsonDependencies(content), NPM);
		}
		else if (name.startsWith("requirements")) {
			List<String> deps = new ArrayList<>();
			for (String line : content.split("\\R")) {
				String dep = line.strip().split("[<>=~!;\\[ #]", 2)[0];
				if (!dep.isEmpty() && !dep.startsWith("-")) {
					deps.add(dep);
				}
			}
			addBuildFile(path, "python", deps, PYTHON);
		}
		else if (name.equals("pyproject.toml")) {
			addBuildFile(path, "python", pyprojectDependencies(content), PYTHON);
		}
		else if (name.endsWith(".csproj")) {
			List<String> deps = new ArrayList<>();
			if (content.contains("Microsoft.NET.Sdk.Web")) {
				deps.add("Microsoft.AspNetCore");
			}
			CSPROJ_PACKAGE.matcher(content).results().forEach(m -> deps.add(m.group(1)));
			addBuildFile(path, "dotnet", deps, DOTNET);
		}
		else if (name.equals("go.mod")) {
			List<String> deps = new ArrayList<>();
			GO_REQUIRE.matcher(content).results().forEach(m -> deps.add(m.group(1)));
			addBuildFile(path, "go", deps, GO);
		}
		else if (name.equals("cargo.toml")) {
			addBuildFile(path, "cargo", tomlKeys(content, "dependencies"), CARGO);
		}
		else if (name.startsWith("docker-compose") || name.startsWith("compose.")) {
			COMPOSE_IMAGE.matcher(content).results().forEach(m -> {
				String framework = match(m.group(1), IMAGES);
				infrastructure.add(framework != null ? framework : m.group(1));
			});
		}
	}

	public List<BuildFile> buildFiles() {
		return List.copyOf(buildFiles);
	}

	/** The frameworks of all build files, without repeats, in the order they were found. */
	public List<String> frameworks() {
		Set<String> all = new LinkedHashSet<>();
		buildFiles.forEach(file -> all.addAll(file.frameworks()));
		return List.copyOf(all);
	}

	public List<String> infrastructure() {
		return List.copyOf(infrastructure);
	}

	private void addBuildFile(String path, String ecosystem, List<String> dependencies, Map<String, String> known) {
		Set<String> frameworks = new LinkedHashSet<>();
		for (String dependency : dependencies) {
			String framework = match(dependency, known);
			if (framework != null) {
				frameworks.add(framework);
			}
		}
		List<String> distinct = List.copyOf(new LinkedHashSet<>(dependencies));
		buildFiles.add(new BuildFile(path, ecosystem, List.copyOf(frameworks), distinct.subList(0, Math.min(100, distinct.size()))));
	}

	private List<String> packageJsonDependencies(String content) {
		List<String> deps = new ArrayList<>();
		try {
			JsonNode root = json.readTree(content);
			for (String section : List.of("dependencies", "devDependencies", "peerDependencies")) {
				JsonNode node = root.get(section);
				if (node != null && node.isObject()) {
					deps.addAll(node.propertyNames());
				}
			}
		}
		catch (RuntimeException ex) {
			// not valid JSON: no dependencies
		}
		return deps;
	}

	/** PEP 621 "dependencies = [...]" and Poetry's [tool.poetry.dependencies] table. */
	private static List<String> pyprojectDependencies(String content) {
		List<String> deps = new ArrayList<>();
		Matcher array = Pattern.compile("(?s)\\bdependencies\\s*=\\s*\\[(.*?)\\]").matcher(content);
		while (array.find()) {
			QUOTED.matcher(array.group(1)).results().forEach(m -> deps.add(m.group(1).split("\\[", 2)[0]));
		}
		deps.addAll(tomlKeys(content, "tool.poetry.dependencies"));
		deps.remove("python");
		return deps;
	}

	/** The keys of one [section] of a TOML file. */
	private static List<String> tomlKeys(String content, String section) {
		List<String> keys = new ArrayList<>();
		Matcher sections = TOML_SECTION.matcher(content);
		while (sections.find()) {
			if (sections.group(1).strip().equals(section)) {
				int start = sections.end();
				int end = sections.find() ? sections.start() : content.length();
				TOML_KEY.matcher(content.substring(start, end)).results().forEach(m -> keys.add(m.group(1)));
				break;
			}
		}
		return keys;
	}

	/** The framework of a dependency: an exact name, or a known name followed by "-", ".", "/" or ":". */
	static String match(String dependency, Map<String, String> known) {
		String name = dependency.toLowerCase(Locale.ROOT);
		for (Map.Entry<String, String> entry : known.entrySet()) {
			String key = entry.getKey().toLowerCase(Locale.ROOT);
			if (name.equals(key) || name.startsWith(key + "-") || name.startsWith(key + ".") || name.startsWith(key + "/")
					|| name.endsWith("/" + key) || name.startsWith("org." + key) || name.contains(":" + key)) {
				return entry.getValue();
			}
		}
		return null;
	}

	private static Map<String, String> known(String... pairs) {
		Map<String, String> map = new LinkedHashMap<>();
		for (int i = 0; i < pairs.length; i += 2) {
			map.put(pairs[i], pairs[i + 1]);
		}
		return map;
	}

	private static String fileName(String path) {
		return path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
	}

}
