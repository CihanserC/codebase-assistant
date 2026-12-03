package dev.codebase.assistant.summary;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import dev.codebase.assistant.chat.InfoController;
import dev.codebase.assistant.chat.PromptGuard;
import dev.codebase.assistant.graph.CallGraphBuilder.Method;
import dev.codebase.assistant.graph.CallRepository;
import dev.codebase.assistant.graph.GraphRepository;
import dev.codebase.assistant.overview.Overview;
import dev.codebase.assistant.overview.OverviewRepository;
import dev.codebase.assistant.source.RepoSource;
import dev.codebase.assistant.source.SourceRepository;
import dev.codebase.assistant.summary.PackageDigest.Package;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

/**
 * Summaries of the packages of a repository and of the repository itself, written by the chat model. A summary is
 * stored with a hash of what the model was given (the prompt, the model and the package's digest, which holds its
 * subpackages' summaries), so summarizing again only asks the model about the packages that changed and those above
 * them. Writing them takes a while on a local model, so it runs in the background and its progress can be read.
 */
@Service
public class SummaryService {

	private static final Logger log = LoggerFactory.getLogger(SummaryService.class);

	/** The most packages summarized in one repository: the ones with the most types. */
	static final int MAX_PACKAGES = 40;

	static final int MAX_SUMMARY_CHARS = 1200;

	/** A stored summary. */
	public record Stored(String packageName, String inputHash, String summary, String model, OffsetDateTime createdAt) {
	}

	/**
	 * @param stale whether the package changed since the summary was written (summarizing again rewrites it)
	 * @param summary null when the package was never summarized
	 */
	public record PackageSummary(String name, int types, String parent, String summary, boolean stale,
			OffsetDateTime createdAt) {
	}

	/**
	 * @param running whether summaries are being written; done and total count the packages and the repository
	 * @param error why the last run stopped, null when it did not fail
	 */
	public record Progress(boolean running, int done, int total, int written, String error) {
	}

	public record SummaryView(PackageSummary repository, List<PackageSummary> packages, Progress progress,
			String model) {
	}

	/** Thrown to the controller when summaries are already being written for the source. */
	public static class AlreadyRunningException extends RuntimeException {

		public AlreadyRunningException() {
			super("Summaries are already being written for this repository");
		}

	}

	private final ChatClient chatClient;

	private final JdbcClient jdbc;

	private final GraphRepository graphs;

	private final CallRepository calls;

	private final OverviewRepository overviews;

	private final SourceRepository sources;

	private final Resource packagePrompt;

	private final Resource repositoryPrompt;

	private final String model;

	private final Map<Long, Progress> progress = new ConcurrentHashMap<>();

	public SummaryService(ChatClient.Builder chatClientBuilder, JdbcClient jdbc, GraphRepository graphs,
			CallRepository calls, OverviewRepository overviews, SourceRepository sources, Environment environment,
			@Value("${assistant.prompt.package-summary:classpath:prompts/package-summary-v1.st}") Resource packagePrompt,
			@Value("${assistant.prompt.repository-summary:classpath:prompts/repository-summary-v1.st}") Resource repositoryPrompt) {
		this.chatClient = chatClientBuilder.build();
		this.jdbc = jdbc;
		this.graphs = graphs;
		this.calls = calls;
		this.overviews = overviews;
		this.sources = sources;
		this.packagePrompt = packagePrompt;
		this.repositoryPrompt = repositoryPrompt;
		InfoController.Info info = InfoController.describe(environment);
		this.model = info.chatProvider() + ":" + info.chatModel();
	}

	/** What the model is given, package by package, built from the stored graphs and the summaries so far. */
	private record Plan(List<Package> packages, Map<String, List<Method>> methodsByType, Overview overview) {
	}

