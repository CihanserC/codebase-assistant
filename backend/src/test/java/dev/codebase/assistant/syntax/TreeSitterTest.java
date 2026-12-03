package dev.codebase.assistant.syntax;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import dev.codebase.assistant.graph.GraphBuilder.Node;
import dev.codebase.assistant.ingestion.CodeModel;
import dev.codebase.assistant.ingestion.chunking.ChunkingService;
import dev.codebase.assistant.ingestion.chunking.CodeChunk;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** A small project per language, read with tree-sitter: its types, their relations, its calls and its chunks. */
class TreeSitterTest {

	private static Map<String, String> files(String... pathsAndContents) {
		Map<String, String> files = new LinkedHashMap<>();
		for (int i = 0; i < pathsAndContents.length; i += 2) {
			files.put(pathsAndContents[i], pathsAndContents[i + 1]);
		}
		return files;
	}

	private static Set<String> nodes(CodeModel model) {
		return model.graph().nodes().stream().map(Node::fqn).collect(Collectors.toSet());
	}

	private static Set<String> edges(CodeModel model) {
		return model.graph().edges().stream().map(e -> e.from() + " -" + e.kind() + "-> " + e.to())
			.collect(Collectors.toSet());
	}

	private static Set<String> calls(CodeModel model) {
		return model.calls().calls().stream().map(c -> c.caller() + " -> " + c.callee()).collect(Collectors.toSet());
	}

	@Test
	void theNativeLibrariesLoadHere() {
		assertThat(TreeSitter.available()).isTrue();
		assertThat(TreeSitter.supports("a/b.go")).isTrue();
		assertThat(TreeSitter.supports("vendor/github.com/x/y.go")).isFalse();
		assertThat(TreeSitter.supports("a/b.java")).isFalse();
		assertThat(TreeSitter.language("lib/x.rb")).isEqualTo("ruby");
	}

	@Test
	void go() {
		CodeModel model = CodeModel.of(files(
				"internal/model/owner.go", """
						package model

						type Owner struct {
						    ID   int
						    Name string
						}
						""",
				"internal/repository/repository.go", """
						package repository

						import "github.com/acme/shop/internal/model"

						type OwnerRepository interface {
						    Save(o model.Owner) error
						}

						type MemoryRepository struct {
						    owners []model.Owner
						}

						func NewMemoryRepository() *MemoryRepository {
						    return &MemoryRepository{}
						}

						func (r *MemoryRepository) Save(o model.Owner) error {
						    r.owners = append(r.owners, o)
						    return nil
						}
						""",
				"internal/service/owner_service.go", """
						package service

						import (
						    "fmt"

						    "github.com/acme/shop/internal/model"
						    repo "github.com/acme/shop/internal/repository"
						)

						type base struct{}

						type OwnerService struct {
						    base
						    repo repo.OwnerRepository
						}

						func NewOwnerService(r repo.OwnerRepository) *OwnerService {
						    return &OwnerService{repo: r}
						}

						func (s *OwnerService) Register(o model.Owner) error {
						    fmt.Println("registering")
						    if !validate(o) {
						        return nil
						    }
						    return s.repo.Save(o)
						}
						""",
				"internal/service/validate.go", """
						package service

						import "github.com/acme/shop/internal/model"

						func validate(o model.Owner) bool {
						    return o.Name != ""
						}
						""",
				"cmd/shop/main.go", """
						package main

						import (
						    "github.com/acme/shop/internal/repository"
						    "github.com/acme/shop/internal/service"
						)

						func main() {
						    r := repository.NewMemoryRepository()
						    s := service.NewOwnerService(r)
						    s.Register(nil)
						}
						"""));

		assertThat(nodes(model)).contains("internal.model.Owner", "internal.repository.OwnerRepository",
				"internal.repository.MemoryRepository", "internal.service.OwnerService", "internal.service.base",
				"internal.service", "cmd.shop");
		Node service = model.graph().nodes().stream().filter(n -> n.fqn().equals("internal.service")).findFirst().orElseThrow();
		assertThat(service.kind()).isEqualTo("module");
		// The functions of both files of the package are one node
		assertThat(service.methodCount()).isEqualTo(2);

		assertThat(edges(model)).contains(
				// Through the alias "repo" and through the module path of the import
				"internal.service.OwnerService -uses-> internal.repository.OwnerRepository",
				"internal.service.OwnerService -uses-> internal.model.Owner",
				"internal.repository.MemoryRepository -uses-> internal.model.Owner",
				// An embedded type is extended
				"internal.service.OwnerService -extends-> internal.service.base");

		assertThat(calls(model)).contains(
				// A function of the package in another file
				"internal.service.OwnerService#Register(model.Owner) -> internal.service#validate(model.Owner)",
				// Through a field typed with an interface of another package
				"internal.service.OwnerService#Register(model.Owner) -> internal.repository.OwnerRepository#Save(model.Owner)",
				// A package-qualified function, and a method on what it returned
				"cmd.shop#main() -> internal.repository#NewMemoryRepository()",
				"cmd.shop#main() -> internal.service#NewOwnerService(repo.OwnerRepository)",
				"cmd.shop#main() -> internal.service.OwnerService#Register(model.Owner)");
		// The standard library is no part of the code
		assertThat(calls(model)).noneMatch(call -> call.contains("Println"));
		// Interfaces are implemented implicitly in Go: there is no "implements" to follow
		assertThat(edges(model)).noneMatch(edge -> edge.contains("-implements->"));
	}

