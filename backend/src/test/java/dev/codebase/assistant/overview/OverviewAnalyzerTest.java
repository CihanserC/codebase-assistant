package dev.codebase.assistant.overview;

import java.util.List;

import dev.codebase.assistant.overview.Overview.Endpoint;
import dev.codebase.assistant.overview.Overview.Entity;
import dev.codebase.assistant.overview.Overview.Relation;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class OverviewAnalyzerTest {

	private static String endpoint(Endpoint e) {
		return e.method() + " " + e.path() + " -> " + e.handler();
	}

	@Test
	void springControllerWithClassPrefix() {
		String source = """
				package com.shop;

				@RestController
				@RequestMapping("/api/orders")
				public class OrderController {

				    @GetMapping
				    public List<Order> list() { return List.of(); }

				    @GetMapping("/{id}")
				    @ResponseStatus(HttpStatus.OK)
				    public Order get(@PathVariable long id) { return null; }

				    @PostMapping(value = "/", produces = "application/json")
				    public Order create(@RequestBody Order order) { return order; }

				    @RequestMapping(path = {"/a", "/b"}, method = RequestMethod.DELETE)
				    public void remove() {}
				}
				""";

		List<Endpoint> endpoints = new EndpointExtractor().extract("src/main/java/com/shop/OrderController.java", source);

		assertThat(endpoints).extracting(OverviewAnalyzerTest::endpoint)
			.containsExactly("GET /api/orders -> OrderController#list", "GET /api/orders/{id} -> OrderController#get",
					"POST /api/orders -> OrderController#create", "DELETE /api/orders/a -> OrderController#remove",
					"DELETE /api/orders/b -> OrderController#remove");
		assertThat(endpoints.get(1).line()).isEqualTo(10);
	}

	@Test
	void scriptAndPythonAndDotnetRoutes() {
		EndpointExtractor extractor = new EndpointExtractor();

		assertThat(extractor.extract("server/routes.js", """
				const router = express.Router()
				router.get('/users/:id', getUser)
				app.post("/login", login)
				const data = await axios.get('/external')
				cache.get('/key')
				""")).extracting(OverviewAnalyzerTest::endpoint)
			.containsExactly("GET /users/:id -> routes", "POST /login -> routes");

		assertThat(extractor.extract("src/cats.controller.ts", """
				@Controller('cats')
				export class CatsController {
				  @Get(':id')
				  findOne(@Param('id') id: string) {}

				  @Post()
				  async create(@Body() dto: CreateCatDto) {}
				}
				""")).extracting(OverviewAnalyzerTest::endpoint)
			.containsExactly("GET /cats/:id -> CatsController#findOne", "POST /cats -> CatsController#create");

		assertThat(extractor.extract("app/api.py", """
				router = APIRouter(prefix="/items")

				@router.get("/{item_id}")
				async def read_item(item_id: int):
				    return {}

				@app.route("/health", methods=["GET", "HEAD"])
				def health():
				    return "ok"
				""")).extracting(OverviewAnalyzerTest::endpoint)
			.containsExactly("GET /items/{item_id} -> api#read_item", "GET /health -> api#health",
					"HEAD /health -> api#health");

		assertThat(extractor.extract("Controllers/OrdersController.cs", """
				[ApiController]
				[Route("api/[controller]")]
				public class OrdersController : ControllerBase
				{
				    [HttpGet("{id}")]
				    public async Task<ActionResult<Order>> Get(int id) => Ok();

				    [HttpPost]
				    public IActionResult Create(Order order) => Ok();
				}
				""")).extracting(OverviewAnalyzerTest::endpoint)
			.containsExactly("GET /api/Orders/{id} -> OrdersController#Get", "POST /api/Orders -> OrdersController#Create");
	}

	@Test
	void wordsInCommentsAreNotTakenForDeclarations() {
		String source = """
				@Controller
				class VisitController {

				    /**
				     * Called before each request: this class always loads the pet first.
				     */
				    @ModelAttribute("visit")
				    public Visit loadPetWithVisit() { return null; }

				    // @GetMapping("/commented-out")
				    @GetMapping("/owners/{ownerId}/pets/{petId}/visits/new")
				    public String initNewVisitForm() { return "form"; }
				}
				""";

		assertThat(new EndpointExtractor().extract("owner/VisitController.java", source))
			.extracting(OverviewAnalyzerTest::endpoint)
			.containsExactly("GET /owners/{ownerId}/pets/{petId}/visits/new -> VisitController#initNewVisitForm");
	}

	@Test
	void aTableDefinedForSeveralDatabasesIsListedOnce() {
		OverviewAnalyzer analyzer = new OverviewAnalyzer();
		analyzer.add("db/h2/schema.sql", "CREATE TABLE owners (id INTEGER);");
		analyzer.add("db/mysql/schema.sql", "CREATE TABLE owners (id INT, last_name VARCHAR(30));");

		assertThat(analyzer.build().entities()).singleElement()
			.satisfies(owners -> assertThat(owners.path()).isEqualTo("db/mysql/schema.sql"));
	}

	@Test
	void testFilesHaveNoEndpoints() {
		assertThat(new EndpointExtractor().extract("src/test/java/OrderControllerTests.java",
				"@GetMapping(\"/x\") public void x() {}")).isEmpty();
	}

	@Test
	void jpaEntitiesWithRelationsAndSuperclasses() {
		String owner = """
				@Entity
				@Table(name = "owners")
				public class Owner extends Person {
				    private static final long serialVersionUID = 1L;
				    @Column private String address;
				    @OneToMany(cascade = CascadeType.ALL)
				    private Set<Pet> pets = new HashSet<>();
				    @Transient private String cached;
				}
				""";
		String base = """
				@MappedSuperclass
				public class BaseEntity { @Id private Integer id; }
				""";

		EntityExtractor extractor = new EntityExtractor();
		List<Entity> entities = new java.util.ArrayList<>(extractor.extract("owner/Owner.java", owner));
		entities.addAll(extractor.extract("model/BaseEntity.java", base));

		assertThat(entities).extracting(Entity::name, Entity::table, Entity::kind)
			.containsExactly(tuple("Owner", "owners", "jpa"), tuple("BaseEntity", null, "mapped-superclass"));
		assertThat(entities.get(0).fields()).extracting("name").containsExactly("address", "pets");
		assertThat(entities.get(0).relations()).containsExactly(new Relation(null, "Person", "extends"),
				new Relation("pets", "Pet", "one-to-many"));
	}

	@Test
	void sqlDjangoAndPrismaModels() {
		EntityExtractor extractor = new EntityExtractor();

		List<Entity> sql = extractor.extract("db/schema.sql", """
				-- owners and their pets
				CREATE TABLE IF NOT EXISTS owners (id INTEGER PRIMARY KEY, last_name VARCHAR(30));
				CREATE TABLE pets (
				  id INTEGER PRIMARY KEY,
				  owner_id INTEGER REFERENCES owners(id),
				  type_id INTEGER,
				  CONSTRAINT fk_type FOREIGN KEY (type_id) REFERENCES types (id)
				);
				""");
		assertThat(sql).extracting(Entity::name).containsExactly("owners", "pets");
		assertThat(sql.get(1).fields()).extracting("name").containsExactly("id", "owner_id", "type_id");
		assertThat(sql.get(1).relations()).containsExactly(new Relation("owner_id", "owners", "foreign-key"),
				new Relation("type_id", "types", "foreign-key"));

		List<Entity> django = extractor.extract("shop/models.py", """
				class Order(models.Model):
				    customer = models.ForeignKey('Customer', on_delete=models.CASCADE)
				    total = models.DecimalField(max_digits=8)
				""");
		assertThat(django).singleElement().satisfies(order -> {
			assertThat(order.kind()).isEqualTo("django");
			assertThat(order.relations()).containsExactly(new Relation("customer", "Customer", "many-to-one"));
		});

		List<Entity> prisma = extractor.extract("prisma/schema.prisma", """
				model User {
				  id    Int    @id
				  posts Post[]
				}
				model Post {
				  id       Int  @id
				  author   User @relation(fields: [authorId], references: [id])
				  authorId Int
				}
				""");
		assertThat(prisma).extracting(Entity::name).containsExactly("User", "Post");
		assertThat(prisma.get(0).relations()).containsExactly(new Relation("posts", "Post", "one-to-many"));
	}

	@Test
	void stackEntryPointsAndDescription() {
		OverviewAnalyzer analyzer = new OverviewAnalyzer();
		analyzer.add("pom.xml", """
				<project><parent><artifactId>spring-boot-starter-parent</artifactId></parent>
				<dependencies>
				  <dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-web</artifactId></dependency>
				  <dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-data-jpa</artifactId></dependency>
				  <dependency><groupId>com.h2database</groupId><artifactId>h2</artifactId></dependency>
				</dependencies></project>
				""");
		analyzer.add("frontend/package.json", """
				{ "scripts": { "dev": "vite", "lint": "oxlint" },
				  "dependencies": { "react": "^19", "react-dom": "^19" }, "devDependencies": { "vite": "^7" } }
				""");
		analyzer.add("docker-compose.yml", "services:\n  db:\n    image: pgvector/pgvector:pg17\n  cache:\n    image: redis:7\n");
		analyzer.add("src/main/java/com/shop/ShopApplication.java",
				"@SpringBootApplication\npublic class ShopApplication {\n public static void main(String[] a) {}\n}\n");
		analyzer.add("README.md", "# Shop\nSells things.\n");

		Overview overview = analyzer.build();

		assertThat(overview.frameworks()).containsExactly("Spring Boot", "Spring MVC", "Spring Data JPA", "H2", "React",
				"Vite");
		assertThat(overview.infrastructure()).containsExactly("PostgreSQL (pgvector)", "Redis");
		assertThat(overview.entryPoints()).extracting("kind", "name")
			.containsExactly(tuple("script", "npm run dev → vite"), tuple("spring-boot", "ShopApplication"));
		assertThat(overview.languages()).extracting("name").contains("Java", "Markdown");

		String text = OverviewAnalyzer.describe("shop", overview);
		assertThat(text).startsWith("Repository overview of shop")
			.contains("Frameworks and libraries: Spring Boot, Spring MVC")
			.contains("Entry points: ")
			.contains("README (start):\n# Shop");
	}

}
