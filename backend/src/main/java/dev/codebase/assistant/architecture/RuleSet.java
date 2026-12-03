package dev.codebase.assistant.architecture;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * Architecture rules, written as YAML:
 *
 * <pre>
 * layers:
 *   controller: ["*Controller", "**&#47;controllers/**"]
 *   repository: ["*Repository", "*Dao"]
 * rules:
 *   - repository must not use controller
 *   - controller may only use service, entity
 * </pre>
 *
 * A type belongs to the first layer with a pattern that matches it. A pattern with a "/" matches the file's path, one
 * with a "." the package, any other the type's name; "*" stands for any characters within one segment, "**" for any
 * characters, and "@entity" for the entities of the repository overview.
 */
public record RuleSet(Map<String, List<String>> layers, List<Rule> rules) {

	public enum Kind {

		/** The layer must not use any of the targets. */
		MUST_NOT_USE,

		/** The layer may use its own types, types outside every layer and the targets, nothing else. */
		MAY_ONLY_USE

	}

	/** One rule, as written, and what it says. */
	public record Rule(String text, String layer, Kind kind, List<String> targets) {
	}

	/** Raised for rules that cannot be read; the message says what is wrong, for the editor. */
	public static class InvalidRulesException extends RuntimeException {

		public InvalidRulesException(String message) {
			super(message);
		}

	}

	private static final Pattern RULE = Pattern
		.compile("^\\s*([\\w-]+)\\s+(must\\s+not\\s+use|may\\s+only\\s+use)\\s+(.+?)\\s*$", Pattern.CASE_INSENSITIVE);

	private static final Pattern LAYER_NAME = Pattern.compile("[\\w-]+");

	public static RuleSet parse(String text) {
		Object document;
		try {
			document = new Yaml(new SafeConstructor(new LoaderOptions())).load(text);
		}
		catch (YAMLException ex) {
			throw new InvalidRulesException("Not valid YAML: " + firstLine(ex.getMessage()));
		}
		if (!(document instanceof Map<?, ?> root)) {
			throw new InvalidRulesException("Expected \"layers:\" and \"rules:\" at the top level");
		}
		Map<String, List<String>> layers = layers(root.get("layers"));
		List<Rule> rules = rules(root.get("rules"), layers);
		for (Object key : root.keySet()) {
			if (!"layers".equals(key) && !"rules".equals(key)) {
				throw new InvalidRulesException("Unknown key \"" + key + "\": only \"layers\" and \"rules\" are read");
			}
		}
		return new RuleSet(layers, rules);
	}

	private static Map<String, List<String>> layers(Object value) {
		if (!(value instanceof Map<?, ?> map) || map.isEmpty()) {
			throw new InvalidRulesException("\"layers\" must name at least one layer with its patterns");
		}
		Map<String, List<String>> layers = new LinkedHashMap<>();
		for (Map.Entry<?, ?> entry : map.entrySet()) {
			String name = String.valueOf(entry.getKey());
			if (!LAYER_NAME.matcher(name).matches()) {
				throw new InvalidRulesException("Layer \"" + name + "\": use letters, digits, \"-\" and \"_\"");
			}
			List<String> patterns = new ArrayList<>();
			if (entry.getValue() instanceof List<?> list) {
				list.forEach(item -> patterns.add(String.valueOf(item).trim()));
			}
			else if (entry.getValue() instanceof String single) {
				patterns.add(single.trim());
			}
			patterns.removeIf(String::isEmpty);
			if (patterns.isEmpty()) {
				throw new InvalidRulesException("Layer \"" + name + "\" has no patterns");
			}
			for (String pattern : patterns) {
				if (pattern.startsWith("@") && !pattern.equals("@entity")) {
					throw new InvalidRulesException("Layer \"" + name + "\": \"" + pattern + "\" is unknown; the only "
							+ "special pattern is @entity");
				}
			}
			layers.put(name, List.copyOf(patterns));
		}
		return layers;
	}

	private static List<Rule> rules(Object value, Map<String, List<String>> layers) {
		if (value == null) {
			return List.of();
		}
		if (!(value instanceof List<?> list)) {
			throw new InvalidRulesException("\"rules\" must be a list such as \"- repository must not use controller\"");
		}
		List<Rule> rules = new ArrayList<>();
		for (Object item : list) {
			String text = String.valueOf(item);
			Matcher matcher = RULE.matcher(text);
			if (!matcher.matches()) {
				throw new InvalidRulesException("Rule \"" + text + "\": write \"<layer> must not use <layer>, ...\" or "
						+ "\"<layer> may only use <layer>, ...\"");
			}
			String layer = matcher.group(1);
			Kind kind = matcher.group(2).toLowerCase(Locale.ROOT).startsWith("must") ? Kind.MUST_NOT_USE
					: Kind.MAY_ONLY_USE;
			List<String> targets = new ArrayList<>();
			for (String target : matcher.group(3).split(",")) {
				if (!target.isBlank()) {
					targets.add(target.trim());
				}
			}
			for (String name : prepend(layer, targets)) {
				if (!layers.containsKey(name)) {
					throw new InvalidRulesException("Rule \"" + text + "\": there is no layer \"" + name + "\"");
				}
			}
			rules.add(new Rule(text.trim(), layer, kind, List.copyOf(targets)));
		}
		return rules;
	}

	private static List<String> prepend(String first, List<String> rest) {
		List<String> all = new ArrayList<>(List.of(first));
		all.addAll(rest);
		return all;
	}

	private static String firstLine(String message) {
		if (message == null) {
			return "";
		}
		int newline = message.indexOf('\n');
		return newline < 0 ? message : message.substring(0, newline);
	}

	/**
	 * The rules a repository gets until it has its own: lower layers must not depend on higher ones, and entities
	 * on none. Controllers must go through services only where the repository has services: without that layer
	 * (Spring PetClinic), a controller calling a repository is the design, not a violation.
	 */
	public static String defaults(boolean hasServiceLayer) {
		return """
				# A type belongs to the first layer with a matching pattern: a name ("*Controller"), a package
				# ("com.shop.web.*") or a path ("**/controllers/**"). @entity is the overview's data model.
				layers:
				  entity: ["@entity"]
				  controller: ["*Controller", "*Resource", "**/controllers/**", "**/routes/**"]
				  service: ["*Service", "*ServiceImpl", "*UseCase", "**/services/**"]
				  repository: ["*Repository", "*RepositoryImpl", "*Dao", "**/repositories/**"]

				# "<layer> must not use <layer>, ..." or "<layer> may only use <layer>, ..."
				rules:
				  - entity must not use controller, service, repository
				  - repository must not use controller, service
				  - service must not use controller
				""" + (hasServiceLayer ? """
				  # This repository has services, so controllers are expected to go through them
				  - controller must not use repository
				""" : "");
	}

}
