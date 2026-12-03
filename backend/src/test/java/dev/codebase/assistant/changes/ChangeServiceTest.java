package dev.codebase.assistant.changes;

import java.nio.file.Path;
import java.util.Optional;

import dev.codebase.assistant.GitFixture;
import dev.codebase.assistant.architecture.RuleRepository;
import dev.codebase.assistant.changes.ChangeAnalyzer.Analysis;
import dev.codebase.assistant.changes.ChangeAnalyzer.ChangedMethod;
import dev.codebase.assistant.changes.ChangeAnalyzer.FileChange;
import dev.codebase.assistant.changes.ChangeAnalyzer.PackageChange;
import dev.codebase.assistant.changes.ChangeService.ChangeReport;
import dev.codebase.assistant.history.GitRepositories;
import dev.codebase.assistant.history.HotspotService;
import dev.codebase.assistant.source.RepoSource;
import dev.codebase.assistant.source.SourceStatus;
import org.eclipse.jgit.revwalk.RevCommit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ChangeServiceTest {

	private static final String CONTROLLER = """
			package shop.web;

			import org.springframework.web.bind.annotation.GetMapping;
			import org.springframework.web.bind.annotation.PostMapping;
			import org.springframework.web.bind.annotation.RequestMapping;
			import org.springframework.web.bind.annotation.RestController;
			import shop.model.Owner;
			import shop.service.OwnerService;

			@RestController
			@RequestMapping("/owners")
			public class OwnerController {

			    private final OwnerService service;

			    public OwnerController(OwnerService service) {
			        this.service = service;
			    }

			    @PostMapping("/new")
			    public String create(Owner owner) {
			        service.register(owner);
			        return "redirect:/owners";
			    }

			    @GetMapping
			    public Object list() {
			        return service.all();
			    }
			}
			""";

	private static final String SERVICE = """
			package shop.service;

			import java.util.List;
			import shop.model.Owner;
			import shop.repository.OwnerRepository;

			public class OwnerService {

			    private final OwnerRepository owners;

			    public OwnerService(OwnerRepository owners) {
			        this.owners = owners;
			    }

			    public void register(Owner owner) {
			        owners.save(owner);
			    }

			    public List<Owner> all() {
			        return owners.findAll();
			    }
			}
			""";

	private static final String REPOSITORY = """
			package shop.repository;

			import java.util.List;
			import shop.model.Owner;

			public interface OwnerRepository {
			    void save(Owner owner);
			    List<Owner> findAll();
			}
			""";

	private static final String OWNER = """
			package shop.model;

			import jakarta.persistence.Entity;
			import jakarta.persistence.Id;

			@Entity
			public class Owner {
			    @Id
			    private Long id;
			    private String name;
			}
			""";

	/** Uses the service and is not changed: a dependent of the change. */
	private static final String REMINDER = """
			package shop.jobs;

			import shop.service.OwnerService;

			public class Reminder {
			    private OwnerService owners;

			    public int run() {
			        return owners.all().size();
			    }
			}
			""";

	private static final String TEST = """
			package shop.service;

			import shop.model.Owner;

			class OwnerServiceTest {
			    void registers() {
			        new OwnerService(null).register(new Owner());
			    }
			}
			""";

	@Test
	void aBranchIsComparedWithWhereItStartedFrom(@TempDir Path dir, @TempDir Path cache) throws Exception {
		try (GitFixture repo = GitFixture.init(dir)) {
			repo.write("src/main/java/shop/web/OwnerController.java", CONTROLLER)
				.write("src/main/java/shop/service/OwnerService.java", SERVICE)
				.write("src/main/java/shop/repository/OwnerRepository.java", REPOSITORY)
				.write("src/main/java/shop/model/Owner.java", OWNER)
				.write("src/test/java/shop/service/OwnerServiceTest.java", TEST)
				.write("src/main/java/shop/jobs/Reminder.java", REMINDER)
				.write("docs/notes.png", "not code");
			repo.commit("Start", "Ada");

			repo.branch("feature/validation");
			// register is changed, count is new, and the controller now goes around the service to the repository
			repo.write("src/main/java/shop/service/OwnerService.java", SERVICE
				.replace("        owners.save(owner);", "        if (owner == null) {\n            throw new IllegalArgumentException();\n        }\n        owners.save(owner);")
				.replace("    public List<Owner> all() {", "    public int count() {\n        return all().size();\n    }\n\n    public List<Owner> all() {"));
			repo.write("src/main/java/shop/web/OwnerController.java", CONTROLLER
				.replace("import shop.service.OwnerService;", "import shop.service.OwnerService;\nimport shop.repository.OwnerRepository;")
				.replace("    private final OwnerService service;", "    private final OwnerService service;\n\n    private OwnerRepository owners;")
				.replace("        return service.all();", "        return owners.findAll();"));
			RevCommit first = repo.commit("Validate owners", "Bob");
			repo.write("README.md", "# Shop\n").commit("Readme", "Bob");

			// The default branch moves on; its new commit is not part of the change
			repo.checkout("main").write("src/main/java/shop/model/Owner.java", OWNER.replace("name;", "name;\n    private String city;"));
			repo.commit("City", "Ada");

			ChangeService changes = service(cache);
			RepoSource source = new RepoSource(3, "shop", dir.toString(), SourceStatus.READY, 0, 0, null, null, null,
					null, 0, null, null, null, false);

			assertThat(changes.refs(source).branches()).containsExactly("main", "feature/validation");

			ChangeReport report = changes.compare(source, null, "feature/validation");

			assertThat(report.base().ref()).isEqualTo("main");
			assertThat(report.mergeBase()).isNotNull().isNotEqualTo(report.base().sha());
			assertThat(report.commitCount()).isEqualTo(2);
			assertThat(report.commits()).extracting(ChangeService.CommitInfo::message)
				.containsExactly("Readme", "Validate owners");
			assertThat(report.commits().get(1).sha()).isEqualTo(first.getName());

			Analysis analysis = report.analysis();
			assertThat(analysis.files()).extracting(FileChange::path)
				.containsExactlyInAnyOrder("src/main/java/shop/service/OwnerService.java",
						"src/main/java/shop/web/OwnerController.java", "README.md");
			assertThat(analysis.files()).filteredOn(f -> f.path().endsWith("OwnerService.java"))
				.singleElement()
				.satisfies(f -> {
					assertThat(f.change()).isEqualTo("modified");
					assertThat(f.added()).isEqualTo(7);
					assertThat(f.removed()).isZero();
					assertThat(f.language()).isEqualTo("Java");
				});

			assertThat(analysis.methods()).extracting(m -> m.method().type() + "." + m.method().name() + ":" + m.change())
				.containsExactlyInAnyOrder("OwnerService.register:modified", "OwnerService.count:added",
						"OwnerController.list:modified");
			ChangedMethod register = analysis.methods().stream()
				.filter(m -> m.method().name().equals("register"))
				.findFirst()
				.orElseThrow();
			assertThat(register.callers()).isEqualTo(2);
			assertThat(register.endpoints()).isEqualTo(1);
			assertThat(register.tests()).isEqualTo(1);
			assertThat(analysis.endpoints()).anySatisfy(endpoint -> {
				assertThat(endpoint.method() + " " + endpoint.path()).isEqualTo("POST /owners/new");
				assertThat(endpoint.via()).containsExactly("OwnerService.register");
			});
			assertThat(analysis.tests()).extracting(t -> t.type() + "." + t.name())
				.containsExactly("OwnerServiceTest.registers");

			assertThat(analysis.packages()).extracting(PackageChange::name).containsExactly("shop.service", "shop.web");
			PackageChange services = analysis.packages().get(0);
			assertThat(services.changedTypes()).containsExactly("OwnerService");
			assertThat(services.dependents()).isEqualTo(1);
			assertThat(services.dependentPackages()).containsExactly("shop.jobs");

			assertThat(analysis.newViolations()).singleElement().satisfies(v -> {
				assertThat(v.rule()).isEqualTo("controller must not use repository");
				assertThat(v.violation().from().name()).isEqualTo("OwnerController");
				assertThat(v.violation().to().name()).isEqualTo("OwnerRepository");
			});
			assertThat(analysis.fixedViolations()).isEmpty();
			assertThat(analysis.newCycles()).isEmpty();

			// A branch that undoes it fixes the violation and removes the new method
			repo.checkout("feature/validation").branch("fix")
				.write("src/main/java/shop/web/OwnerController.java", CONTROLLER)
				.write("src/main/java/shop/service/OwnerService.java", SERVICE);
			repo.commit("Undo", "Ada");
			Analysis fix = changes.compare(source, "feature/validation", "fix").analysis();
			assertThat(fix.newViolations()).isEmpty();
			assertThat(fix.fixedViolations()).singleElement()
				.satisfies(v -> assertThat(v.rule()).isEqualTo("controller must not use repository"));
			assertThat(fix.methods()).extracting(m -> m.method().name() + ":" + m.change())
				.contains("count:removed", "register:modified");
			// A commit compared with itself changes nothing
			assertThat(changes.compare(source, "fix", "fix").analysis().files()).isEmpty();

			assertThatThrownBy(() -> changes.compare(source, null, "nope"))
				.isInstanceOf(GitRepositories.UnknownRefException.class);
		}
	}

	private static ChangeService service(Path cache) {
		RuleRepository rules = mock(RuleRepository.class);
		when(rules.find(anyLong())).thenReturn(Optional.empty());
		HotspotService hotspots = mock(HotspotService.class);
		when(hotspots.find(anyLong())).thenReturn(Optional.empty());
		return new ChangeService(new GitRepositories(mock(dev.codebase.assistant.source.SourceRepository.class), cache.toString()), rules, hotspots, 1000, 300_000);
	}

}
