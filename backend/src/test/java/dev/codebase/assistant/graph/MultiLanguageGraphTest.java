package dev.codebase.assistant.graph;

import java.util.List;

import dev.codebase.assistant.graph.GraphBuilder.Edge;
import dev.codebase.assistant.graph.GraphBuilder.Graph;
import dev.codebase.assistant.graph.GraphBuilder.Node;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/** The code graph for TypeScript, JavaScript, Python, Kotlin and C#: each test is a small project. */
class MultiLanguageGraphTest {

	private final GraphExtractors extractors = new GraphExtractors();

	private Graph build(String... pathsAndSources) {
		GraphBuilder builder = new GraphBuilder();
		for (int i = 0; i < pathsAndSources.length; i += 2) {
			builder.add(extractors.extract(pathsAndSources[i], pathsAndSources[i + 1]));
		}
		return builder.build();
	}

	private static List<String> edges(Graph graph, String kind) {
		return graph.edges().stream().filter(edge -> edge.kind().equals(kind)).map(e -> e.from() + " -> " + e.to()).toList();
	}

	private static Node node(Graph graph, String fqn) {
		return graph.nodes().stream().filter(n -> n.fqn().equals(fqn)).findFirst().orElseThrow();
	}

	// --- TypeScript / JavaScript ---

	@Test
	void typeScriptClassesInterfacesAndModulesAreLinkedThroughRelativeImports() {
		Graph graph = build("src/models/Person.ts", "export class Person { name = '' }\n", "src/models/pet.ts",
				"export interface Pet { name: string }\n", "src/models/Owner.ts", """
						import { Person } from './Person'
						import type { Pet } from './pet'
						import { format } from '../util/format'
						// class Hidden is only mentioned in a comment
						export class Owner extends Person implements Comparable<Owner> {
						  pets: Pet[] = []
						  describe(): string { return format(this.name) }
						  static create(): Owner { return new Owner() }
						}
						""", "src/util/format.ts", "export function format(text: string) { return text.trim() }\n",
				"src/App.tsx", """
						import { Owner } from './models/Owner'
						import { format } from '@/util/format'
						export default function App() { return <div>{format(new Owner().name)}</div> }
						""");

		assertThat(graph.nodes()).extracting(Node::fqn, Node::kind, Node::packageName)
			.containsExactlyInAnyOrder(tuple("src.models.Person", "class", "src.models"),
					tuple("src.models.pet.Pet", "interface", "src.models"),
					tuple("src.models.Owner", "class", "src.models"), tuple("src.util.format", "module", "src.util"),
					tuple("src.App", "module", "src"));
		assertThat(edges(graph, "extends")).containsExactly("src.models.Owner -> src.models.Person");
		assertThat(edges(graph, "uses")).contains("src.models.Owner -> src.models.pet.Pet",
				"src.models.Owner -> src.util.format", "src.App -> src.models.Owner", "src.App -> src.util.format");
		assertThat(node(graph, "src.models.Owner").methodCount()).isEqualTo(2);
		assertThat(node(graph, "src.models.Owner").startLine()).isEqualTo(5);
		assertThat(node(graph, "src.models.Owner").endLine()).isEqualTo(9);
	}

	@Test
	void aBarrelFileForwardsToTheTypesItReexports() {
		Graph graph = build("src/components/index.ts", "export { Button } from './Button'\n", "src/components/Button.tsx",
				"export class Button { }\n", "src/main.ts", "import { Button } from './components'\nnew Button()\n");

		assertThat(edges(graph, "uses")).contains("src.main -> src.components.Button",
				"src.components.index -> src.components.Button");
	}

	@Test
	void importsThroughABaseFolderResolveWhenTheEndOfTheNameIsUnique() {
		Graph graph = build("src/ui/Dialog.ts", "export class Dialog { }\n", "src/app.ts",
				"import { Dialog } from 'ui/Dialog'\nnew Dialog()\n");

		assertThat(edges(graph, "uses")).containsExactly("src.app -> src.ui.Dialog");
	}

	@Test
	void packagesAndAssetsFromOutsideTheRepositoryAreDropped() {
		Graph graph = build("src/view.js", """
				import React from 'react'
				import { Vector3 } from 'three'
				import './view.css'
				const logo = require('./logo.svg')
				export class View extends React.Component { render() { return new Vector3() } }
				""");

		assertThat(graph.nodes()).extracting(Node::fqn).containsExactly("src.view.View");
		assertThat(graph.edges()).isEmpty();
	}

