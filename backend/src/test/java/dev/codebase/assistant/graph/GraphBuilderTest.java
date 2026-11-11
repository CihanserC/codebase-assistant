package dev.codebase.assistant.graph;

import java.util.List;

import dev.codebase.assistant.graph.GraphBuilder.Edge;
import dev.codebase.assistant.graph.GraphBuilder.Graph;
import dev.codebase.assistant.graph.GraphBuilder.Node;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class GraphBuilderTest {

	private final JavaGraphExtractor extractor = new JavaGraphExtractor();

	private Graph build(String... pathsAndSources) {
		GraphBuilder builder = new GraphBuilder();
		for (int i = 0; i < pathsAndSources.length; i += 2) {
			builder.add(extractor.extract(pathsAndSources[i], pathsAndSources[i + 1]));
		}
		return builder.build();
	}

	@Test
	void resolvesInheritanceAndUsesThroughImportsAndSamePackage() {
		Graph graph = build("model/Person.java", """
				package shop.model;
				public class Person { }
				""", "model/Owner.java", """
				package shop.model;
				import java.util.List;
				public class Owner extends Person implements Comparable<Owner> {
				    private List<Pet> pets;
				    public int compareTo(Owner other) { return 0; }
				}
				""", "model/Pet.java", """
				package shop.model;
				public record Pet(String name) { }
				""", "web/OwnerController.java", """
				package shop.web;
				import shop.model.Owner;
				import shop.model.*;
				public class OwnerController {
				    private final OwnerRepository repository;
				    OwnerController(OwnerRepository repository) { this.repository = repository; }
				    Owner find() { return OwnerFactory.create(new Pet("x")); }
				}
				""", "web/OwnerRepository.java", """
				package shop.web;
				public interface OwnerRepository { }
				""", "web/OwnerFactory.java", """
				package shop.web;
				class OwnerFactory { static shop.model.Owner create(shop.model.Pet pet) { return null; } }
				""");

		assertThat(graph.nodes()).extracting(Node::fqn, Node::kind, Node::packageName)
			.contains(tuple("shop.model.Owner", "class", "shop.model"), tuple("shop.model.Pet", "record", "shop.model"),
					tuple("shop.web.OwnerRepository", "interface", "shop.web"));

		assertThat(graph.edges()).extracting(Edge::from, Edge::to, Edge::kind)
			.contains(tuple("shop.model.Owner", "shop.model.Person", "extends"),
					tuple("shop.model.Owner", "shop.model.Pet", "uses"),
					tuple("shop.web.OwnerController", "shop.web.OwnerRepository", "uses"),
					tuple("shop.web.OwnerController", "shop.model.Owner", "uses"),
					tuple("shop.web.OwnerController", "shop.model.Pet", "uses"), // wildcard import
					tuple("shop.web.OwnerController", "shop.web.OwnerFactory", "uses"), // static call
					tuple("shop.web.OwnerFactory", "shop.model.Owner", "uses")) // fully qualified
			// Library types and self references are not edges; Comparable<Owner> is not "Owner extends Owner"
			.noneMatch(edge -> edge.toList().contains("java.util.List") || edge.toList().contains("Comparable"))
			.doesNotContain(tuple("shop.model.Owner", "shop.model.Owner", "uses"));
	}

	@Test
	void repeatedReferencesAddUpToTheWeight() {
		Graph graph = build("A.java", """
				package p;
				class A { B one; B two; B three() { return null; } }
				""", "B.java", """
				package p;
				class B { }
				""");

		assertThat(graph.edges()).containsExactly(new Edge("p.A", "p.B", "uses", 3));
	}

	@Test
	void nestedTypesAreOwnNodesAndResolveFromTheirOuterType() {
		Graph graph = build("Outer.java", """
				package p;
				class Outer {
				    Inner inner;
				    static class Inner { Outer back; Sibling sibling; }
				    static class Sibling { }
				}
				""");

		assertThat(graph.nodes()).extracting(Node::fqn).containsExactly("p.Outer", "p.Outer.Inner", "p.Outer.Sibling");
		assertThat(graph.edges()).extracting(Edge::from, Edge::to)
			.containsExactlyInAnyOrder(tuple("p.Outer", "p.Outer.Inner"), tuple("p.Outer.Inner", "p.Outer"),
					tuple("p.Outer.Inner", "p.Outer.Sibling"));
	}

	@Test
	void typesUnderSrcTestAreMarkedAsTests() {
		Graph graph = build("src/main/java/p/A.java", "package p; class A { }", "module/src/test/java/p/ATests.java",
				"package p; class ATests { A a; }");

		assertThat(graph.nodes()).extracting(Node::fqn, Node::test)
			.containsExactly(tuple("p.A", false), tuple("p.ATests", true));
	}

	@Test
	void unparsableFilesAreSkipped() {
		assertThat(build("Broken.java", "class {").nodes()).isEmpty();
		assertThat(new JavaGraphExtractor().extract("Broken.java", "class {")).isEqualTo(List.of());
	}

}
