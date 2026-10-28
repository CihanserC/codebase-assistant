package dev.codebase.assistant.source;

import java.time.OffsetDateTime;

/** A Git repository or local folder that is (or will be) indexed. */
public record RepoSource(
		long id,
		String name,
		String location,
		SourceStatus status,
		int fileCount,
		int chunkCount,
		String error,
		OffsetDateTime createdAt,
		OffsetDateTime indexedAt) {
}
