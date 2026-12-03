package dev.codebase.assistant.overview;

import java.util.List;

/**
 * What a repository is made of, read from its files without a model: languages, build files and frameworks, entry
 * points, HTTP endpoints and the data model. Built while indexing and stored as JSON.
 */
public record Overview(List<Language> languages, List<BuildFile> buildFiles, List<String> frameworks,
		List<String> infrastructure, List<EntryPoint> entryPoints, List<Endpoint> endpoints, List<Entity> entities,
		String readme) {

	/** Files and lines of one language. */
	public record Language(String name, int files, int lines) {
	}

	/**
	 * A build or dependency file.
	 *
	 * @param ecosystem "maven", "gradle", "npm", "python", "dotnet", "go" or "cargo"
	 * @param frameworks the well-known frameworks and libraries among its dependencies
	 */
	public record BuildFile(String path, String ecosystem, List<String> frameworks, List<String> dependencies) {
	}

	/**
	 * Where the application starts.
	 *
	 * @param kind "main", "spring-boot", "script", "server", "container"
	 */
	public record EntryPoint(String kind, String name, String path, int line) {
	}

	/**
	 * An HTTP endpoint.
	 *
	 * @param method GET, POST, ..., or ANY
	 * @param handler "OwnerController#processCreationForm", or the file name for inline handlers
	 * @param framework "spring", "jax-rs", "express", "nestjs", "fastapi", "flask", "django", "aspnet", "go"
	 * @param uses the simple names of the types the handler method uses (see HandlerUses); null when they are not
	 * known, also in overviews stored before they were read
	 */
	public record Endpoint(String method, String path, String handler, String framework, String file, int line,
			List<String> uses) {

		public Endpoint(String method, String path, String handler, String framework, String file, int line) {
			this(method, path, handler, framework, file, line, null);
		}

		Endpoint withUses(List<String> uses) {
			return new Endpoint(method, path, handler, framework, file, line, uses);
		}

	}

	/**
	 * A persisted type or table.
	 *
	 * @param kind "jpa", "mapped-superclass", "sql", "django", "sqlalchemy", "prisma" or "efcore"
	 * @param table the table name when it is known
	 */
	public record Entity(String name, String table, String kind, String path, int line, List<Field> fields,
			List<Relation> relations) {
	}

	public record Field(String name, String type) {
	}

	/**
	 * A link from an entity to another one.
	 *
	 * @param kind "one-to-many", "many-to-one", "one-to-one", "many-to-many", "foreign-key" or "extends"
	 */
	public record Relation(String field, String target, String kind) {
	}

}