	@Test
	void rust() {
		CodeModel model = CodeModel.of(files(
				"src/main.rs", """
						use crate::repository::MemoryRepository;
						use crate::service::OwnerService;

						fn main() {
						    let repo = MemoryRepository::new();
						    let service = OwnerService::new(Box::new(repo));
						    service.register(owner());
						}
						""",
				"src/model.rs", """
						pub struct Owner {
						    pub name: String,
						}
						""",
				"src/repository.rs", """
						use crate::model::Owner;

						pub trait OwnerRepository {
						    fn save(&self, owner: Owner);
						}

						pub struct MemoryRepository {
						    owners: Vec<Owner>,
						}

						impl MemoryRepository {
						    pub fn new() -> Self {
						        MemoryRepository { owners: Vec::new() }
						    }
						}

						impl OwnerRepository for MemoryRepository {
						    fn save(&self, owner: Owner) {}
						}
						""",
				"src/service/mod.rs", """
						use crate::model::Owner;
						use crate::repository::OwnerRepository;

						pub struct OwnerService {
						    repo: Box<dyn OwnerRepository>,
						}

						impl OwnerService {
						    pub fn new(repo: Box<dyn OwnerRepository>) -> Self {
						        OwnerService { repo }
						    }

						    pub fn register(&self, owner: Owner) {
						        if validate(&owner) {
						            self.repo.save(owner);
						        }
						    }
						}

						fn validate(owner: &Owner) -> bool {
						    true
						}
						"""));

		assertThat(nodes(model)).contains("model.Owner", "repository.OwnerRepository", "repository.MemoryRepository",
				"service.OwnerService", "service", "crate");
		assertThat(edges(model)).contains(
				"service.OwnerService -uses-> repository.OwnerRepository",
				"service.OwnerService -uses-> model.Owner",
				"repository.MemoryRepository -uses-> model.Owner",
				// impl Trait for Type
				"repository.MemoryRepository -implements-> repository.OwnerRepository");

		assertThat(calls(model)).contains(
				// A function of the same module
				"service.OwnerService#register(Owner) -> service#validate(Owner)",
				// Through a Box<dyn Trait> field
				"service.OwnerService#register(Owner) -> repository.OwnerRepository#save(Owner)",
				// An associated function, and a method on the value it returns (Self is the type)
				"crate#main() -> repository.MemoryRepository#new()",
				"crate#main() -> service.OwnerService#new(OwnerRepository)",
				"crate#main() -> service.OwnerService#register(Owner)");
	}