	@Test
	void typeScriptDeclarationFilesAndOtherLanguagesAreNotRead() {
		ScriptGraphExtractor extractor = new ScriptGraphExtractor();

		assertThat(extractor.supports("src/a.ts")).isTrue();
		assertThat(extractor.supports("src/a.jsx")).isTrue();
		assertThat(extractor.supports("src/a.d.ts")).isFalse();
		assertThat(extractor.supports("src/a.py")).isFalse();
	}

	// --- Python ---

	@Test
	void pythonClassesModulesAndRelativeImports() {
		Graph graph = build("shop/__init__.py", "", "shop/models.py", """
				from enum import Enum

				class Person:
				    \"\"\"A person. Mentions Ghost, which does not exist.\"\"\"
				    def name(self):
				        return "x"

				class Owner(Person):
				    def pets(self):
				        return [Pet()]

				class Pet:
				    pass

				class Kind(Enum):
				    DOG = 1
				""", "shop/web.py", """
				from .models import Owner, Pet
				import shop.models as m

				class View(Owner):
				    def get(self):
				        return Pet()

				def helper():
				    return m.Owner()
				""", "scripts/run.py", "from shop.web import View\nview = View()\n");

		assertThat(graph.nodes()).extracting(Node::fqn, Node::kind, Node::packageName)
			.containsExactlyInAnyOrder(tuple("shop.models.Person", "class", "shop"),
					tuple("shop.models.Owner", "class", "shop"), tuple("shop.models.Pet", "class", "shop"),
					tuple("shop.models.Kind", "enum", "shop"), tuple("shop.web.View", "class", "shop"),
					tuple("scripts.run", "module", "scripts"));
		assertThat(edges(graph, "extends")).containsExactlyInAnyOrder("shop.models.Owner -> shop.models.Person",
				"shop.web.View -> shop.models.Owner");
		assertThat(edges(graph, "uses")).contains("shop.models.Owner -> shop.models.Pet", "shop.web.View -> shop.models.Pet",
				"scripts.run -> shop.web.View");
		Node person = node(graph, "shop.models.Person");
		assertThat(person.startLine()).isEqualTo(3);
		assertThat(person.endLine()).isEqualTo(6);
		assertThat(person.methodCount()).isEqualTo(1);
	}

	@Test
	void pythonNestedClassesBelongToTheirOuterClass() {
		Graph graph = build("app/forms.py", """
				class Form:
				    class Meta:
				        pass

				    def clean(self):
				        return Form.Meta()
				""");

		assertThat(graph.nodes()).extracting(Node::fqn).containsExactlyInAnyOrder("app.forms.Form", "app.forms.Form.Meta");
	}

	// --- Kotlin ---

	@Test
	void kotlinSupertypesAreSplitIntoSuperclassAndInterfaces() {
		Graph graph = build("shop/util/Slug.kt", "package shop.util\nobject Slug { fun of(text: String) = text }\n",
				"shop/model/Model.kt", """
						package shop.model

						import shop.util.Slug

						open class Person(val name: String)
						interface Named { fun label(): String }
						data class Owner(val id: Long, name: String) : Person(name), Named {
						    override fun label() = Slug.of(name)
						    fun pets(): List<Pet> = emptyList()
						}
						enum class Kind { DOG, CAT }
						class Pet(val kind: Kind)
						// class Ghost
						""");

		assertThat(graph.nodes()).extracting(Node::fqn, Node::kind)
			.containsExactlyInAnyOrder(tuple("shop.util.Slug", "class"), tuple("shop.model.Person", "class"),
					tuple("shop.model.Named", "interface"), tuple("shop.model.Owner", "record"),
					tuple("shop.model.Kind", "enum"), tuple("shop.model.Pet", "class"));
		assertThat(edges(graph, "extends")).containsExactly("shop.model.Owner -> shop.model.Person");
		assertThat(edges(graph, "implements")).containsExactly("shop.model.Owner -> shop.model.Named");
		assertThat(edges(graph, "uses")).contains("shop.model.Owner -> shop.util.Slug", "shop.model.Owner -> shop.model.Pet",
				"shop.model.Pet -> shop.model.Kind");
		assertThat(node(graph, "shop.model.Owner").methodCount()).isEqualTo(2);
	}

	// --- C# ---

