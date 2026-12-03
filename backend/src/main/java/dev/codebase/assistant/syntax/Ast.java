package dev.codebase.assistant.syntax;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;

import org.treesitter.TSLanguage;
import org.treesitter.TSNode;
import org.treesitter.TSParser;
import org.treesitter.TSTree;

/**
 * A node of a tree-sitter syntax tree, with its text and lines. A thin wrapper: it keeps the tree (and so its native
 * memory) alive for as long as any node is in use, and hides the byte offsets tree-sitter reports.
 */
public final class Ast {

	/** What all nodes of one parse share. */
	private record Document(TSTree tree, byte[] bytes) {
	}

	private final Document document;

	private final TSNode node;

	private Ast(Document document, TSNode node) {
		this.document = document;
		this.node = node;
	}

	/** The syntax tree of the source, or null when it cannot be parsed. */
	public static Ast parse(TSLanguage language, String source) {
		TSParser parser = new TSParser();
		if (!parser.setLanguage(language)) {
			return null;
		}
		TSTree tree = parser.parseString(null, source);
		if (tree == null) {
			return null;
		}
		return new Ast(new Document(tree, source.getBytes(StandardCharsets.UTF_8)), tree.getRootNode());
	}

	public String type() {
		return node.getType();
	}

	public boolean isNamed() {
		return node.isNamed();
	}

	public boolean hasError() {
		return node.hasError();
	}

	/** The source text of the node. */
	public String text() {
		int start = node.getStartByte();
		int end = node.getEndByte();
		return new String(document.bytes, start, Math.max(0, end - start), StandardCharsets.UTF_8);
	}

	/** The child in a named field of the grammar ("name", "body", "parameters"); null when it has none. */
	public Ast field(String name) {
		TSNode child = node.getChildByFieldName(name);
		return child == null || child.isNull() ? null : new Ast(document, child);
	}

	/** The text of a field's child; null when it has none. */
	public String fieldText(String name) {
		Ast child = field(name);
		return child == null ? null : child.text();
	}

	public List<Ast> children() {
		List<Ast> children = new ArrayList<>();
		for (int i = 0; i < node.getChildCount(); i++) {
			children.add(new Ast(document, node.getChild(i)));
		}
		return children;
	}

	/** The children that are named nodes, without punctuation and keywords. */
	public List<Ast> named() {
		List<Ast> children = new ArrayList<>();
		for (int i = 0; i < node.getNamedChildCount(); i++) {
			children.add(new Ast(document, node.getNamedChild(i)));
		}
		return children;
	}

	/** The children of the given types. */
	public List<Ast> named(String... types) {
		Set<String> wanted = Set.of(types);
		return named().stream().filter(child -> wanted.contains(child.type())).toList();
	}

	/** The first named child of one of the types; null when there is none. */
	public Ast firstNamed(String... types) {
		List<Ast> found = named(types);
		return found.isEmpty() ? null : found.get(0);
	}

	/** The descendants of the given types, in source order; the node itself is not included. */
	public List<Ast> find(Set<String> types) {
		List<Ast> found = new ArrayList<>();
		Deque<Ast> pending = new ArrayDeque<>();
		pushChildren(pending, this);
		while (!pending.isEmpty()) {
			Ast next = pending.pop();
			if (types.contains(next.type())) {
				found.add(next);
			}
			pushChildren(pending, next);
		}
		return found;
	}

	public List<Ast> find(String... types) {
		return find(Set.of(types));
	}

	/** Children are pushed in reverse, so they are taken in source order. */
	private static void pushChildren(Deque<Ast> pending, Ast parent) {
		for (int i = parent.node.getChildCount() - 1; i >= 0; i--) {
			pending.push(new Ast(parent.document, parent.node.getChild(i)));
		}
	}

	/** The first line of the node, counted from 1. */
	public int startLine() {
		return node.getStartPoint().getRow() + 1;
	}

	/** The last line of the node, counted from 1; a node that ends at the start of a line ends on the line before. */
	public int endLine() {
		var end = node.getEndPoint();
		return end.getColumn() == 0 && end.getRow() > node.getStartPoint().getRow() ? end.getRow() : end.getRow() + 1;
	}

	public int startByte() {
		return node.getStartByte();
	}

	public int endByte() {
		return node.getEndByte();
	}

	@Override
	public boolean equals(Object other) {
		return other instanceof Ast ast && TSNode.eq(node, ast.node);
	}

	@Override
	public int hashCode() {
		return node.hashCode();
	}

	@Override
	public String toString() {
		return node.getType() + "@" + startLine();
	}

}
