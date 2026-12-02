package dev.codebase.assistant.ingestion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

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
				null, "old", 0, null, "run-0");
		when(sources.findById(ID)).thenReturn(Optional.of(previous));
		ingestion = new IngestionService(sources, new RepoLoader(), new ChunkingService(), vectorStore, chunks,
				mock(GraphRepository.class), mock(OverviewRepository.class), 100, 100_000);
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

}
