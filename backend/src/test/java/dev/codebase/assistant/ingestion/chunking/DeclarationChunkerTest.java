package dev.codebase.assistant.ingestion.chunking;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DeclarationChunkerTest {

	private final ChunkingService chunking = new ChunkingService();

	/** A body long enough that a class with a few of these does not fit in one chunk. */
	private static String body(String indent, String statement, int lines) {
		return (indent + statement + "\n").repeat(lines);
	}

	@Test
	void typeScriptModuleIsSplitIntoItsFunctions() {
		String source = """
				import { useState } from 'react'
				import { api, type RepoSource, type ModelInfo } from './api'
				import { formatDate } from './format'

				const LIMIT = 5

				/** The list of repositories. */
				export function SourceList({ sources }: { sources: RepoSource[] }) {
				  const [open, setOpen] = useState(false)
				  return sources.slice(0, LIMIT).map((s) => s.name)
				}

				export const loadSources = async (): Promise<RepoSource[]> => {
				  const all = await api.listSources()
				  return all.filter((s) => s.status === 'READY')
				}
				""";

		List<CodeChunk> chunks = chunking.chunk("src/SourceList.tsx", source);

		assertThat(chunks).extracting(CodeChunk::symbol)
			.containsExactly("SourceList.tsx (top level)", "SourceList", "loadSources");
		assertThat(chunks).extracting(CodeChunk::type).containsOnly("typescript");
		CodeChunk list = chunks.get(1);
		assertThat(list.startLine()).isEqualTo(7);
		assertThat(list.endLine()).isEqualTo(11);
		assertThat(list.content()).startsWith("/** The list").endsWith("}");
		assertThat(chunks.get(2).startLine()).isEqualTo(13);
		assertThat(chunks.get(2).endLine()).isEqualTo(16);
		assertThat(chunks.get(0).content()).contains("import { api").contains("const LIMIT = 5");
	}

	@Test
	void smallClassIsOneChunk() {
		String source = """
				export class OrderService {
				  constructor(private readonly repository: OrderRepository) {}

				  create(customer: string): Order {
				    return this.repository.save(new Order(customer))
				  }
				}
				""";

		List<CodeChunk> chunks = chunking.chunk("src/order.service.ts", source);

		assertThat(chunks).singleElement().satisfies(chunk -> {
			assertThat(chunk.symbol()).isEqualTo("OrderService");
			assertThat(chunk.startLine()).isEqualTo(1);
			assertThat(chunk.endLine()).isEqualTo(7);
		});
	}

	@Test
	void largeKotlinClassIsSplitIntoOutlineAndMethods() {
		String source = "package com.shop\n\nclass OrderService(private val repository: OrderRepository) {\n\n"
				+ "    /** Creates an order. */\n" + "    fun create(customer: String): Order {\n"
				+ body("        ", "repository.audit(\"create order for a customer with a long description\")", 25)
				+ "        return repository.save(Order(customer))\n" + "    }\n\n"
				+ "    fun count(): Int = repository.count()\n\n" + "    fun cancel(id: Long) {\n"
				+ body("        ", "repository.audit(\"cancel order with a long description of the reason\")", 25)
				+ "    }\n" + "}\n";

		List<CodeChunk> chunks = chunking.chunk("src/OrderService.kt", source);

		assertThat(chunks).extracting(CodeChunk::symbol)
			.containsExactly("OrderService (outline)", "OrderService#create", "OrderService#count",
					"OrderService#cancel");
		CodeChunk outline = chunks.get(0);
		assertThat(outline.content()).contains("fun create(customer: String): Order {", "fun count(): Int",
				"fun cancel(id: Long) {", "…")
			.doesNotContain("repository.audit");
		CodeChunk create = chunks.get(1);
		assertThat(create.content()).startsWith("    /** Creates an order. */").contains("repository.save");
		assertThat(create.startLine()).isEqualTo(5);
		assertThat(create.endLine()).isEqualTo(33);
		assertThat(chunks.get(2).startLine()).isEqualTo(35).isEqualTo(chunks.get(2).endLine());
	}

	@Test
	void largeCSharpClassKeepsAttributesWithTheirMethods() {
		String source = "namespace Shop.Api;\n\npublic class OrdersController : ControllerBase\n{\n"
				+ "    private readonly IOrderService _orders;\n"
				+ body("    ", "private readonly string _note = \"a field with a long default value to make the class large\";", 12)
				+ "\n" + "    public OrdersController(IOrderService orders) : base()\n    {\n        _orders = orders;\n    }\n\n"
				+ "    [HttpGet(\"{id}\")]\n" + "    public async Task<ActionResult<Order>> Get(int id)\n    {\n"
				+ body("        ", "_orders.Log(\"reading an order with a rather long message for the log\");", 25)
				+ "        if (id < 0) { return NotFound(); }\n" + "        return await _orders.Find(id);\n    }\n\n"
				+ "    public int Count() => _orders.Count();\n\n" + "    public abstract void Hook();\n" + "}\n";

		List<CodeChunk> chunks = chunking.chunk("Controllers/OrdersController.cs", source);

		assertThat(chunks).extracting(CodeChunk::symbol)
			.containsExactly("OrdersController (outline)", "OrdersController#OrdersController", "OrdersController#Get",
					"OrdersController#Count");
		assertThat(chunks.get(2).content()).startsWith("    [HttpGet(\"{id}\")]").contains("_orders.Find(id)");
		assertThat(chunks.get(0).content()).contains("public abstract void Hook();").doesNotContain("_orders.Log");
		assertThat(chunks).extracting(CodeChunk::type).containsOnly("csharp");
	}

	@Test
	void pythonClassesAndFunctionsAreChunkedByIndentation() {
		String source = """
				import os
				from dataclasses import dataclass


				@dataclass
				class Owner:
				    name: str

				    def greet(self) -> str:
				        return f"Hello {self.name}"


				def load_owners(
				    path: str,
				) -> list[Owner]:
				    \"\"\"Reads the owners from a file.\"\"\"
				    with open(path) as file:
				        return [Owner(line.strip()) for line in file]


				if __name__ == "__main__":
				    print(load_owners(os.environ.get("OWNERS_FILE", "owners.txt")))
				""";

		List<CodeChunk> chunks = chunking.chunk("app/owners.py", source);

		assertThat(chunks).extracting(CodeChunk::symbol).containsExactly("Owner", "load_owners", "owners.py (top level)");
		assertThat(chunks.get(0).startLine()).isEqualTo(5); // the decorator belongs to the class
		assertThat(chunks.get(0).endLine()).isEqualTo(10);
		assertThat(chunks.get(1).startLine()).isEqualTo(13);
		assertThat(chunks.get(1).endLine()).isEqualTo(18);
		assertThat(chunks.get(2).content()).startsWith("if __name__");
	}

	@Test
	void fileWithoutDeclarationsFallsBackToPlainText() {
		List<CodeChunk> chunks = chunking.chunk("src/empty.ts", "// only a comment\n");

		assertThat(chunks).singleElement().extracting(CodeChunk::type).isEqualTo("text");
	}

}