	private Plan plan(long sourceId) {
		Map<String, List<Method>> methodsByType = new HashMap<>();
		for (Method method : calls.load(sourceId).methods()) {
			methodsByType.computeIfAbsent(method.typeFqn(), key -> new ArrayList<>()).add(method);
		}
		List<Package> packages = PackageDigest.plan(graphs.nodes(sourceId, false), graphs.edges(sourceId, false),
				MAX_PACKAGES);
		Overview overview = overviews.find(sourceId).map(OverviewRepository.Stored::overview).orElse(null);
		return new Plan(packages, methodsByType, overview);
	}

	public SummaryView view(long sourceId) {
		RepoSource source = sources.findById(sourceId).orElseThrow();
		Plan plan = plan(sourceId);
		Map<String, Stored> stored = stored(sourceId);
		Map<String, String> summaries = new HashMap<>();
		stored.forEach((name, s) -> summaries.put(name, s.summary()));
		List<PackageSummary> packages = new ArrayList<>();
		// A summary above a stale or missing one is stale too: it is written again from the new one
		Set<String> outdated = new HashSet<>();
		for (Package pkg : plan.packages()) {
			Stored own = stored.get(pkg.name());
			String hash = hash(PackageDigest.describe(pkg, plan.methodsByType(), summaries), packagePrompt);
			boolean stale = own != null
					&& (!own.inputHash().equals(hash) || pkg.children().stream().anyMatch(outdated::contains));
			if (own == null || stale) {
				outdated.add(pkg.name());
			}
			packages.add(new PackageSummary(pkg.name(), pkg.types().size(), pkg.parent(),
					own == null ? null : own.summary(), stale, own == null ? null : own.createdAt()));
		}
		Stored repo = stored.get(PackageDigest.REPOSITORY);
		PackageSummary repository = null;
		if (repo != null) {
			String hash = hash(PackageDigest.describeRepository(source.name(), plan.overview(), plan.packages(),
					summaries), repositoryPrompt);
			repository = new PackageSummary(PackageDigest.REPOSITORY, 0, null, repo.summary(),
					!repo.inputHash().equals(hash) || !outdated.isEmpty(), repo.createdAt());
		}
		// Shown from the top down, as a tree reads
		packages.sort((a, b) -> a.name().compareTo(b.name()));
		return new SummaryView(repository, packages,
				progress.getOrDefault(sourceId, new Progress(false, 0, 0, 0, null)), model);
	}

	/** Marks the source as running; the caller then starts {@link #summarize}. */
	public void reserve(long sourceId) {
		boolean[] reserved = { false };
		progress.compute(sourceId, (id, current) -> {
			if (current != null && current.running()) {
				return current;
			}
			reserved[0] = true;
			return new Progress(true, 0, 0, 0, null);
		});
		if (!reserved[0]) {
			throw new AlreadyRunningException();
		}
	}

	/**
	 * Writes the summaries that are missing or out of date, deepest packages first, then the repository's. Call
	 * {@link #reserve} first.
	 */
	@Async
	public void summarize(long sourceId) {
		int done = 0;
		int written = 0;
		int total = 0;
		try {
			RepoSource source = sources.findById(sourceId).orElseThrow();
			Plan plan = plan(sourceId);
			total = plan.packages().size() + 1;
			progress.put(sourceId, new Progress(true, 0, total, 0, null));
			Map<String, Stored> stored = stored(sourceId);
			Map<String, String> summaries = new HashMap<>();
			for (Package pkg : plan.packages()) {
				String input = PackageDigest.describe(pkg, plan.methodsByType(), summaries);
				Written result = summaryOf(sourceId, pkg.name(), input, packagePrompt, "package", stored.get(pkg.name()));
				written += result.byModel() ? 1 : 0;
				if (result.summary() != null) {
					summaries.put(pkg.name(), result.summary());
				}
				progress.put(sourceId, new Progress(true, ++done, total, written, null));
			}
			String input = PackageDigest.describeRepository(source.name(), plan.overview(), plan.packages(), summaries);
			written += summaryOf(sourceId, PackageDigest.REPOSITORY, input, repositoryPrompt, "repository",
					stored.get(PackageDigest.REPOSITORY)).byModel() ? 1 : 0;
			done++;
			// Packages that are no longer summarized (deleted, or no longer among the largest) leave with their rows
			List<String> keep = new ArrayList<>(plan.packages().stream().map(Package::name).toList());
			keep.add(PackageDigest.REPOSITORY);
			stored.keySet().stream().filter(name -> !keep.contains(name)).forEach(name -> delete(sourceId, name));
			progress.put(sourceId, new Progress(false, done, total, written, null));
			log.info("Summaries of {}: {} packages, {} written by the model", source.name(), plan.packages().size(),
					written);
		}
		catch (RuntimeException ex) {
			log.warn("Writing the summaries of source {} failed", sourceId, ex);
			progress.put(sourceId, new Progress(false, done, total, written, ex.getMessage()));
		}
	}

