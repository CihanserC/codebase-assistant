package dev.codebase.assistant.chat;

import java.util.List;

import dev.codebase.assistant.chat.HybridRetriever.Hit;
import dev.codebase.assistant.chat.HybridRetriever.Match;
import org.junit.jupiter.api.Test;

import org.springframework.ai.document.Document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class HybridRetrieverTest {

	@Test
	void findsTheNamesOfCodeInAQuestion() {
		assertThat(HybridRetriever.identifiers("What does processCreationForm do?")).containsExactly("processcreationform");
		assertThat(HybridRetriever.identifiers("Where is owner_id set?")).containsExactly("owner_id");
		assertThat(HybridRetriever.identifiers("What does Owner do?")).containsExactly("owner");
		assertThat(HybridRetriever.identifiers("What does Owner#addVisit do?")).containsExactly("addvisit");
		assertThat(HybridRetriever.identifiers("What is `Owner`?")).containsExactly("owner");
		assertThat(HybridRetriever.identifiers("How do I run this project with MySQL?")).containsExactly("mysql");
		assertThat(HybridRetriever.identifiers("Explain `Owner#getPets()` in OwnerController.java"))
			.containsExactly("getpets", "ownercontroller"); // "owner" is too common next to specific names
		assertThat(HybridRetriever.identifiers("PetController ile VisitController arasındaki fark ne?"))
			.containsExactly("petcontroller", "visitcontroller");
	}

	@Test
	void plainLanguageQuestionsHaveNoIdentifiers() {
		// The first word is capitalized because it starts the sentence, not because it is a name
		assertThat(HybridRetriever.identifiers("How is a new pet saved?")).isEmpty();
		assertThat(HybridRetriever.identifiers("Yeni bir evcil hayvan nasıl kaydediliyor?")).isEmpty();
		assertThat(HybridRetriever.identifiers("Which REST endpoints does this project expose?")).isEmpty();
	}

	private static Document doc(String id, Double score) {
		return Document.builder().id(id).text(id).score(score).build();
	}

	@Test
	void fusionRanksChunksThatBothSearchesFoundFirst() {
		List<Document> semantic = List.of(doc("a", 0.70), doc("b", 0.65), doc("c", 0.60));
		List<Document> keyword = List.of(doc("c", null), doc("d", null));

		List<Hit> hits = HybridRetriever.fuse(semantic, keyword, 4);

		// c: 1/63 + 1/61; a: 1/61; b and d tie at 1/62, and on a tie the semantic result comes first
		assertThat(hits).extracting(hit -> hit.document().getId(), Hit::match, Hit::similarity)
			.containsExactly(tuple("c", Match.BOTH, 0.60), tuple("a", Match.SEMANTIC, 0.70),
					tuple("b", Match.SEMANTIC, 0.65), tuple("d", Match.KEYWORD, null));
		assertThat(HybridRetriever.fuse(semantic, keyword, 2)).hasSize(2);
	}

	@Test
	void withoutKeywordHitsTheSemanticOrderIsKept() {
		List<Hit> hits = HybridRetriever.fuse(List.of(doc("a", 0.7), doc("b", 0.6)), List.of(), 6);

		assertThat(hits).extracting(hit -> hit.document().getId()).containsExactly("a", "b");
		assertThat(hits).extracting(Hit::match).containsOnly(Match.SEMANTIC);
	}

}