	@Test
	void csharpNamespacesUsingsAndBaseLists() {
		Graph graph = build("Util/Slug.cs", "namespace Shop.Util { public static class Slug { } }\n", "Models/Models.cs",
				"""
						using System;
						using Shop.Util;

						namespace Shop.Models
						{
						    public interface INamed { string Label(); }
						    public class Person { }
						    public class Owner : Person, INamed, IComparable<Owner>
						    {
						        public string Label() => Slug.Of("x");
						        public List<Pet> Pets { get; } = new();
						        void Check<T>() where T : class { if (Pets.Count > 0) { } }
						    }
						    public class Pet { }
						}
						""");

		assertThat(graph.nodes()).extracting(Node::fqn, Node::kind)
			.containsExactlyInAnyOrder(tuple("Shop.Util.Slug", "class"), tuple("Shop.Models.INamed", "interface"),
					tuple("Shop.Models.Person", "class"), tuple("Shop.Models.Owner", "class"),
					tuple("Shop.Models.Pet", "class"));
		assertThat(edges(graph, "extends")).containsExactly("Shop.Models.Owner -> Shop.Models.Person");
		assertThat(edges(graph, "implements")).containsExactly("Shop.Models.Owner -> Shop.Models.INamed");
		assertThat(edges(graph, "uses")).contains("Shop.Models.Owner -> Shop.Util.Slug",
				"Shop.Models.Owner -> Shop.Models.Pet");
		assertThat(node(graph, "Shop.Models.Owner").methodCount()).isEqualTo(2);
	}

	// --- shared parts ---

	@Test
	void commentsAndStringsAreBlankedButKeepTheirLength() {
		String source = "class A { // class B\n  String s = \"class C\"; /* class D */ }\n";

		String blanked = Code.blankNoise(source, Code.Style.C_LIKE);

		assertThat(blanked).hasSameSizeAs(source).contains("class A").doesNotContain("class B", "class C", "class D");
		assertThat(blanked.lines().count()).isEqualTo(source.lines().count());
	}

	@Test
	void pythonDocstringsAndCommentsAreBlanked() {
		String source = "class A:\n    \"\"\"class B\n    class C\"\"\"\n    # class D\n    x = 'class E'\n";

		String blanked = Code.blankNoise(source, Code.Style.PYTHON);

		assertThat(blanked).hasSameSizeAs(source).contains("class A").doesNotContain("class B", "class C", "class D", "class E");
	}

	@Test
	void testFilesAreRecognizedInEveryLanguage() {
		assertThat(List.of("src/test/java/FooTest.java", "tests/test_models.py", "shop/models_test.py",
				"src/app.test.ts", "src/app.spec.tsx", "src/__tests__/app.ts", "Shop.Tests/OwnerTests.cs",
				"src/OwnerTests.cs", "src/FooTest.kt"))
			.allMatch(GraphBuilder::isTestPath);
		assertThat(List.of("src/main/java/Foo.java", "src/latest.ts", "src/Contest.cs", "shop/attestation.py", "src/app.ts"))
			.noneMatch(GraphBuilder::isTestPath);
	}

	@Test
	void minifiedAndGeneratedFilesAreSkipped() {
		String minified = "export class Wasm{" + "a=1;".repeat(1000) + "}\n";

		assertThat(extractors.extract("src/decoder.js", minified)).isEmpty();
		assertThat(extractors.extract("src/decoder.js", "export class Wasm { }\n")).hasSize(1);
	}

	@Test
	void vendoredCodeAndServedAssetsAreNotPartOfTheGraph() {
		assertThat(extractors.supports("public/assets/decoders/draco_wasm_wrapper.js")).isFalse();
		assertThat(extractors.supports("static/app.js")).isFalse();
		assertThat(extractors.supports("src/vendor/lib.py")).isFalse();
		assertThat(extractors.supports("src/jquery.min.js")).isFalse();
		assertThat(extractors.supports("src/assets_manager.ts")).isTrue();
		// A Java or C# package may be called "static" or "assets"; only script projects use these as asset folders
		assertThat(extractors.supports("src/main/java/org/acme/assets/Asset.java")).isTrue();
		assertThat(extractors.supports("Shop/Public/Api.cs")).isTrue();
	}

	@Test
	void anUnreadableFileNeverBreaksTheGraph() {
		List<Edge> edges = build("src/broken.ts", "export class {{{ extends <<<", "src/ok.ts", "export class Ok { }\n").edges();

		assertThat(edges).isEmpty();
	}

}
