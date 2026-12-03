package dev.codebase.assistant;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Grafana dashboard queries metrics by their Prometheus names. A metric that is renamed or removed in the code
 * would leave a panel empty without anyone noticing, so every {@code assistant_*} metric a panel uses must be one
 * the code registers.
 */
class DashboardTest {

	private static final Path DASHBOARD = Path.of("../monitoring/grafana/dashboards/codebase-assistant.json");

	private static final Pattern METRIC_IN_QUERY = Pattern.compile("assistant_[a-z_]+");

	private static final Pattern REGISTERED = Pattern.compile("\"(assistant\\.[a-z._]+)\"");

	private final JsonNode dashboard = JsonMapper.builder().build().readTree(DASHBOARD.toFile());

	@Test
	void theDashboardIsProvisionedWithUniquePanelsAndTheProvisionedDatasource() {
		assertThat(dashboard.get("uid").asString()).isEqualTo("codebase-assistant");
		Set<Integer> ids = new HashSet<>();
		for (JsonNode panel : dashboard.get("panels")) {
			assertThat(ids.add(panel.get("id").asInt())).as("panel id " + panel.get("id")).isTrue();
			assertThat(panel.get("title").asString()).isNotBlank();
			for (JsonNode target : panel.path("targets")) {
				assertThat(target.get("datasource").get("uid").asString()).isEqualTo("prometheus");
			}
		}
		assertThat(Files.exists(Path.of("../monitoring/grafana/provisioning/datasources/prometheus.yml"))).isTrue();
	}

	@Test
	void everyMetricAPanelUsesIsRegisteredByTheCode() throws IOException {
		Set<String> registered = new HashSet<>();
		try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
			for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
				Matcher matcher = REGISTERED.matcher(Files.readString(file));
				while (matcher.find()) {
					registered.add(matcher.group(1).replace('.', '_'));
				}
			}
		}
		List<String> used = new ArrayList<>();
		for (JsonNode panel : dashboard.get("panels")) {
			for (JsonNode target : panel.path("targets")) {
				Matcher matcher = METRIC_IN_QUERY.matcher(target.get("expr").asString());
				while (matcher.find()) {
					used.add(matcher.group());
				}
			}
		}

		assertThat(registered).contains("assistant_answer_latency", "assistant_agent_tool_calls", "assistant_indexing_chunks");
		assertThat(used).isNotEmpty().allSatisfy(metric -> assertThat(registered)
			.as("a metric the code registers, for " + metric)
			.anyMatch(name -> metric.equals(name) || metric.startsWith(name + "_")));
	}

}
