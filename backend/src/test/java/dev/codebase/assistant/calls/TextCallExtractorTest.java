package dev.codebase.assistant.calls;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import dev.codebase.assistant.graph.CallGraphBuilder;
import dev.codebase.assistant.graph.CallGraphBuilder.Call;
import dev.codebase.assistant.graph.CallGraphBuilder.CallGraph;
import dev.codebase.assistant.graph.CallGraphBuilder.MethodOverride;
import dev.codebase.assistant.graph.GraphBuilder;
import dev.codebase.assistant.graph.GraphExtractors;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The call graph of a small project per language, read from the text and resolved like Java's. */
class TextCallExtractorTest {

	@Test
	void typescript() {
		CallGraph graph = build(Map.of("src/owners/owners.controller.ts", """
				import { Controller, Get, Post, Body } from '@nestjs/common';
				import { OwnersService } from './owners.service';
				import { normalize } from '../util/names';

				@Controller('owners')
				export class OwnersController {
				  constructor(private readonly ownersService: OwnersService) {}

				  @Post()
				  async create(@Body() body: CreateOwner): Promise<string> {
				    const name = normalize(body.name);
				    const owner = await this.ownersService.create(name);
				    return owner.describe();
				  }

				  @Get()
				  findAll() {
				    return this.ownersService.findAll().map((o) => o.describe());
				  }
				}
				""", "src/owners/owners.service.ts", """
				import { Owner } from './owner';
				import { OwnerRepository } from './owner.repository';

				export class OwnersService {
				  private readonly repository = new OwnerRepository();

				  async create(name: string): Promise<Owner> {
				    const owner = new Owner(name);
				    await this.repository.save(owner);
				    return owner;
				  }

				  findAll(): Owner[] {
				    return this.repository.all();
				  }
				}
				""", "src/owners/owner.ts", """
				export class Owner {
				  constructor(private name: string) {}

				  describe(): string {
				    return format(this.name);
				  }
				}

				function format(name: string): string {
				  return name.toUpperCase();
				}
				""", "src/owners/owner.repository.ts", """
				import { Owner } from './owner';

				export class OwnerRepository {
				  private owners: Owner[] = [];

				  async save(owner: Owner): Promise<void> {
				    this.owners.push(owner);
				  }

				  all(): Owner[] {
				    return this.owners;
				  }
				}
				""", "src/util/names.ts", """
				export function normalize(name: string): string {
				  return name.trim();
				}
				""", "src/util/useOwners.ts", """
				import { ownerStore } from './ownerStore';

				export function useOwners() {
				  const owners = ownerStore.getState().owners;
				  return owners.length;
				}
				""", "src/util/ownerStore.ts", """
				export const ownerStore = createStore(() => ({
				  owners: [],
				}));
				""", "src/app.ts", """
				import { useOwners } from './util/useOwners';
				import { normalize } from './util/names';

				export function render() {
				  return useOwners();
				}

				export const label = (name: string): string => normalize(name);
				"""));

		// An arrow function on one line is a function too
		assertThat(callees(graph, "src.app#label(string)")).containsExactly("src.util.names#normalize(string)");

		// A file named like the function it holds: the call is to the function, not to a constructor
		assertThat(callees(graph, "src.app#render()")).containsExactly("src.util.useOwners#useOwners()");
		// getState is the store's, a value the module exports: not a method of the module
		assertThat(callees(graph, "src.util.useOwners#useOwners()")).isEmpty();
		assertThat(graph.methods()).noneMatch(method -> method.id().contains("ownerStore#"));

		assertThat(callees(graph, "src.owners.owners.controller.OwnersController#create(CreateOwner)"))
			.containsExactlyInAnyOrder("src.util.names#normalize(string)",
					"src.owners.owners.service.OwnersService#create(string)",
					// Promise<Owner> is unwrapped: the awaited value is an Owner
					"src.owners.owner.Owner#describe()");
		assertThat(callees(graph, "src.owners.owners.service.OwnersService#create(string)")).containsExactlyInAnyOrder(
				"src.owners.owner.Owner#<init>(string)", "src.owners.owner.repository.OwnerRepository#save(Owner)");
		assertThat(callees(graph, "src.owners.owners.service.OwnersService#findAll()"))
			.containsExactly("src.owners.owner.repository.OwnerRepository#all()");
		// A function of the class's own module, which has no node of its own
		assertThat(callees(graph, "src.owners.owner.Owner#describe()")).containsExactly("src.owners.owner#format(string)");
		// findAll returns Owner[]: map is an array's, and the lambda's o has no written type
		assertThat(callees(graph, "src.owners.owners.controller.OwnersController#findAll()"))
			.containsExactly("src.owners.owners.service.OwnersService#findAll()");
	}

