package dev.codebase.assistant.graph;

import java.util.List;

import dev.codebase.assistant.graph.HttpRequests.Found;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HttpRequestsTest {

	private static List<String> requests(String text) {
		return HttpRequests.find(text).stream().map(found -> found.method() + " " + found.path()).toList();
	}

	@Test
	void mockMvcWithTemplatesAndConcatenation() {
		assertThat(requests("""
				mockMvc.perform(post("/owners/new").param("firstName", "Joe"))
					.andExpect(status().is3xxRedirection());
				mockMvc.perform(get("/owners/{ownerId}/edit", TEST_OWNER_ID));
				mockMvc.perform(MockMvcRequestBuilders.put("/owners/" + owner.getId() + "/pets/" + petId(1)));
				mockMvc.perform(get("/owners?lastName=Franklin"));
				mockMvc.perform(request(HttpMethod.DELETE, "/owners/1/"));
				""")).containsExactly("POST /owners/new", "GET /owners/{ownerId}/edit", "PUT /owners/{}/pets/{}",
				"GET /owners", "DELETE /owners/1");
	}

	@Test
	void otherClientsAndLanguages() {
		assertThat(requests("""
				client.get().uri("/api/items/{id}", 3).exchange();
				rest.getForEntity("http://localhost:" + port + "/vets", String.class);
				rest.exchange("/vets/1", HttpMethod.PUT, entity, Void.class);
				await request(app).post('/api/users').send(body);
				const res = await request(app).get(`/api/users/${id}`);
				response = client.get(f"/items/{item_id}")
				req := httptest.NewRequest("PATCH", "/articles/42", nil)
				given().when().delete("/carts/$cartId")
				""")).containsExactly("GET /api/items/{id}", "GET /vets", "PUT /vets/1", "POST /api/users",
				"GET /api/users/{}", "GET /items/{item_id}", "PATCH /articles/42", "DELETE /carts/{}");
	}

	@Test
	void notEveryGetIsARequest() {
		assertThat(requests("""
				map.get("key");
				owner.getPet("Leo");
				cache.get(path);
				rest.getForEntity(baseUrl + "/vets", String.class);
				Optional.of(x).get();
				""")).isEmpty();
		// The scheme and host of a URL go: it is the path that names the endpoint
		assertThat(requests("rest.getForObject(\"http://localhost:8080/vets.json\", Vets.class)"))
			.containsExactly("GET /vets.json");
		assertThat(HttpRequests.find("x;\n  get(\"/a\")")).extracting(Found::offset).containsExactly(5);
	}

	@Test
	void aRequestFitsTheEndpointWhoseSegmentsAreClosest() {
		assertThat(HttpRequests.fit("/owners/{ownerId}/edit", "/owners/1/edit")).isEqualTo(5);
		assertThat(HttpRequests.fit("/owners/{ownerId}/edit", "/owners/{}/edit")).isEqualTo(5);
		// "/owners/new" is that endpoint, not an owner's id
		assertThat(HttpRequests.fit("/owners/new", "/owners/new")).isEqualTo(4);
		assertThat(HttpRequests.fit("/owners/{ownerId}", "/owners/new")).isEqualTo(3);
		// "/owners/" + id is an owner's id rather than "new"
		assertThat(HttpRequests.fit("/owners/{ownerId}", "/owners/{}")).isEqualTo(3);
		assertThat(HttpRequests.fit("/owners/new", "/owners/{}")).isEqualTo(2);
		assertThat(HttpRequests.fit("/owners/new", "/owners/1")).isEqualTo(-1);
		assertThat(HttpRequests.fit("/users/:id", "/users/7")).isEqualTo(3);
		assertThat(HttpRequests.fit("/owners", "/owners/1")).isEqualTo(-1);
		assertThat(HttpRequests.fit("/", "/")).isZero();
		assertThat(HttpRequests.sameMethod("ANY", "DELETE")).isTrue();
		assertThat(HttpRequests.sameMethod("GET", "POST")).isFalse();
	}

}
