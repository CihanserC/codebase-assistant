package dev.codebase.assistant.tour;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.codebase.assistant.calls.CallTrees;
import dev.codebase.assistant.graph.CallGraphBuilder.Method;
import dev.codebase.assistant.graph.GraphRepository.EdgeRow;
import dev.codebase.assistant.graph.GraphRepository.NodeRow;
import dev.codebase.assistant.history.Hotspots;
import dev.codebase.assistant.ingestion.CodeModel;
import dev.codebase.assistant.overview.ArchitectureMetrics;
import dev.codebase.assistant.overview.Overview;
import dev.codebase.assistant.overview.OverviewAnalyzer;
import dev.codebase.assistant.summary.PackageDigest;
import dev.codebase.assistant.summary.PackageDigest.Package;
import dev.codebase.assistant.tour.TourBuilder.Facts;
import dev.codebase.assistant.tour.TourBuilder.Tour;
import dev.codebase.assistant.tour.TourBuilder.TourStep;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The tour and the package digests of a small Spring project, read the way indexing reads it. */
class TourBuilderTest {

	private static final Map<String, String> FILES = new LinkedHashMap<>();

	static {
		FILES.put("README.md", """
				# Shop

				[![build](https://ci/badge.svg)](https://ci)

				Shop is a small web application that keeps track of [owners](docs/owners.md) and their pets.
				""");
		FILES.put("pom.xml", """
				<project><dependencies>
				<dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-web</artifactId></dependency>
				</dependencies></project>
				""");
		FILES.put("src/main/java/shop/ShopApplication.java", """
				package shop;

				import org.springframework.boot.autoconfigure.SpringBootApplication;

				@SpringBootApplication
				public class ShopApplication {
				    public static void main(String[] args) {
				    }
				}
				""");
		FILES.put("src/main/java/shop/web/OwnerController.java", """
				package shop.web;

				import org.springframework.web.bind.annotation.GetMapping;
				import org.springframework.web.bind.annotation.PostMapping;
				import org.springframework.web.bind.annotation.RestController;
				import shop.model.Owner;
				import shop.service.OwnerService;

				@RestController
				public class OwnerController {
				    private OwnerService service;

				    @PostMapping("/owners")
				    public void create(Owner owner) {
				        service.register(owner);
				    }

				    @GetMapping("/owners")
				    public Object list() {
				        return service.all();
				    }
				}
				""");
		FILES.put("src/main/java/shop/service/OwnerService.java", """
				package shop.service;

				import java.util.List;
				import shop.model.Owner;
				import shop.repository.OwnerRepository;

				public class OwnerService {
				    private OwnerRepository owners;

				    public void register(Owner owner) {
				        owners.save(owner);
				    }

				    public List<Owner> all() {
				        return owners.findAll();
				    }
				}
				""");
		FILES.put("src/main/java/shop/repository/OwnerRepository.java", """
				package shop.repository;

				import java.util.List;
				import shop.model.Owner;

				public interface OwnerRepository {
				    void save(Owner owner);
				    List<Owner> findAll();
				}
				""");
		FILES.put("src/main/java/shop/model/Owner.java", """
				package shop.model;

				import jakarta.persistence.Entity;
				import jakarta.persistence.Id;
				import jakarta.persistence.OneToMany;
				import java.util.List;

				@Entity
				public class Owner {
				    @Id
				    private Long id;
				    private String name;
				    @OneToMany
				    private List<Pet> pets;
				}
				""");
		FILES.put("src/main/java/shop/model/Pet.java", """
				package shop.model;

				import jakarta.persistence.Entity;
				import jakarta.persistence.Id;

				@Entity
				public class Pet {
				    @Id
				    private Long id;
				}
				""");
		FILES.put("src/test/java/shop/service/OwnerServiceTest.java", """
				package shop.service;

				class OwnerServiceTest {
				    private OwnerService service;
				}
				""");
	}

	private final CodeModel model = CodeModel.of(FILES);