	@Test
	void php() {
		CodeModel model = CodeModel.of(files(
				"src/Model/Owner.php", """
						<?php
						namespace App\\Model;

						class Owner
						{
						    public function __construct(private string $name) {}
						}
						""",
				"src/Repository/OwnerRepository.php", """
						<?php
						namespace App\\Repository;

						use App\\Model\\Owner;

						interface OwnerRepository
						{
						    public function save(Owner $owner): void;
						}
						""",
				"src/Repository/DbOwnerRepository.php", """
						<?php
						namespace App\\Repository;

						use App\\Model\\Owner as O;

						class DbOwnerRepository implements OwnerRepository
						{
						    public function save(O $owner): void {}
						}
						""",
				"src/Service/OwnerService.php", """
						<?php
						namespace App\\Service;

						use App\\Model\\Owner;
						use App\\Repository\\OwnerRepository;

						class OwnerService
						{
						    public function __construct(private OwnerRepository $repo) {}

						    public function register(Owner $owner): void
						    {
						        $this->check($owner);
						        $this->repo->save($owner);
						        count([1]);
						    }

						    private function check(Owner $owner): bool
						    {
						        return true;
						    }
						}
						""",
				"src/Controller/OwnerController.php", """
						<?php
						namespace App\\Controller;

						use App\\Model\\Owner;
						use App\\Repository\\DbOwnerRepository;
						use App\\Service\\OwnerService;

						class OwnerController
						{
						    public function create(): void
						    {
						        $service = new OwnerService(new DbOwnerRepository());
						        $service->register(new Owner('x'));
						    }
						}
						"""));

		assertThat(nodes(model)).contains("App.Model.Owner", "App.Repository.OwnerRepository",
				"App.Repository.DbOwnerRepository", "App.Service.OwnerService", "App.Controller.OwnerController");
		assertThat(edges(model)).contains(
				"App.Repository.DbOwnerRepository -implements-> App.Repository.OwnerRepository",
				// Through a use statement, and through an alias of one
				"App.Service.OwnerService -uses-> App.Repository.OwnerRepository",
				"App.Service.OwnerService -uses-> App.Model.Owner",
				"App.Repository.DbOwnerRepository -uses-> App.Model.Owner",
				"App.Controller.OwnerController -uses-> App.Service.OwnerService");

		assertThat(calls(model)).contains(
				// (a method is named with its parameter types as written)
				"App.Service.OwnerService#register(Owner) -> App.Service.OwnerService#check(Owner)",
				// Through a field made by a promoted constructor parameter
				"App.Service.OwnerService#register(Owner) -> App.Repository.OwnerRepository#save(Owner)",
				"App.Controller.OwnerController#create() -> App.Service.OwnerService#<init>(OwnerRepository)",
				"App.Controller.OwnerController#create() -> App.Service.OwnerService#register(Owner)",
				"App.Controller.OwnerController#create() -> App.Model.Owner#<init>(?)");
		assertThat(calls(model)).noneMatch(call -> call.contains("#count"));
	}

	@Test
	void ruby() {
		CodeModel model = CodeModel.of(files(
				"app/models/owner.rb", """
						module Shop
						  class Owner
						    def initialize(name)
						      @name = name
						    end
						  end
						end
						""",
				"app/repositories/owner_repository.rb", """
						module Shop
						  module Auditable
						    def audit(owner)
						    end
						  end

						  class OwnerRepository
						    include Auditable

						    def save(owner)
						      audit(owner)
						    end
						  end
						end
						""",
				"app/services/owner_service.rb", """
						module Shop
						  class OwnerService < BaseService
						    def initialize
						      @repo = OwnerRepository.new
						    end

						    def register(owner)
						      validate(owner)
						      @repo.save(owner)
						      puts owner
						    end

						    def validate(owner)
						      Owner.new('x')
						    end
						  end
						end
						""",
				"app/controllers/owners_controller.rb", """
						class OwnersController < ApplicationController
						  def create
						    service = Shop::OwnerService.new
						    service.register(Shop::Owner.new('a'))
						  end
						end
						"""));

		assertThat(nodes(model)).contains("Shop.Owner", "Shop.OwnerRepository", "Shop.OwnerService",
				"Shop.Auditable", "OwnersController");
		// A namespace is no node
		assertThat(nodes(model)).doesNotContain("Shop");
		assertThat(edges(model)).contains(
				// Constants are looked up in the modules around the class
				"Shop.OwnerService -uses-> Shop.OwnerRepository",
				"Shop.OwnerService -uses-> Shop.Owner",
				"Shop.OwnerRepository -implements-> Shop.Auditable",
				"OwnersController -uses-> Shop.OwnerService");

		assertThat(calls(model)).contains(
				"Shop.OwnerService#register(?) -> Shop.OwnerService#validate(?)",
				// Through a field made by OwnerRepository.new
				"Shop.OwnerService#register(?) -> Shop.OwnerRepository#save(?)",
				"Shop.OwnerService#<init>() -> Shop.OwnerRepository#<init>(…)",
				// A mixin's method
				"Shop.OwnerRepository#save(?) -> Shop.Auditable#audit(?)",
				"OwnersController#create() -> Shop.OwnerService#<init>()",
				"OwnersController#create() -> Shop.OwnerService#register(?)");
		assertThat(calls(model)).noneMatch(call -> call.contains("#puts"));
	}

