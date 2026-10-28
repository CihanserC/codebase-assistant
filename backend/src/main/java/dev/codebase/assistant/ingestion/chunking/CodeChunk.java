package dev.codebase.assistant.ingestion.chunking;

/**
 * A piece of a file that is embedded and stored as one vector.
 *
 * @param path relative file path, e.g. "src/main/java/.../OrderService.java"
 * @param type "java", "markdown", "openapi" or "text"
 * @param symbol what the chunk represents, e.g. "OrderService#createOrder" or "GET /orders/{id}" (may be null)
 * @param startLine first line in the file (1-based, may be null when unknown)
 * @param endLine last line in the file (may be null when unknown)
 * @param content the text of the chunk
 */
public record CodeChunk(String path, String type, String symbol, Integer startLine, Integer endLine, String content) {
}
