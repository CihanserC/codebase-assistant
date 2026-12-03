package dev.codebase.assistant.source;

import java.time.OffsetDateTime;

/**
 * A Git repository or local folder that is (or will be) indexed.
 *
 * @param commitSha the commit that was indexed; null for a folder that is not a Git repository
 * @param skippedFiles indexable files left out because the repository has more than the max-files limit
 * @param graphBuiltAt when the code graph was last built (an indexing or a graph rebuild)
 * @param indexRun the indexing run whose chunks are live (stored in each chunk's metadata)
 * @param ref the branch or tag that is indexed; null for the repository's default branch
 * @param hasToken whether an access token is stored for it (the token itself is never returned)
 */
public record RepoSource(
		long id,
		String name,
		String location,
		SourceStatus status,
		int fileCount,
		int chunkCount,
		String error,
		OffsetDateTime createdAt,
		OffsetDateTime indexedAt,
		String commitSha,
		int skippedFiles,
		OffsetDateTime graphBuiltAt,
		String indexRun,
		String ref,
		boolean hasToken) {
}
