package dev.codebase.assistant.ingestion.chunking;

import java.util.List;

/** Splits one file into chunks that make sense on their own. */
public interface Chunker {

	boolean supports(String path, String content);

	/** Returns an empty list when the file cannot be handled; the caller then falls back to plain text. */
	List<CodeChunk> chunk(String path, String content);

}
