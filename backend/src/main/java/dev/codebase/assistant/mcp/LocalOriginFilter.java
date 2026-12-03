package dev.codebase.assistant.mcp;

import java.io.IOException;
import java.net.URI;
import java.util.Set;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Keeps web pages of other sites from using the MCP endpoint through the visitor's browser (DNS rebinding, which the
 * MCP specification asks servers to guard against): a request that names an Origin must come from this machine.
 * MCP clients such as Claude Code send no Origin header, so they are not affected.
 */
@Component
public class LocalOriginFilter extends OncePerRequestFilter {

	private static final Set<String> LOCAL = Set.of("localhost", "127.0.0.1", "[::1]", "::1");

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !request.getRequestURI().startsWith("/mcp");
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String origin = request.getHeader("Origin");
		if (origin != null && !isLocal(origin)) {
			response.sendError(HttpServletResponse.SC_FORBIDDEN, "The MCP endpoint only accepts local origins");
			return;
		}
		chain.doFilter(request, response);
	}

	static boolean isLocal(String origin) {
		try {
			String host = URI.create(origin).getHost();
			return host != null && LOCAL.contains(host);
		}
		catch (IllegalArgumentException ex) {
			return false;
		}
	}

}
