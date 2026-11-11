package dev.codebase.assistant.graph;

import java.util.List;

import dev.codebase.assistant.graph.GraphBuilder.Edge;
import dev.codebase.assistant.graph.GraphBuilder.Graph;
import dev.codebase.assistant.graph.GraphBuilder.Node;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class GraphRepository {

	/** A package with how many types it declares. */
	public record PackageRow(String packageName, int typeCount) {
	}

	/** A dependency between two packages, summed over the type-level edges. */
	public record PackageEdgeRow(String fromPackage, String toPackage, int weight) {
	}

	public record NodeRow(String fqn, String name, String packageName, String kind, String path, int startLine,
			int endLine, int methodCount, boolean test) {
	}

	public record EdgeRow(String fromFqn, String toFqn, String kind, int weight) {
	}

	private final JdbcClient jdbc;

	private final JdbcTemplate template;

	public GraphRepository(JdbcClient jdbc, JdbcTemplate template) {
		this.jdbc = jdbc;
		this.template = template;
	}

	/** Replaces the whole graph of a source in one transaction, so readers never see half a graph. */
	@Transactional
	public void replace(long sourceId, Graph graph) {
		jdbc.sql("DELETE FROM code_edge WHERE source_id = ?").param(sourceId).update();
		jdbc.sql("DELETE FROM code_node WHERE source_id = ?").param(sourceId).update();
		template.batchUpdate("""
				INSERT INTO code_node (source_id, fqn, name, package_name, kind, path, start_line, end_line, method_count, is_test)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", graph.nodes(), 500, (ps, node) -> {
			ps.setLong(1, sourceId);
			ps.setString(2, node.fqn());
			ps.setString(3, node.name());
			ps.setString(4, node.packageName());
			ps.setString(5, node.kind());
			ps.setString(6, node.path());
			ps.setInt(7, node.startLine());
			ps.setInt(8, node.endLine());
			ps.setInt(9, node.methodCount());
			ps.setBoolean(10, node.test());
		});
		template.batchUpdate("""
				INSERT INTO code_edge (source_id, from_fqn, to_fqn, kind, weight) VALUES (?, ?, ?, ?, ?)""",
				graph.edges(), 500, (ps, edge) -> {
					ps.setLong(1, sourceId);
					ps.setString(2, edge.from());
					ps.setString(3, edge.to());
					ps.setString(4, edge.kind());
					ps.setInt(5, edge.weight());
				});
	}

	private static final String NODE_COLUMNS = "fqn, name, package_name, kind, path, start_line, end_line, method_count, "
			+ "is_test AS test";

	/** "includeTests = false" hides test types and every edge that touches one. */
	public List<PackageRow> packages(long sourceId, boolean includeTests) {
		return jdbc.sql("""
				SELECT package_name, count(*) AS type_count
				FROM code_node WHERE source_id = ? AND (? OR NOT is_test)
				GROUP BY package_name ORDER BY package_name""")
			.params(sourceId, includeTests)
			.query(PackageRow.class)
			.list();
	}

	public List<PackageEdgeRow> packageEdges(long sourceId, boolean includeTests) {
		return jdbc.sql("""
				SELECT f.package_name AS from_package, t.package_name AS to_package, sum(e.weight)::int AS weight
				FROM code_edge e
				JOIN code_node f ON f.source_id = e.source_id AND f.fqn = e.from_fqn
				JOIN code_node t ON t.source_id = e.source_id AND t.fqn = e.to_fqn
				WHERE e.source_id = ? AND f.package_name <> t.package_name
				  AND (? OR NOT (f.is_test OR t.is_test))
				GROUP BY f.package_name, t.package_name""")
			.params(sourceId, includeTests)
			.query(PackageEdgeRow.class)
			.list();
	}

	/** All types of a source. */
	public List<NodeRow> nodes(long sourceId, boolean includeTests) {
		return jdbc.sql("SELECT " + NODE_COLUMNS
				+ " FROM code_node WHERE source_id = ? AND (? OR NOT is_test) ORDER BY package_name, fqn")
			.params(sourceId, includeTests)
			.query(NodeRow.class)
			.list();
	}

	/** All type-level edges of a source. */
	public List<EdgeRow> edges(long sourceId, boolean includeTests) {
		return jdbc.sql("""
				SELECT e.from_fqn, e.to_fqn, e.kind, e.weight
				FROM code_edge e
				JOIN code_node f ON f.source_id = e.source_id AND f.fqn = e.from_fqn
				JOIN code_node t ON t.source_id = e.source_id AND t.fqn = e.to_fqn
				WHERE e.source_id = ? AND (? OR NOT (f.is_test OR t.is_test))""")
			.params(sourceId, includeTests)
			.query(EdgeRow.class)
			.list();
	}

	/** The types declared in a file, outermost first; used to jump from a cited snippet to the graph. */
	public List<NodeRow> nodesInFile(long sourceId, String path) {
		return jdbc.sql("SELECT " + NODE_COLUMNS
				+ " FROM code_node WHERE source_id = ? AND path = ? ORDER BY start_line, fqn")
			.params(sourceId, path)
			.query(NodeRow.class)
			.list();
	}

}
