package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.mcp.audit.CasMcpAuditor;
import org.apereo.cas.mcp.audit.CasMcpOperation;
import org.apereo.cas.mcp.oauth.CasMcpBearerTokenAuthentication;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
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
 * cannot be used by anyone else: a request that names a session started by someone else, or a session this node did not
 * start, is answered with {@code 404}, as for a session that does not exist, and the attempt is audited. A binding lasts as
 * long as an idle session does, and no more bindings are kept than twice the number of sessions allowed.
 * <p>
 * It runs after authorization, so the user is known.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
public class CasMcpSessionBindingFilter extends OncePerRequestFilter {
    /**
     * The header that carries the MCP session identifier.
     */
    public static final String MCP_SESSION_ID = "Mcp-Session-Id";

    private final RequestMatcher endpoint;

    private final ObjectProvider<CasMcpAuditor> auditor;

    private final Cache<String, String> bindings;

    public CasMcpSessionBindingFilter(final RequestMatcher endpoint, final ObjectProvider<CasMcpAuditor> auditor,
                                      final Duration sessionIdleTimeout, final long maxSessions) {
        this.endpoint = endpoint;
        this.auditor = auditor;
        val builder = Caffeine.newBuilder().maximumSize(Math.max(1L, maxSessions) * 2);
        this.bindings = (sessionIdleTimeout.isPositive() ? builder.expireAfterAccess(sessionIdleTimeout) : builder).build();
    }

    @Override
    protected boolean shouldNotFilter(final HttpServletRequest request) {
        return !endpoint.matches(request);
    }

    @Override
    protected void doFilterInternal(final HttpServletRequest request, final HttpServletResponse response,
                                    final FilterChain chain)
            throws ServletException, IOException {
        val owner = currentOwner();
        val sessionId = request.getHeader(MCP_SESSION_ID);
        if (StringUtils.isNotBlank(sessionId)) {
            if (!owner.equals(bindings.getIfPresent(sessionId))) {
                LOGGER.warn("MCP request of [{}] names a session it did not start", owner);
                auditRefusal();
                response.setStatus(HttpStatus.NOT_FOUND.value());
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.getWriter().write("{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32001,\"message\":\"Session not found\"}}");
                return;
            }
            chain.doFilter(request, response);
            return;
        }
        chain.doFilter(request, response);
        val startedSession = response.getHeader(MCP_SESSION_ID);
        if (StringUtils.isNotBlank(startedSession)) {
            bindings.put(startedSession, owner);
        }
    }

    private void auditRefusal() {
        val instance = auditor.getIfAvailable();
        if (instance != null) {
            val authentication = SecurityContextHolder.getContext().getAuthentication();
            val client = authentication instanceof final CasMcpBearerTokenAuthentication token ? token.getClientId() : null;
            instance.recordAccess(new CasMcpOperation(authentication != null ? authentication.getName() : StringUtils.EMPTY,
                "session", Map.of(), CasMcpOperation.Outcome.DENIED, client));
        }
    }

    private static String currentOwner() {
        val authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            return StringUtils.EMPTY;
        }
        return authentication instanceof final CasMcpBearerTokenAuthentication token
            ? authentication.getName() + '|' + token.getClientId()
            : authentication.getName();
    }
}
