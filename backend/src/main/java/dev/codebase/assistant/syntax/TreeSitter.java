package dev.codebase.assistant.syntax;

import java.util.List;

import dev.codebase.assistant.graph.Code;
import dev.codebase.assistant.graph.GraphExtractors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The languages that are read with tree-sitter instead of regular expressions: Go, Rust, PHP, Ruby and Swift. Each
 * has a real syntax tree, so types, methods and calls are found by what they are, not by how they look. The native
 * libraries come with the dependencies for Linux, macOS and Windows; where they cannot be loaded (another platform)
 * these languages are left to the plain text chunker and have no graph, and the other languages are unaffected.
 */
public final class TreeSitter {

	private static final Logger log = LoggerFactory.getLogger(TreeSitter.class);

	private static final List<LanguageReader> READERS = List.of(new GoReader(), new RustReader(), new PhpReader(),
			new RubyReader(), new SwiftReader());

	/** Versions of the readers: part of a file's fingerprint, so a better reader reaches files indexed before. */
	public static final String VERSION = "ts1";

	private static volatile Boolean available;

	private TreeSitter() {
	}

	/** Whether the native libraries load on this machine. */
	public static boolean available() {
		Boolean known = available;
		if (known == null) {
			synchronized (TreeSitter.class) {
				known = available;
				if (known == null) {
					known = probe();
					available = known;
				}
			}
		}
		return known;
	}

	private static boolean probe() {
		try {
			for (LanguageReader reader : READERS) {
				if (Ast.parse(reader.grammar(), "") == null) {
					log.warn("tree-sitter cannot parse {}: its files are read as plain text", reader.label());
					return false;
				}
			}
			return true;
		}
		catch (Throwable ex) { // LinkageError when the platform has no native library
			log.warn("tree-sitter is not available on this platform ({}): Go, Rust, PHP, Ruby and Swift files are read "
					+ "as plain text", ex.toString());
			return false;
		}
	}

	/** Whether a file is read with tree-sitter: a supported language that is not vendored or generated code. */
	public static boolean supports(String path) {
		return reader(path) != null && available();
	}

	private static LanguageReader reader(String path) {
		String normalized = path.replace('\\', '/');
		if (Code.isAssetOrVendored(normalized)) {
			return null;
		}
		for (LanguageReader reader : READERS) {
			if (reader.supports(normalized)) {
				return reader;
			}
		}
		return null;
	}

	/** The language of a supported file ("go"); null for any other. */
	public static String language(String path) {
		LanguageReader reader = reader(path);
		return reader == null ? null : reader.label();
	}

	/** What the file declares and calls; {@link Reading#EMPTY} for an unsupported or unreadable file. */
	public static Reading read(String path, String content) {
		LanguageReader reader = reader(path);
		if (reader == null || !available() || GraphExtractors.looksGenerated(content)) {
			return Reading.EMPTY;
		}
		try {
			Ast root = Ast.parse(reader.grammar(), content);
			return root == null ? Reading.EMPTY : reader.read(path.replace('\\', '/'), root);
		}
		catch (RuntimeException ex) {
			// One odd file must not take the graph of the whole repository down
			log.debug("Could not read {}: {}", path, ex.toString());
			return Reading.EMPTY;
		}
	}

}