	/** A summary, and whether the model wrote it now (else it was stored with the same input); null if none. */
	private record Written(String summary, boolean byModel) {
	}

	/** The stored summary when its input is the same; else one the model writes now (and stores). */
	private Written summaryOf(long sourceId, String name, String input, Resource prompt, String tag, Stored stored) {
		String hash = hash(input, prompt);
		if (stored != null && stored.inputHash().equals(hash)) {
			return new Written(stored.summary(), false);
		}
		String reply = chatClient.prompt()
			.system(prompt)
			.user("<" + tag + ">\n" + PromptGuard.neutralizeTags(input) + "\n</" + tag + ">")
			.options(ChatOptions.builder().temperature(0.1).maxTokens(260))
			.call()
			.content();
		String summary = clean(reply);
		if (summary.isEmpty()) {
			return new Written(stored == null ? null : stored.summary(), false);
		}
		save(sourceId, name, hash, summary);
		return new Written(summary, true);
	}

	/** One paragraph without Markdown, cut at the limit. */
	static String clean(String reply) {
		if (reply == null) {
			return "";
		}
		String text = reply.replaceAll("(?m)^\\s*(?:#+|[-*•]|\\d+\\.)\\s+", "")
			.replaceAll("\\*\\*|__|`", "")
			.replaceAll("\\s+", " ")
			.strip();
		if (text.length() > MAX_SUMMARY_CHARS) {
			int end = text.lastIndexOf(". ", MAX_SUMMARY_CHARS);
			text = end > MAX_SUMMARY_CHARS / 2 ? text.substring(0, end + 1) : text.substring(0, MAX_SUMMARY_CHARS) + "…";
		}
		return text;
	}

	/** The summaries written so far, for the tour and the onboarding guide. */
	public Map<String, Stored> stored(long sourceId) {
		Map<String, Stored> stored = new HashMap<>();
		jdbc.sql("SELECT package_name, input_hash, summary, model, created_at FROM package_summary WHERE source_id = ?")
			.param(sourceId)
			.query((rs, row) -> new Stored(rs.getString("package_name"), rs.getString("input_hash"),
					rs.getString("summary"), rs.getString("model"), rs.getObject("created_at", OffsetDateTime.class)))
			.list()
			.forEach(s -> stored.put(s.packageName(), s));
		return stored;
	}

	private void save(long sourceId, String name, String hash, String summary) {
		jdbc.sql("""
				INSERT INTO package_summary (source_id, package_name, input_hash, summary, model, created_at)
				VALUES (?, ?, ?, ?, ?, now())
				ON CONFLICT (source_id, package_name) DO UPDATE SET input_hash = EXCLUDED.input_hash,
				summary = EXCLUDED.summary, model = EXCLUDED.model, created_at = EXCLUDED.created_at""")
			.params(sourceId, name, hash, summary, model)
			.update();
	}

	private void delete(long sourceId, String name) {
		jdbc.sql("DELETE FROM package_summary WHERE source_id = ? AND package_name = ?").params(sourceId, name).update();
	}

	/** Changes with the input, the prompt and the model: any of them gives another summary. */
	private String hash(String input, Resource prompt) {
		try {
			MessageDigest sha = MessageDigest.getInstance("SHA-256");
			sha.update((model + "\n" + prompt.getFilename() + "\n").getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(sha.digest(input.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}

}