	@Test
	void python() {
		CallGraph graph = build(Map.of("app/main.py", """
				from fastapi import FastAPI
				from app.services import create_owner
				import app.repository as repository

				app = FastAPI()

				@app.post("/owners")
				def add_owner(name: str):
				    owner = create_owner(name)
				    return repository.count()
				""", "app/services.py", """
				from app.models import Owner
				from app.repository import OwnerRepository


				def create_owner(name: str) -> Owner:
				    owner = Owner(name)
				    OwnerRepository().save(owner)
				    return owner
				""", "app/models.py", """
				class Base:
				    def __init__(self):
				        self.id = None

				    def touch(self):
				        pass


				class Owner(Base):
				    def __init__(self, name: str):
				        super().__init__()
				        self.name = name

				    def rename(self, name: str):
				        self.name = name
				        self.touch()
				""", "app/repository.py", """
				from app.models import Owner


				class OwnerRepository:
				    def __init__(self, store: Store = None):
				        self.store = store

				    def save(self, owner: Owner):
				        self.store.put(owner)
				        owner.rename(owner.name)


				class Store:
				    def put(self, item):
				        pass


				def count() -> int:
				    return 0
				"""));

		assertThat(callees(graph, "app.main#add_owner(str)")).containsExactlyInAnyOrder("app.services#create_owner(str)",
				// A module imported under a name, whose functions live next to its classes
				"app.repository#count()");
		assertThat(callees(graph, "app.services#create_owner(str)")).containsExactlyInAnyOrder(
				"app.models.Owner#<init>(str)", "app.repository.OwnerRepository#<init>(Store)",
				"app.repository.OwnerRepository#save(Owner)");
		assertThat(callees(graph, "app.repository.OwnerRepository#save(Owner)"))
			.containsExactlyInAnyOrder("app.repository.Store#put(any)", "app.models.Owner#rename(str)");
		assertThat(callees(graph, "app.models.Owner#<init>(str)")).containsExactly("app.models.Base#<init>()");
		assertThat(callees(graph, "app.models.Owner#rename(str)")).containsExactly("app.models.Base#touch()");
	}

	@Test
	void kotlin() {
		CallGraph graph = build(Map.of("src/main/kotlin/shop/OwnerController.kt", """
				package shop

				class OwnerController(private val service: OwnerService) {

				    fun create(name: String): String {
				        val owner = Owner(name)
				        service.register(owner)
				        return service.find(name)?.describe() ?: ""
				    }

				    fun count(): Int = service.all().size
				}
				""", "src/main/kotlin/shop/OwnerService.kt", """
				package shop

				interface OwnerService {
				    fun register(owner: Owner)
				    fun find(name: String): Owner?
				    fun all(): List<Owner>
				}

				class DefaultOwnerService(private val repository: OwnerRepository) : OwnerService {
				    override fun register(owner: Owner) {
				        repository.save(owner)
				    }

				    override fun find(name: String): Owner? = repository.byName(name)

				    override fun all(): List<Owner> = repository.all()
				}
				""", "src/main/kotlin/shop/OwnerRepository.kt", """
				package shop

				class OwnerRepository {
				    fun save(owner: Owner) {
				    }

				    fun byName(name: String): Owner? {
				        return null
				    }

				    fun all(): List<Owner> {
				        return listOf()
				    }
				}
				""", "src/main/kotlin/shop/Owner.kt", """
				package shop

				class Owner(val name: String) {
				    fun describe(): String {
				        return name
				    }
				}
				"""));

		assertThat(callees(graph, "shop.OwnerController#create(String)")).containsExactlyInAnyOrder(
				"shop.Owner#<init>(…)", "shop.OwnerService#register(Owner)", "shop.OwnerService#find(String)",
				// find returns Owner? : the chain goes on to Owner.describe
				"shop.Owner#describe()");
		assertThat(callees(graph, "shop.OwnerController#count()")).containsExactly("shop.OwnerService#all()");
		assertThat(callees(graph, "shop.DefaultOwnerService#find(String)"))
			.containsExactly("shop.OwnerRepository#byName(String)");
		assertThat(graph.overrides()).contains(
				new MethodOverride("shop.DefaultOwnerService#register(Owner)", "shop.OwnerService#register(Owner)"));
	}

