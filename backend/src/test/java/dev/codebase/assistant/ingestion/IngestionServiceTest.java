package dev.codebase.assistant.ingestion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import dev.codebase.assistant.graph.CallRepository;
import dev.codebase.assistant.graph.GraphRepository;
import dev.codebase.assistant.ingestion.chunking.ChunkingService;
import dev.codebase.assistant.overview.OverviewRepository;
import dev.codebase.assistant.source.RepoSource;
import dev.codebase.assistant.source.SourceRepository;
import dev.codebase.assistant.source.SourceStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A re-index writes its chunks next to the previous ones and removes the old ones only once it succeeded. */
class IngestionServiceTest {

	private static final long ID = 7;

	@TempDir
	Path folder;

	private final SourceRepository sources = mock(SourceRepository.class);

	private final VectorStore vectorStore = mock(VectorStore.class);

	private final ChunkRepository chunks = mock(ChunkRepository.class);

	private IngestionService ingestion;

	@BeforeEach
	void setUp() throws IOException {
		Files.writeString(folder.resolve("README.md"), "# Shop\nSells things.\n");
		// The previous run: 3 files, 12 chunks of commit "old"
		RepoSource previous = new RepoSource(ID, "shop", folder.toString(), SourceStatus.INDEXING, 3, 12, null, null,
				null, "old", 0, null, "run-0", null, false);
		when(sources.findById(ID)).thenReturn(Optional.of(previous));
		ingestion = new IngestionService(sources, new RepoLoader(), new ChunkingService(), vectorStore, chunks,
				mock(GraphRepository.class), mock(CallRepository.class), mock(OverviewRepository.class), new io.micrometer.core.instrument.simple.SimpleMeterRegistry(), 100, 100_000,
				"nomic-embed-text");
	}

	@Test
	void successfulRunReplacesThePreviousChunks() {
		ingestion.ingest(ID);

		@SuppressWarnings("unchecked")
		ArgumentCaptor<List<Document>> added = ArgumentCaptor.forClass(List.class);
		verify(vectorStore).add(added.capture());
		String run = (String) added.getValue().get(0).getMetadata().get("indexRun");
		assertThat(run).isNotBlank().isNotEqualTo("run-0");

		verify(sources).markStarted(ID, null, 1, 0);
		verify(sources).markReady(eq(ID), eq(run), eq(1), anyInt());
		verify(chunks).deleteOtherRuns(ID, run);
		verify(chunks, never()).deleteRun(anyLong(), anyString());
	}

	@Test
	void failedRunRemovesOnlyItsOwnChunksAndKeepsThePreviousNumbers() {
		doThrow(new IllegalStateException("embedding model is down")).when(vectorStore).add(anyList());

		ingestion.ingest(ID);

		ArgumentCaptor<String> run = ArgumentCaptor.forClass(String.class);
		verify(chunks).deleteRun(eq(ID), run.capture());
		assertThat(run.getValue()).isNotEqualTo("run-0");
		verify(chunks, never()).deleteOtherRuns(anyLong(), anyString());
		verify(sources, never()).markReady(anyLong(), any(), anyInt(), anyInt());
		verify(sources).markFailed(ID, "embedding model is down", 3, 12, "old");
	}

	@Test
	void anUnchangedFileIsCopiedFromThePreviousRunInsteadOfEmbedded() {
		String hash = ingestion.fingerprint("# Shop\nSells things.\n");
		when(chunks.fileHashes(ID, "run-0")).thenReturn(Map.of("README.md", hash));
		when(chunks.copyFile(eq(ID), eq("run-0"), eq("README.md"), eq(hash), anyString())).thenReturn(2);

		ingestion.ingest(ID);

		// Only the repository overview is embedded
		assertThat(embeddedPaths()).containsOnly(IngestionService.OVERVIEW_PATH);
		ArgumentCaptor<Integer> chunkCount = ArgumentCaptor.forClass(Integer.class);
		verify(sources).markReady(eq(ID), anyString(), eq(1), chunkCount.capture());
		assertThat(chunkCount.getValue()).isEqualTo(2 + embedded().size());
	}

	@Test
	void aChangedFileIsEmbeddedWithItsNewFingerprint() {
		when(chunks.fileHashes(ID, "run-0")).thenReturn(Map.of("README.md", ingestion.fingerprint("# Shop\n")));

		ingestion.ingest(ID);

		verify(chunks, never()).copyFile(anyLong(), anyString(), anyString(), anyString(), anyString());
		assertThat(embedded()).filteredOn(doc -> "README.md".equals(doc.getMetadata().get("path")))
			.isNotEmpty()
			.allSatisfy(doc -> assertThat(doc.getMetadata()).containsEntry("fileHash",
					ingestion.fingerprint("# Shop\nSells things.\n")));
	}

	@Test
	void aFileTheCopyCannotFindIsEmbedded() {
		String hash = ingestion.fingerprint("# Shop\nSells things.\n");
		when(chunks.fileHashes(ID, "run-0")).thenReturn(Map.of("README.md", hash));
		// copyFile returns 0: the previous run's chunks are gone

		ingestion.ingest(ID);

		assertThat(embeddedPaths()).contains("README.md");
	}

	@Test
	void theFingerprintChangesWithTheContentAndTheEmbeddingModel() {
		IngestionService otherModel = new IngestionService(sources, new RepoLoader(), new ChunkingService(), vectorStore,
				chunks, mock(GraphRepository.class), mock(CallRepository.class), mock(OverviewRepository.class), new io.micrometer.core.instrument.simple.SimpleMeterRegistry(), 100, 100_000,
				"mxbai-embed-large");

		assertThat(ingestion.fingerprint("a")).isEqualTo(ingestion.fingerprint("a"))
			.isNotEqualTo(ingestion.fingerprint("b"))
			.isNotEqualTo(otherModel.fingerprint("a"));
	}

	private List<Document> embedded() {
		@SuppressWarnings("unchecked")
		ArgumentCaptor<List<Document>> added = ArgumentCaptor.forClass(List.class);
		verify(vectorStore, atLeast(0)).add(added.capture());
		return added.getAllValues().stream().flatMap(List::stream).toList();
	}

	private List<Object> embeddedPaths() {
		return embedded().stream().map(doc -> doc.getMetadata().get("path")).distinct().toList();
	}

}
