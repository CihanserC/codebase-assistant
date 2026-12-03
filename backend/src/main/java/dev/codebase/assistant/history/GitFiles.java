package dev.codebase.assistant.history;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import dev.codebase.assistant.ingestion.RepoLoader;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;

/** The files of a commit, read from the Git objects without a checkout. */
public final class GitFiles {

	private GitFiles() {
	}

	/**
	 * The text of every file of the commit that indexing would read: an indexable name, not in an ignored folder,
	 * at most maxBytes, UTF-8 without NUL characters. In path order, at most maxFiles.
	 */
	public static Map<String, String> read(Repository repository, ObjectId commit, int maxFiles, long maxBytes)
			throws IOException {
		Map<String, String> files = new LinkedHashMap<>();
		try (RevWalk walk = new RevWalk(repository); ObjectReader reader = repository.newObjectReader();
				TreeWalk tree = new TreeWalk(reader)) {
			RevCommit revCommit = walk.parseCommit(commit);
			tree.addTree(revCommit.getTree());
			tree.setRecursive(false);
			while (tree.next() && files.size() < maxFiles) {
				if (tree.isSubtree()) {
					if (!RepoLoader.isIgnoredDir(tree.getNameString())) {
						tree.enterSubtree();
					}
					continue;
				}
				if (tree.getFileMode(0) != FileMode.REGULAR_FILE && tree.getFileMode(0) != FileMode.EXECUTABLE_FILE) {
					continue;
				}
				if (!RepoLoader.isIndexable(tree.getNameString())) {
					continue;
				}
				ObjectLoader loader = reader.open(tree.getObjectId(0));
				if (loader.getSize() > maxBytes) {
					continue;
				}
				String text = text(loader.getBytes());
				if (text != null) {
					files.put(tree.getPathString(), text);
				}
			}
		}
		return files;
	}

	/** Null for binary or non-UTF-8 content. */
	public static String text(byte[] bytes) {
		try {
			String text = StandardCharsets.UTF_8.newDecoder()
				.onMalformedInput(CodingErrorAction.REPORT)
				.onUnmappableCharacter(CodingErrorAction.REPORT)
				.decode(ByteBuffer.wrap(bytes))
				.toString();
			return text.indexOf('\0') >= 0 ? null : text;
		}
		catch (CharacterCodingException ex) {
			return null;
		}
	}

}
