package dev.codebase.assistant.graph;

import java.util.List;

import dev.codebase.assistant.graph.CallGraphBuilder.Call;
import dev.codebase.assistant.graph.CallGraphBuilder.CallGraph;
import dev.codebase.assistant.graph.CallGraphBuilder.Method;
import dev.codebase.assistant.graph.CallGraphBuilder.MethodOverride;
import dev.codebase.assistant.graph.CallGraphBuilder.Request;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Stores the call graph of a source; it is read whole, since a query walks it in both directions. */
@Repository
public class CallRepository {

	private final JdbcClient jdbc;

	private final JdbcTemplate template;

	public CallRepository(JdbcClient jdbc, JdbcTemplate template) {
		this.jdbc = jdbc;
		this.template = template;
	}

	/** Replaces the whole call graph of a source in one transaction. */
	@Transactional
	public void replace(long sourceId, CallGraph graph) {
		jdbc.sql("DELETE FROM code_call WHERE source_id = ?").param(sourceId).update();
		jdbc.sql("DELETE FROM code_override WHERE source_id = ?").param(sourceId).update();
		jdbc.sql("DELETE FROM code_request WHERE source_id = ?").param(sourceId).update();
		jdbc.sql("DELETE FROM code_method WHERE source_id = ?").param(sourceId).update();
		template.batchUpdate("""
				INSERT INTO code_method (source_id, id, type_fqn, name, signature, path, start_line, end_line, declared, is_test)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", graph.methods(), 500, (ps, method) -> {
			ps.setLong(1, sourceId);
			ps.setString(2, method.id());
			ps.setString(3, method.typeFqn());
			ps.setString(4, method.name());
			ps.setString(5, method.signature());
			ps.setString(6, method.path());
			ps.setInt(7, method.startLine());
			ps.setInt(8, method.endLine());
			ps.setBoolean(9, method.declared());
			ps.setBoolean(10, method.test());
		});
		template.batchUpdate("INSERT INTO code_call (source_id, caller, callee, line, count) VALUES (?, ?, ?, ?, ?)",
				graph.calls(), 500, (ps, call) -> {
					ps.setLong(1, sourceId);
					ps.setString(2, call.caller());
					ps.setString(3, call.callee());
					ps.setInt(4, call.line());
					ps.setInt(5, call.count());
				});
		template.batchUpdate("INSERT INTO code_override (source_id, method, overridden) VALUES (?, ?, ?)",
				graph.overrides(), 500, (ps, override) -> {
					ps.setLong(1, sourceId);
					ps.setString(2, override.method());
					ps.setString(3, override.overridden());
				});
		template.batchUpdate("INSERT INTO code_request (source_id, caller, method, path, line) VALUES (?, ?, ?, ?, ?)",
				graph.requests(), 500, (ps, request) -> {
					ps.setLong(1, sourceId);
					ps.setString(2, request.caller());
					ps.setString(3, request.method());
					ps.setString(4, request.path());
					ps.setInt(5, request.line());
				});
	}

	public CallGraph load(long sourceId) {
		List<Method> methods = jdbc.sql("""
				SELECT id, type_fqn, name, signature, path, start_line, end_line, declared, is_test AS test
				FROM code_method WHERE source_id = ?""").param(sourceId).query(Method.class).list();
		List<Call> calls = jdbc.sql("SELECT caller, callee, line, count FROM code_call WHERE source_id = ?")
			.param(sourceId)
			.query(Call.class)
			.list();
		List<MethodOverride> overrides = jdbc.sql("SELECT method, overridden FROM code_override WHERE source_id = ?")
			.param(sourceId)
			.query(MethodOverride.class)
			.list();
		List<Request> requests = jdbc.sql("SELECT caller, method, path, line FROM code_request WHERE source_id = ?")
			.param(sourceId)
			.query(Request.class)
			.list();
		return new CallGraph(methods, calls, overrides, requests);
	}

}