	@Test
	void swift() {
		CodeModel model = CodeModel.of(files(
				"Sources/Core/Owner.swift", """
						struct Owner {
						    var name: String
						}
						""",
				"Sources/Core/OwnerRepository.swift", """
						protocol OwnerRepository {
						    func save(_ owner: Owner)
						}
						""",
				"Sources/Core/MemoryRepository.swift", """
						final class MemoryRepository: OwnerRepository {
						    func save(_ owner: Owner) {}
						}

						extension MemoryRepository {
						    func count() -> Int { 0 }
						}
						""",
				"Sources/Core/OwnerService.swift", """
						class OwnerService: BaseService, Greeter {
						    let repo: OwnerRepository

						    init(repo: OwnerRepository) {
						        self.repo = repo
						    }

						    func register(_ owner: Owner) {
						        validate(owner)
						        repo.save(owner)
						        print(owner)
						    }
						}
						""",
				"Sources/Core/Helpers.swift", """
						func validate(_ owner: Owner) -> Bool {
						    return true
						}
						""",
				"Sources/App/App.swift", """
						import Core

						class App {
						    func run() {
						        let service = OwnerService(repo: MemoryRepository())
						        service.register(Owner(name: "x"))
						    }
						}
						"""));

		assertThat(nodes(model)).contains("Core.Owner", "Core.OwnerRepository", "Core.MemoryRepository",
				"Core.OwnerService", "Core", "App.App");
		assertThat(edges(model)).contains(
				// Swift does not tell a superclass from a protocol: the first name of a class is its superclass
				"Core.MemoryRepository -extends-> Core.OwnerRepository",
				"Core.OwnerService -uses-> Core.OwnerRepository",
				"Core.OwnerService -uses-> Core.Owner",
				// Through "import Core"
				"App.App -uses-> Core.OwnerService");
		// An extension is no type of its own: its methods are the type's
		assertThat(model.graph().nodes().stream().filter(n -> n.fqn().equals("Core.MemoryRepository")).findFirst()
			.orElseThrow().methodCount()).isEqualTo(1);
		assertThat(model.calls().methods()).anySatisfy(m -> assertThat(m.id()).isEqualTo("Core.MemoryRepository#count()"));

		assertThat(calls(model)).contains(
				// A function of the package in another file
				"Core.OwnerService#register(Owner) -> Core#validate(Owner)",
				// Through a property typed with a protocol
				"Core.OwnerService#register(Owner) -> Core.OwnerRepository#save(Owner)",
				"App.App#run() -> Core.OwnerService#<init>(OwnerRepository)",
				"App.App#run() -> Core.OwnerService#register(Owner)");
		assertThat(calls(model)).noneMatch(call -> call.contains("#print"));
	}

	@Test
	void overloadsTheSourceCannotTellApartDoNotOverrideTwice() {
		CodeModel model = CodeModel.of(files(
				"Sources/Net/Monitor.swift", """
						protocol Monitor {
						    func urlSession(_ session: Session, task: Task)
						}

						class Composite: Monitor {
						    func urlSession(_ session: Session, task: Task) {}
						    func urlSession(_ session: Session, didFinish task: Task) {}
						}
						"""));

		// Two methods of Composite have the same name and the same types: one id, one override
		assertThat(model.calls().overrides()).doesNotHaveDuplicates();
	}

