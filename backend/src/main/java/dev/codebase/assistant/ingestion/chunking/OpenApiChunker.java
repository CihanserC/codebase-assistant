package dev.codebase.assistant.ingestion.chunking;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Splits an OpenAPI / Swagger spec (YAML or JSON) into one chunk per endpoint and one per schema,
 * so "which endpoint creates an order?" matches exactly the "POST /orders" operation.
 */
public class OpenApiChunker implements Chunker {

	private static final Pattern SPEC_MARKER = Pattern.compile("(?m)^\\s*\"?(openapi|swagger)\"?\\s*:");

	private static final List<String> HTTP_METHODS = List.of("get", "post", "put", "patch", "delete", "head",
			"options");

	@Override
	public boolean supports(String path, String content) {
		boolean specFile = path.endsWith(".yaml") || path.endsWith(".yml") || path.endsWith(".json");
		return specFile && SPEC_MARKER.matcher(content.substring(0, Math.min(content.length(), 2000))).find();
	}

	@Override
	public List<CodeChunk> chunk(String path, String content) {
		Map<String, Object> spec;
		try {
			spec = asMap(new Yaml(new SafeConstructor(new LoaderOptions())).load(content));
		}
		catch (RuntimeException ex) {
			return List.of();
		}
		List<CodeChunk> chunks = new ArrayList<>();

		asMap(spec.get("paths")).forEach((endpoint, item) -> {
			Map<String, Object> operations = asMap(item);
			for (String method : HTTP_METHODS) {
				if (operations.containsKey(method)) {
					String symbol = method.toUpperCase() + " " + endpoint;
					chunks.add(new CodeChunk(path, "openapi", symbol, null, null,
							symbol + "\n" + toYaml(operations.get(method))));
				}
			}
		});

		// OpenAPI 3 keeps models under components.schemas, Swagger 2 under definitions
		Map<String, Object> schemas = asMap(asMap(spec.get("components")).get("schemas"));
		if (schemas.isEmpty()) {
			schemas = asMap(spec.get("definitions"));
		}
		schemas.forEach((name, schema) -> chunks.add(new CodeChunk(path, "openapi", "Schema " + name, null, null,
				"Schema " + name + "\n" + toYaml(schema))));
		return chunks;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> asMap(Object value) {
		return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
	}

	private static String toYaml(Object value) {
		DumperOptions options = new DumperOptions();
		options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
		return new Yaml(options).dump(value);
	}

}
