package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.mcp.audit.CasMcpAuditor;
import org.apereo.cas.mcp.audit.CasMcpOperation;
import org.apereo.cas.mcp.oauth.CasMcpBearerTokenAuthentication;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link CasMcpSessionBindingFilter}. It binds every MCP session to the user who started it, and to the OAuth
 * client when the user presented an access token, as the MCP specification asks so that a session identifier that leaks
 * cannot be used by anyone else: a request that names a session started by someone else, a session this node did not
 * start, or one an administrator ended, is answered with {@code 404}, as for a session that does not exist, and the attempt
 * is audited. The sessions are kept in the {@link CasMcpSessionRegistry}, which forgets a session its client ends.
 * <p>
 * It runs after authorization, so the user is known.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
@RequiredArgsConstructor
public class CasMcpSessionBindingFilter extends OncePerRequestFilter {
    /**
     * The header that carries the MCP session identifier.
     */
    public static final String MCP_SESSION_ID = "Mcp-Session-Id";

    private final RequestMatcher endpoint;

    private final ObjectProvider<CasMcpAuditor> auditor;

    private final CasMcpSessionRegistry sessionRegistry;

    @Override
    protected boolean shouldNotFilter(final HttpServletRequest request) {
        return !endpoint.matches(request);
    }

    @Override
    protected void doFilterInternal(final HttpServletRequest request, final HttpServletResponse response,
                                    final FilterChain chain)
            throws ServletException, IOException {
        val authentication = SecurityContextHolder.getContext().getAuthentication();
        val user = authentication != null ? authentication.getName() : StringUtils.EMPTY;
        val client = currentClient();
        val sessionId = request.getHeader(MCP_SESSION_ID);
        if (StringUtils.isNotBlank(sessionId)) {
            if (!sessionRegistry.use(sessionId, user, client)) {
                LOGGER.warn("MCP request of [{}] names a session it did not start", user);
                auditRefusal(user, client);
                response.setStatus(HttpStatus.NOT_FOUND.value());
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.getWriter().write("{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32001,\"message\":\"Session not found\"}}");
                return;
            }
            chain.doFilter(request, response);
            if (HttpMethod.DELETE.matches(request.getMethod()) && HttpStatusCode.valueOf(response.getStatus()).is2xxSuccessful()) {
                sessionRegistry.forget(sessionId);
            }
            return;
        }
        chain.doFilter(request, response);
        val startedSession = response.getHeader(MCP_SESSION_ID);
        if (StringUtils.isNotBlank(startedSession)) {
            sessionRegistry.register(startedSession, user, client);
        }
    }

    private void auditRefusal(final String user, final @Nullable String client) {
        val instance = auditor.getIfAvailable();
        if (instance != null) {
            instance.recordAccess(new CasMcpOperation(user, "session", Map.of(), CasMcpOperation.Outcome.DENIED, client));
        }
    }

    private static @Nullable String currentClient() {
        return SecurityContextHolder.getContext().getAuthentication() instanceof final CasMcpBearerTokenAuthentication token
            ? token.getClientId()
            : null;
    }
}