	@Test
	void textBeforeADeclarationIsMeasuredInBytesNotCharacters() {
		CodeModel model = CodeModel.of(files("pkg/names.go", """
				package pkg

				// Çağrı grafiği: ünïcödé ✓
				var greeting = "héllo wörld ✓"

				type Ünite struct {
				    İsim string
				}

				type Next struct {
				    u Ünite
				}
				"""));

		assertThat(nodes(model)).contains("pkg.Ünite", "pkg.Next");
		assertThat(edges(model)).contains("pkg.Next -uses-> pkg.Ünite");
	}

	@Test
	void aFileThatDoesNotParseGivesWhatIsReadable() {
		Reading reading = TreeSitter.read("broken/broken.go", "package broken\n\ntype A struct {\n\nfunc (((\n");

		assertThat(reading.types()).extracting(t -> t.name()).doesNotContain("B");
		assertThat(TreeSitter.read("empty.rb", "").types()).isEmpty();
		assertThat(TreeSitter.read("notes.txt", "x").types()).isEmpty();
	}

	@Test
	void declarationsBecomeChunksWithTheirComments() {
		String go = """
				package service

				import "fmt"

				// OwnerService keeps the owners.
				type OwnerService struct{}

				// Register adds an owner.
				func (s *OwnerService) Register(name string) {
				    fmt.Println(name)
				}

				func helper() {}
				""";
		List<CodeChunk> chunks = new ChunkingService().chunk("service/owner.go", go);

		assertThat(chunks).extracting(CodeChunk::symbol).containsExactly(null, "OwnerService", "OwnerService.Register", "helper");
		assertThat(chunks).extracting(CodeChunk::type).containsOnly("go");
		CodeChunk register = chunks.get(2);
		assertThat(register.content()).startsWith("// Register adds an owner.").contains("fmt.Println(name)");
		assertThat(register.startLine()).isEqualTo(8);
		assertThat(register.endLine()).isEqualTo(11);
		// The package clause and the imports are kept, in a chunk of their own
		assertThat(chunks.get(0).content()).contains("package service").contains("import \"fmt\"");
	}

	@Test
	void aLargeTypeIsAnOutlineAndOneChunkPerMethod() {
		StringBuilder php = new StringBuilder("<?php\nnamespace App;\n\nclass Big\n{\n");
		for (int i = 0; i < 30; i++) {
			php.append("    public function method").append(i).append("(int $x): int\n    {\n")
				.append("        // a comment that makes the method longer than a line or two\n")
				.append("        return $x + ").append(i).append(";\n    }\n\n");
		}
		php.append("}\n");

		List<CodeChunk> chunks = new ChunkingService().chunk("src/Big.php", php.toString());

		assertThat(chunks).extracting(CodeChunk::symbol).contains("Big (outline)", "Big#method0", "Big#method29");
		CodeChunk outline = chunks.stream().filter(c -> "Big (outline)".equals(c.symbol())).findFirst().orElseThrow();
		assertThat(outline.content()).contains("public function method7(int $x): int …")
			.doesNotContain("return $x + 7;");
		assertThat(chunks).allSatisfy(chunk -> assertThat(chunk.content().length()).isLessThanOrEqualTo(2500));
		CodeChunk method3 = chunks.stream().filter(c -> "Big#method3".equals(c.symbol())).findFirst().orElseThrow();
		assertThat(method3.content()).contains("return $x + 3;").doesNotContain("return $x + 4;");
	}

	@Test
	void everyOtherLanguageIsChunkedByItsDeclarations() {
		ChunkingService chunking = new ChunkingService();

		assertThat(chunking.chunk("src/lib.rs", """
				pub struct Owner { name: String }

				impl Owner {
				    pub fn new() -> Self { Owner { name: String::new() } }
				}

				fn helper() {}
				""")).extracting(CodeChunk::symbol).containsExactly("Owner", "impl Owner", "helper");
		assertThat(chunking.chunk("app/models/owner.rb", """
				module Shop
				  class Owner
				    def name
				      @name
				    end
				  end
				end
				""")).extracting(CodeChunk::symbol).contains("Owner");
		assertThat(chunking.chunk("Sources/Core/Owner.swift", """
				import Foundation

				struct Owner {
				    var name: String
				}

				extension Owner {
				    func shout() {}
				}
				""")).extracting(CodeChunk::symbol).contains("Owner", "extension Owner");
	}

}
