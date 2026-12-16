package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.mcp.audit.CasMcpAuditor;
import org.apereo.cas.mcp.audit.CasMcpOperation;
import org.apereo.cas.mcp.oauth.CasMcpBearerTokenAuthentication;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcStreamableServerTransportProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.function.ServerRequest;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

/**
 * This is {@link CasMcpSessionBindingFilter}. It binds every MCP session to the user who started it, and to the OAuth
 * client when the user presented an access token, as the MCP specification asks so that a session identifier that leaks
 * cannot be used by anyone else: a request that names a session started by someone else, or one an administrator ended,
 * is answered with {@code 404}, as for a session that does not exist, and the attempt is audited. A request of its owner
 * that reaches a node whose transport does not hold the session is answered with {@code 404} by that transport, and the
 * session stays with the node that started it. The sessions are kept in the {@link CasMcpSessionRegistry}, which forgets
 * a session its client ends. A new session is bound as soon as the transport names it in its response, before the response
 * is written, so a client that names the session right after reading the response always finds it bound.
 * <p>
 * The transport of this node counts every session it started against the largest number of sessions it keeps, until the
 * client ends the session or it is idle for longer than the idle timeout. So that a session that CAS no longer keeps, such as
 * one an administrator ended, does not keep taking a place, every request first closes the sessions of this node that are no
 * longer kept, by handing the transport a request to end each one, as its client would.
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

    private final ObjectProvider<WebMvcStreamableServerTransportProvider> transportProvider;

    @Override
    protected boolean shouldNotFilter(final HttpServletRequest request) {
        return !endpoint.matches(request);
    }

    @Override
    protected void doFilterInternal(final HttpServletRequest request, final HttpServletResponse response,
                                    final FilterChain chain)
            throws ServletException, IOException {
        closeTransportSessions(request, sessionRegistry.unboundSessions());
        val authentication = SecurityContextHolder.getContext().getAuthentication();
        val user = authentication != null ? authentication.getName() : StringUtils.EMPTY;
        val client = currentClient();
        val sessionId = request.getHeader(MCP_SESSION_ID);
        if (StringUtils.isNotBlank(sessionId)) {
            if (!sessionRegistry.use(sessionId, user, client, CasMcpTenants.currentTenant())) {
                if (sessionRegistry.release(sessionId)) {
                    closeTransportSessions(request, Set.of(sessionId));
                }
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
        val tenant = CasMcpTenants.currentTenant();
        val binding = new SessionBindingResponse(response, startedSession -> sessionRegistry.register(startedSession, user, client, tenant));
        chain.doFilter(request, binding);
        val startedSession = response.getHeader(MCP_SESSION_ID);
        if (!binding.isBound() && StringUtils.isNotBlank(startedSession)) {
            sessionRegistry.register(startedSession, user, client, tenant);
        }
    }

    private void closeTransportSessions(final HttpServletRequest request, final Set<String> sessionIds) {
        val transport = sessionIds.isEmpty() ? null : transportProvider.getIfUnique();
        if (transport == null) {
            return;
        }
        for (val sessionId : sessionIds) {
            try {
                val deleteRequest = ServerRequest.create(new SessionDeleteRequest(request, sessionId), List.of());
                val handler = transport.getRouterFunction().route(deleteRequest);
                if (handler.isPresent()) {
                    val status = handler.get().handle(deleteRequest).statusCode();
                    if (status.is2xxSuccessful() || status.value() == HttpStatus.NOT_FOUND.value()) {
                        LOGGER.debug("Closed MCP session [{}] in the transport of this node: [{}]",
                            CasMcpSessionRegistry.referenceOf(sessionId), status);
                    } else {
                        LOGGER.warn("The transport of this node refused to close MCP session [{}] with [{}]; it is tried again later",
                            CasMcpSessionRegistry.referenceOf(sessionId), status);
                        sessionRegistry.retain(sessionId);
                    }
                }
            } catch (final Exception e) {
                LOGGER.warn("Unable to close MCP session [{}] in the transport of this node; it is tried again later: [{}]",
                    CasMcpSessionRegistry.referenceOf(sessionId), e.getMessage());
                sessionRegistry.retain(sessionId);
            }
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

    /**
     * The response to a request that starts a session, which binds the session as soon as the transport sets the session
     * header, before the response is written and sent: the transport writes its response through a message converter that
     * flushes it, and a client may name the session in its next request as soon as it reads it. The session is bound once;
     * should binding it fail here, it is bound once the response is complete.
     */
    private static final class SessionBindingResponse extends HttpServletResponseWrapper {
        private final Consumer<String> binder;

        private final AtomicBoolean bound = new AtomicBoolean();

        SessionBindingResponse(final HttpServletResponse response, final Consumer<String> binder) {
            super(response);
            this.binder = binder;
        }

        @Override
        public void setHeader(final String name, final String value) {
            bind(name, value);
            super.setHeader(name, value);
        }

        @Override
        public void addHeader(final String name, final String value) {
            bind(name, value);
            super.addHeader(name, value);
        }

        boolean isBound() {
            return bound.get();
        }

        private void bind(final String name, final String value) {
            if (Strings.CI.equals(MCP_SESSION_ID, name) && StringUtils.isNotBlank(value) && bound.compareAndSet(false, true)) {
                try {
                    binder.accept(value);
                } catch (final Exception e) {
                    LOGGER.warn("Unable to bind MCP session [{}] before its response is sent: [{}]",
                        CasMcpSessionRegistry.referenceOf(value), e.getMessage());
                    bound.set(false);
                }
            }
        }
    }

    /**
     * The request of a client to end its session, as the transport expects it, made from the request at hand: the method
     * is {@code DELETE} and the session header names the session to end; the rest is the request at hand, and its body
     * is never read.
     */
    private static final class SessionDeleteRequest extends HttpServletRequestWrapper {
        private final String sessionId;

        SessionDeleteRequest(final HttpServletRequest request, final String sessionId) {
            super(request);
            this.sessionId = sessionId;
        }

        @Override
        public String getMethod() {
            return HttpMethod.DELETE.name();
        }

        @Override
        public String getHeader(final String name) {
            return Strings.CI.equals(MCP_SESSION_ID, name) ? sessionId : super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(final String name) {
            return Strings.CI.equals(MCP_SESSION_ID, name) ? Collections.enumeration(List.of(sessionId)) : super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            val names = Collections.list(super.getHeaderNames());
            names.removeIf(name -> Strings.CI.equals(MCP_SESSION_ID, name));
            names.add(MCP_SESSION_ID);
            return Collections.enumeration(names);
        }
    }
}