	private final List<NodeRow> nodes = model.graph()
		.nodes()
		.stream()
		.map(n -> new NodeRow(n.fqn(), n.name(), n.packageName(), n.kind(), n.path(), n.startLine(), n.endLine(),
				n.methodCount(), n.test()))
		.toList();

	private final List<NodeRow> code = nodes.stream().filter(n -> !n.test()).toList();

	private final List<EdgeRow> edges = model.graph()
		.edges()
		.stream()
		.map(e -> new EdgeRow(e.from(), e.to(), e.kind(), e.weight()))
		.toList();

	private final List<EdgeRow> codeEdges = edges.stream()
		.filter(e -> code.stream().anyMatch(n -> n.fqn().equals(e.fromFqn())))
		.toList();

	private Overview overview() {
		OverviewAnalyzer analyzer = new OverviewAnalyzer();
		FILES.forEach(analyzer::add);
		return analyzer.build();
	}

	private Tour tour(Map<String, String> summaries, Hotspots.Report hotspots) {
		return TourBuilder.build(new Facts("shop", overview(), code, codeEdges,
				nodes.stream().filter(NodeRow::test).toList(), edges, ArchitectureMetrics.compute(code, codeEdges),
				new CallTrees(model.calls()), summaries, hotspots));
	}

	@Test
	void theTourWalksFromWhatItIsToTheTests() {
		Tour tour = tour(Map.of(), null);

		assertThat(tour.steps()).extracting(TourStep::kind)
			.containsExactly("about", "entry", "layout", "core", "request", "data", "tests");
		assertThat(tour.summary()).isNull();

		TourStep about = step(tour, "about");
		assertThat(about.text()).startsWith("shop is written in Java with Spring MVC")
			// The first prose paragraph of the README, without its badge and link markup
			.contains("“Shop is a small web application that keeps track of owners and their pets.”");
		assertThat(about.stops()).extracting(TourBuilder.Stop::path).containsExactly("pom.xml");

		TourStep entry = step(tour, "entry");
		assertThat(entry.stops().get(0).label()).isEqualTo("ShopApplication");
		assertThat(entry.text()).contains("ShopApplication starts the Spring Boot application");

		TourStep layout = step(tour, "layout");
		assertThat(layout.text()).contains("under shop");
		assertThat(layout.stops()).extracting(TourBuilder.Stop::label).startsWith("model");

		assertThat(step(tour, "core").stops().get(0).label()).isEqualTo("Owner");

		// The richest route; a write wins over a read of the same length
		TourStep request = step(tour, "request");
		assertThat(request.title()).isEqualTo("Follow one request: POST /owners");
		assertThat(request.stops()).extracting(TourBuilder.Stop::label)
			.containsExactly("OwnerController.create", "OwnerService.register", "OwnerRepository.save");
		assertThat(request.stops().get(0).detail()).isEqualTo("Handler");
		assertThat(request.text()).contains("handled by OwnerController.create, which calls OwnerService.register and "
				+ "OwnerRepository.save");

		TourStep data = step(tour, "data");
		assertThat(data.stops().get(0).label()).isEqualTo("Owner");
		assertThat(data.stops().get(0).detail()).isEqualTo("3 fields · linked to Pet");

		TourStep tests = step(tour, "tests");
		assertThat(tests.stops()).singleElement().satisfies(stop -> {
			assertThat(stop.label()).isEqualTo("OwnerServiceTest");
			assertThat(stop.detail()).isEqualTo("Uses 1 types of the code");
		});
	}