	@Test
	void csharp() {
		CallGraph graph = build(Map.of("src/Shop/Controllers/OwnersController.cs", """
				using Shop.Models;
				using Shop.Services;

				namespace Shop.Controllers
				{
				    [ApiController]
				    public class OwnersController : ControllerBase
				    {
				        private readonly IOwnerService _service;

				        public OwnersController(IOwnerService service)
				        {
				            _service = service;
				        }

				        [HttpPost]
				        public async Task<IActionResult> Create(string name)
				        {
				            var owner = new Owner(name);
				            var saved = await _service.RegisterAsync(owner);
				            return Ok(saved.Describe());
				        }
				    }
				}
				""", "src/Shop/Services/OwnerService.cs", """
				using Shop.Models;

				namespace Shop.Services
				{
				    public interface IOwnerService
				    {
				        Task<Owner> RegisterAsync(Owner owner);
				    }

				    public class OwnerService : IOwnerService
				    {
				        public async Task<Owner> RegisterAsync(Owner owner)
				        {
				            owner.Touch();
				            return owner;
				        }
				    }
				}
				""", "src/Shop/Models/Owner.cs", """
				namespace Shop.Models
				{
				    public class Entity
				    {
				        public virtual void Touch()
				        {
				        }
				    }

				    public class Owner : Entity
				    {
				        public Owner(string name)
				        {
				        }

				        public string Describe()
				        {
				            return Format();
				        }

				        private string Format()
				        {
				            return "owner";
				        }

				        public override void Touch()
				        {
				            base.Touch();
				        }
				    }
				}
				"""));

		assertThat(callees(graph, "Shop.Controllers.OwnersController#Create(string)")).containsExactlyInAnyOrder(
				"Shop.Models.Owner#<init>(string)", "Shop.Services.IOwnerService#RegisterAsync(Owner)",
				// Task<Owner> is unwrapped
				"Shop.Models.Owner#Describe()");
		assertThat(callees(graph, "Shop.Services.OwnerService#RegisterAsync(Owner)"))
			.containsExactly("Shop.Models.Owner#Touch()");
		assertThat(callees(graph, "Shop.Models.Owner#Touch()")).containsExactly("Shop.Models.Entity#Touch()");
		assertThat(callees(graph, "Shop.Models.Owner#Describe()")).containsExactly("Shop.Models.Owner#Format()");
		assertThat(graph.overrides()).contains(new MethodOverride("Shop.Services.OwnerService#RegisterAsync(Owner)",
				"Shop.Services.IOwnerService#RegisterAsync(Owner)"));
	}

	@Test
	void signaturesStayOnOneLine() {
		assertThat(TextCallExtractor.signatureType("{\n  car: Car;\n  parts: Record<string, string>;\n}")).isEqualTo("object");
		assertThat(TextCallExtractor.signatureType("(owner: Owner) => void")).isEqualTo("function");
		assertThat(TextCallExtractor.signatureType("number |\n   null")).isEqualTo("number | null");
		assertThat(TextCallExtractor.signatureType("")).isEqualTo("any");
	}

	private static CallGraph build(Map<String, String> files) {
		Map<String, String> sorted = new TreeMap<>(files);
		GraphExtractors extractors = new GraphExtractors();
		GraphBuilder types = new GraphBuilder();
		sorted.forEach((path, content) -> types.add(extractors.extract(path, content)));
		types.build();
		CallGraphBuilder calls = new CallGraphBuilder(types);
		TextCallExtractor extractor = new TextCallExtractor();
		sorted.forEach((path, content) -> calls.add(extractor.extract(path, content, extractors.extract(path, content))));
		return calls.build();
	}

	private static List<String> callees(CallGraph graph, String caller) {
		assertThat(graph.methods()).as("methods").anySatisfy(method -> assertThat(method.id()).isEqualTo(caller));
		return graph.calls().stream().filter(call -> call.caller().equals(caller)).map(Call::callee).toList();
	}

}
