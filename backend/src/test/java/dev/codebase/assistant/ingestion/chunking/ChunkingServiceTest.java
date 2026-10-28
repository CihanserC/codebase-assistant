package dev.codebase.assistant.ingestion.chunking;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ChunkingServiceTest {

	private final ChunkingService chunking = new ChunkingService();

	@Test
	void javaFileIsSplitIntoOutlineAndMethods() {
		String source = """
				package com.shop;

				public class OrderService {

				    private final OrderRepository repository;

				    public OrderService(OrderRepository repository) {
				        this.repository = repository;
				    }

				    /** Creates a new order and saves it. */
				    public Order create(String customer) {
				        return repository.save(new Order(customer));
				    }
				}
				""";

		List<CodeChunk> chunks = chunking.chunk("src/OrderService.java", source);

		assertThat(chunks).extracting(CodeChunk::symbol)
			.containsExactly("com.shop.OrderService (outline)", "OrderService#OrderService", "OrderService#create");
		CodeChunk create = chunks.get(2);
		assertThat(create.content()).startsWith("    /** Creates a new order").contains("repository.save");
		assertThat(create.startLine()).isEqualTo(11);
		assertThat(create.endLine()).isEqualTo(14);
		assertThat(chunks.get(0).content()).contains("public Order create(String customer);").doesNotContain("repository.save");
	}

	@Test
	void invalidJavaFallsBackToPlainText() {
		List<CodeChunk> chunks = chunking.chunk("Broken.java", "public class {{{ not java");

		assertThat(chunks).singleElement().extracting(CodeChunk::type).isEqualTo("text");
	}

	@Test
	void markdownIsSplitByHeadingsIgnoringCodeBlocks() {
		String readme = """
				# Shop
				Intro text.
				## Setup
				Run it:
				```bash
				# not a heading
				docker compose up
				```
				## Usage
				Open the browser.
				""";

		List<CodeChunk> chunks = chunking.chunk("README.md", readme);

		assertThat(chunks).extracting(CodeChunk::symbol).containsExactly("Shop", "Shop > Setup", "Shop > Usage");
		assertThat(chunks.get(1).content()).contains("docker compose up");
	}

	@Test
	void openApiSpecIsSplitByEndpointAndSchema() {
		String spec = """
				openapi: 3.0.1
				paths:
				  /orders:
				    get:
				      summary: List orders
				    post:
				      summary: Create an order
				  /orders/{id}:
				    delete:
				      summary: Cancel an order
				components:
				  schemas:
				    Order:
				      type: object
				""";

		List<CodeChunk> chunks = chunking.chunk("api/openapi.yaml", spec);

		assertThat(chunks).extracting(CodeChunk::symbol)
			.containsExactly("GET /orders", "POST /orders", "DELETE /orders/{id}", "Schema Order");
		assertThat(chunks.get(1).content()).contains("Create an order");
	}

	@Test
	void largeChunksAreSplitIntoParts() {
		String big = "line of text that repeats\n".repeat(400);

		List<CodeChunk> chunks = chunking.chunk("notes.md", "# Notes\n" + big);

		assertThat(chunks).hasSizeGreaterThan(1)
			.allSatisfy(chunk -> assertThat(chunk.content().length()).isLessThanOrEqualTo(ChunkingService.MAX_CHARS));
		assertThat(chunks.get(0).symbol()).isEqualTo("Notes (part 1)");
	}

}