	@Test
	void summariesAndHotspotsJoinTheTourWhenTheyExist() {
		Hotspots.Report report = new Hotspots.Report("main", "abc", 0, 10, false, Instant.EPOCH, Instant.EPOCH, 2, 3,
				List.of(new Hotspots.Hotspot("src/main/java/shop/service/OwnerService.java", "Java", 8, 2, 40, 10,
						Instant.EPOCH, 12, 6, 1.0, new Hotspots.MethodComplexity("OwnerService.register(Owner)", 9, 4),
						false)));
		Tour tour = tour(Map.of(PackageDigest.REPOSITORY, "Shop keeps track of owners.", "shop.model",
				"The persisted owners and pets."), report);

		assertThat(tour.summary()).isEqualTo("Shop keeps track of owners.");
		assertThat(step(tour, "about").text()).startsWith("Shop keeps track of owners.");
		assertThat(step(tour, "layout").stops().get(0).detail()).isEqualTo("The persisted owners and pets.");
		TourStep hotspots = step(tour, "hotspots");
		assertThat(hotspots.stops()).singleElement().satisfies(stop -> {
			assertThat(stop.label()).isEqualTo("OwnerService.java");
			assertThat(stop.detail()).isEqualTo("8 commits · complexity 6");
			assertThat(stop.line()).isEqualTo(9);
		});

		String markdown = TourBuilder.markdown(tour, "https://github.com/acme/shop.git", "0123456789abcdef");
		assertThat(markdown).startsWith("# Onboarding guide: shop\n\nShop keeps track of owners.")
			.contains("at commit `0123456789ab`")
			.contains("## 5. Follow one request: POST /owners")
			.contains("- **OwnerController.create** — [`src/main/java/shop/web/OwnerController.java:13`]"
					+ "(https://github.com/acme/shop/blob/0123456789abcdef/src/main/java/shop/web/OwnerController.java#L13): Handler")
			.contains("**Ask:** What happens, step by step, when a client calls POST /owners?");
		// A local folder has no links
		assertThat(TourBuilder.markdown(tour, "/repos/shop", null)).contains("- **Owner** — `src/main/java/shop/model/Owner.java:8`");
	}

	@Test
	void packagesAreSummarizedFromTheDeepestUpWithTheirSubpackages() {
		List<Package> plan = PackageDigest.plan(code, codeEdges, 10);

		assertThat(plan).extracting(Package::name)
			.containsExactly("shop.model", "shop.repository", "shop.service", "shop.web", "shop");
		Package service = plan.get(2);
		assertThat(service.parent()).isEqualTo("shop");
		assertThat(service.uses()).containsExactly("shop.model", "shop.repository");
		assertThat(service.usedBy()).containsExactly("shop.web");
		assertThat(plan.get(4).children()).containsExactly("shop.model", "shop.repository", "shop.service", "shop.web");

		Map<String, List<Method>> methods = new LinkedHashMap<>();
		model.calls().methods().forEach(m -> methods.computeIfAbsent(m.typeFqn(), k -> new java.util.ArrayList<>()).add(m));
		assertThat(PackageDigest.describe(service, methods, Map.of())).isEqualTo("""
				Package: shop.service
				Types (1):
				- class OwnerService: register, all
				Uses packages: shop.model, shop.repository
				Used by packages: shop.web""");
		// A parent hears what its subpackages are about
		assertThat(PackageDigest.describe(plan.get(4), methods, Map.of("shop.web", "The HTTP endpoints.")))
			.endsWith("Subpackages:\n- shop.web: The HTTP endpoints.");

		// Only the largest packages when there are too many
		assertThat(PackageDigest.plan(code, codeEdges, 1)).extracting(Package::name).containsExactly("shop.model");

		String repository = PackageDigest.describeRepository("shop", overview(), plan,
				Map.of("shop", "The shop application.", "shop.web", "Not at the top."));
		assertThat(repository).contains("Frameworks: Spring MVC")
			.contains("Data model: Owner, Pet")
			.contains("Packages:\n- shop: The shop application.")
			.doesNotContain("Not at the top");
	}

	@Test
	void genericOrSharedNamesAreShownWithTheirFolder() {
		assertThat(TourBuilder.label("index", "src/core/store/index.ts", List.of("index", "appStore"))).isEqualTo("store/index.ts");
		assertThat(TourBuilder.label("Button", "src/ui/Button.tsx", List.of("Button", "Button"))).isEqualTo("ui/Button.tsx");
		assertThat(TourBuilder.label("appStore", "src/core/appStore.ts", List.of("index", "appStore"))).isEqualTo("appStore");
	}

	private static TourStep step(Tour tour, String kind) {
		return tour.steps().stream().filter(s -> s.kind().equals(kind)).findFirst().orElseThrow();
	}

}
