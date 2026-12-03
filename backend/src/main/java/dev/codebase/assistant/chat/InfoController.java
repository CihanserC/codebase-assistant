package dev.codebase.assistant.chat;

import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Which model answers, so the UI can say whether the code stays on this machine. The chat model is Ollama unless a
 * profile ("openai", "anthropic") selects a hosted one; the embeddings always stay local.
 */
@RestController
@RequestMapping("/api/info")
public class InfoController {

	/**
	 * @param local true when the questions and the code snippets are answered by a model on this machine
	 * @param agent whether questions can be answered by an agent that investigates with tools (see AgentService):
	 * hosted models by default, since a small local model rarely handles tool calls well; the setting
	 * {@code assistant.agent.enabled} (true, false or auto) overrides it
	 */
	public record Info(String chatProvider, String chatModel, boolean local, boolean agent) {
	}

	private final Environment environment;

	public InfoController(Environment environment) {
		this.environment = environment;
	}

	@GetMapping
	public Info info() {
		return describe(environment);
	}

	public static Info describe(Environment environment) {
		String provider = environment.getProperty("spring.ai.model.chat", "ollama");
		String modelProperty = switch (provider) {
			case "openai" -> "spring.ai.openai.chat.options.model";
			case "anthropic" -> "spring.ai.anthropic.chat.options.model";
			default -> "spring.ai.ollama.chat.model";
		};
		boolean local = "ollama".equals(provider);
		String agent = environment.getProperty("assistant.agent.enabled", "auto").strip().toLowerCase();
		return new Info(provider, environment.getProperty(modelProperty, ""), local,
				agent.equals("auto") ? !local : agent.equals("true"));
	}

}
