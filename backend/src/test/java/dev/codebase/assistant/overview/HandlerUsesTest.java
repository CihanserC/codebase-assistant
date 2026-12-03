package dev.codebase.assistant.overview;

import java.util.List;

import dev.codebase.assistant.overview.Overview.Endpoint;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HandlerUsesTest {

	@Test
	void aSpringHandlerUsesTheFieldsItCallsAndItsParameterTypes() {
		String source = """
				@Controller
				@RequestMapping("/owners")
				class OwnerController {

				    private final OwnerRepository owners;

				    private final PetTypeRepository types;

				    OwnerController(OwnerRepository owners, PetTypeRepository types) {
				        this.owners = owners;
				        this.types = types;
				    }

				    @PostMapping("/new")
				    public String processCreationForm(@Valid Owner owner, BindingResult result) {
				        // types are not needed here: PetTypeRepository
				        if (result.hasErrors()) {
				            return "owners/createOrUpdateOwnerForm";
				        }
				        this.owners.save(owner);
				        return "redirect:/owners/" + owner.getId();
				    }

				    @GetMapping("/types")
				    public Collection<PetType> types() {
				        return types.findPetTypes();
				    }
				}
				""";

		assertThat(uses("OwnerController.java", source, "OwnerController#processCreationForm", 14))
			.containsExactly("BindingResult", "Owner", "OwnerRepository");
		assertThat(uses("OwnerController.java", source, "OwnerController#types", 24))
			.containsExactly("PetTypeRepository");
	}

	@Test
	void theFieldsOfTheHandlersOwnHelperMethodsCount() {
		String source = """
				class OwnerController {

				    private final OwnerRepository owners;

				    private final Clock clock;

				    @GetMapping("/owners")
				    public String processFindForm(@RequestParam(defaultValue = "1") int page, Owner owner, Model model) {
				        Page<Owner> results = findPaginatedForOwnersLastName(page, owner.getLastName());
				        if (results.isEmpty()) {
				            return "owners/findOwners";
				        }
				        return addPaginationModel(page, model, results);
				    }

				    private String addPaginationModel(int page, Model model, Page<Owner> paginated) {
				        model.addAttribute("currentPage", page);
				        return "owners/ownersList";
				    }

				    private Page<Owner> findPaginatedForOwnersLastName(int page, String lastname) {
				        Pageable pageable = PageRequest.of(page - 1, 5);
				        return owners.findByLastNameStartingWith(lastname, pageable);
				    }

				    private Instant unused() {
				        return clock.instant();
				    }
				}
				""";

		assertThat(uses("OwnerController.java", source, "OwnerController#processFindForm", 7))
			.contains("OwnerRepository", "PageRequest", "Owner")
			.doesNotContain("Clock");
	}

	@Test
	void aNestHandlerUsesTheServiceInjectedThroughItsConstructor() {
		String source = """
				@Controller('orders')
				export class OrdersController {
				  constructor(private readonly ordersService: OrdersService, private readonly mailer: Mailer) {}

				  @Get()
				  findAll(): Promise<Order[]> {
				    return this.ordersService.findAll();
				  }
				}
				""";

		// The return type is not something the handler calls
		assertThat(uses("orders.controller.ts", source, "OrdersController#findAll", 5)).containsExactly("OrdersService");
	}

	@Test
	void aKotlinExpressionBodyIsRead() {
		String source = """
				@RestController
				class OwnerController(private val owners: OwnerRepository, private val clock: Clock) {

				    @GetMapping("/owners")
				    fun list(): List<Owner> = owners.findAll()

				    @GetMapping("/now")
				    fun now() = clock.instant()
				}
				""";

		assertThat(uses("OwnerController.kt", source, "OwnerController#list", 4)).contains("OwnerRepository")
			.doesNotContain("Clock");
	}

	@Test
	void handlersThatCannotBeReadThisWayHaveNoUses() {
		assertThat(uses("app/main.py", "@app.get('/')\ndef root():\n    return service.all()\n", "main#root", 1)).isNull();
		assertThat(uses("server.js", "app.get('/', (req, res) => res.send(store.all()))\n", "server.js", 1)).isNull();
		assertThat(uses("Api.java", "interface Api {\n  @GetMapping(\"/x\")\n  String x();\n}\n", "Api#x", 2)).isNull();
	}

	private static List<String> uses(String path, String source, String handler, int line) {
		return HandlerUses.of(path, source, new Endpoint("GET", "/", handler, "test", path, line));
	}

}
