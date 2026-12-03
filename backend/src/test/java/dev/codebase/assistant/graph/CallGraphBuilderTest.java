package dev.codebase.assistant.graph;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import dev.codebase.assistant.graph.CallGraphBuilder.Call;
import dev.codebase.assistant.graph.CallGraphBuilder.CallGraph;
import dev.codebase.assistant.graph.CallGraphBuilder.Method;
import dev.codebase.assistant.graph.CallGraphBuilder.MethodOverride;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CallGraphBuilderTest {

	private static final Map<String, String> FILES = Map.of("src/main/java/shop/web/OwnerController.java", """
			package shop.web;

			import java.util.List;
			import shop.owner.Owner;
			import shop.owner.OwnerRepository;
			import shop.owner.OwnerService;
			import shop.util.Names;

			public class OwnerController {

			    private final OwnerService service;

			    private final OwnerRepository owners;

			    public OwnerController(OwnerService service, OwnerRepository owners) {
			        this.service = service;
			        this.owners = owners;
			    }

			    public String create(Owner owner) {
			        String name = Names.clean(owner.getName());
			        service.register(owner);
			        owners.save(owner);
			        return name;
			    }

			    public List<String> names() {
			        return service.all().stream().map(Owner::getName).toList();
			    }

			    public String first() {
			        // A chained call: the type of service.find(...) is Owner
			        return service.find("a").getName();
			    }

			    public Owner fresh() {
			        var owner = new Owner("x");
			        owner.rename("y");
			        return owner;
			    }

			    class Helper {
			        void help() {
			            first();
			        }
			    }
			}
			""", "src/main/java/shop/owner/Owner.java", """
			package shop.owner;

			public class Owner extends Person {
			    private String name;
			    public Owner(String name) { super(name); this.name = name; }
			    public String getName() { return name; }
			    public void rename(String name) { this.name = name; touch(); }
			}
			""", "src/main/java/shop/owner/Person.java", """
			package shop.owner;

			public abstract class Person {
			    protected Person(String name) { }
			    protected void touch() { }
			}
			""", "src/main/java/shop/owner/OwnerService.java", """
			package shop.owner;

			import java.util.List;

			public interface OwnerService {
			    void register(Owner owner);
			    List<Owner> all();
			    Owner find(String name);
			}
			""", "src/main/java/shop/owner/DefaultOwnerService.java", """
			package shop.owner;

			import java.util.List;

			class DefaultOwnerService implements OwnerService {
			    private final OwnerRepository owners;
			    DefaultOwnerService(OwnerRepository owners) { this.owners = owners; }
			    public void register(Owner owner) { owners.save(owner); }
			    public List<Owner> all() { return owners.findAll(); }
			    public Owner find(String name) { return owners.findByName(name); }
			}
			""", "src/main/java/shop/owner/OwnerRepository.java", """
			package shop.owner;

			import org.springframework.data.jpa.repository.JpaRepository;

			public interface OwnerRepository extends JpaRepository<Owner, Long> {
			    Owner findByName(String name);
			}
			""", "src/main/java/shop/util/Names.java", """
			package shop.util;

			public final class Names {
			    public static String clean(String name) { return name.trim(); }
			}
			""", "src/test/java/shop/web/OwnerControllerTest.java", """
			package shop.web;

			class OwnerControllerTest {
			    void creates() {
			        new OwnerController(null, null).create(null);
			    }
			}
			""");

	private static CallGraph graph;

	private static Map<String, Method> methods;

	@BeforeAll
	static void build() {
		GraphBuilder types = new GraphBuilder();
		JavaGraphExtractor typeExtractor = new JavaGraphExtractor();
		FILES.forEach((path, content) -> types.add(typeExtractor.extract(path, content)));
		types.build();
		CallGraphBuilder calls = new CallGraphBuilder(types);
		JavaCallExtractor callExtractor = new JavaCallExtractor();
		FILES.forEach((path, content) -> calls.add(callExtractor.extract(path, content)));
		graph = calls.build();
		methods = graph.methods().stream().collect(Collectors.toMap(Method::id, m -> m));
	}

	@Test
	void callsOnFieldsStaticCallsAndLibraryMethodsOfRepositoryTypes() {
		assertThat(callees("shop.web.OwnerController#create(Owner)")).containsExactlyInAnyOrder(
				"shop.util.Names#clean(String)", "shop.owner.Owner#getName()", "shop.owner.OwnerService#register(Owner)",
				// Inherited from JpaRepository: a method of OwnerRepository that is not in the source
				"shop.owner.OwnerRepository#save(?)");
		Method save = methods.get("shop.owner.OwnerRepository#save(?)");
		assertThat(save.declared()).isFalse();
		assertThat(save.path()).isEqualTo("src/main/java/shop/owner/OwnerRepository.java");
		// String.trim() is a library type's method: not in the graph
		assertThat(callees("shop.util.Names#clean(String)")).isEmpty();
	}

	@Test
	void chainsReferencesConstructorsAndVar() {
		assertThat(callees("shop.web.OwnerController#first()")).containsExactlyInAnyOrder(
				"shop.owner.OwnerService#find(String)", "shop.owner.Owner#getName()");
		assertThat(callees("shop.web.OwnerController#names()")).containsExactlyInAnyOrder(
				"shop.owner.OwnerService#all()", "shop.owner.Owner#getName()");
		assertThat(callees("shop.web.OwnerController#fresh()")).containsExactlyInAnyOrder(
				"shop.owner.Owner#<init>(String)", "shop.owner.Owner#rename(String)");
	}

	@Test
	void superAndInheritedMethodsAndNestedTypes() {
		assertThat(callees("shop.owner.Owner#<init>(String)")).containsExactly("shop.owner.Person#<init>(String)");
		assertThat(callees("shop.owner.Owner#rename(String)")).containsExactly("shop.owner.Person#touch()");
		assertThat(callees("shop.web.OwnerController.Helper#help()")).containsExactly("shop.web.OwnerController#first()");
	}

	@Test
	void implementationsOverrideTheInterface() {
		assertThat(graph.overrides()).contains(
				new MethodOverride("shop.owner.DefaultOwnerService#register(Owner)", "shop.owner.OwnerService#register(Owner)"),
				new MethodOverride("shop.owner.DefaultOwnerService#find(String)", "shop.owner.OwnerService#find(String)"));
		assertThat(callees("shop.owner.DefaultOwnerService#find(String)"))
			.containsExactly("shop.owner.OwnerRepository#findByName(String)");
	}

	@Test
	void testsAreMarked() {
		assertThat(methods.get("shop.web.OwnerControllerTest#creates()").test()).isTrue();
		assertThat(callees("shop.web.OwnerControllerTest#creates()")).containsExactlyInAnyOrder(
				"shop.web.OwnerController#<init>(OwnerService, OwnerRepository)", "shop.web.OwnerController#create(Owner)");
		assertThat(methods.get("shop.web.OwnerController#create(Owner)").startLine()).isEqualTo(20);
	}

	private static List<String> callees(String caller) {
		assertThat(methods).containsKey(caller);
		return graph.calls().stream().filter(call -> call.caller().equals(caller)).map(Call::callee).toList();
	}

}
