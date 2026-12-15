package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.mcp.audit.CasMcpAuditor;
import org.apereo.cas.mcp.audit.CasMcpOperation;
import org.apereo.cas.mcp.oauth.CasMcpBearerTokenAuthentication;
import org.apereo.cas.multitenancy.TenantDefinition;
import org.apereo.cas.multitenancy.TenantExtractor;
import org.apereo.cas.multitenancy.TenantsManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.SerializationUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.jspecify.annotations.Nullable;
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
 * This is {@link CasMcpTenantFilter}, which decides the tenant an authenticated MCP request acts in. The request names its
 * tenant with the {@value TenantExtractor#HEADER_TENANT_ID} header, and a tenant that CAS does not know is refused with
 * {@code 400}, rather than taken as no tenant at all. A caller bound to a tenant acts in that tenant when the request names
 * none, and is refused with {@code 403} when it names another; other callers act in the tenant the request names, or
 * outside any tenant. The tenant is set on the client information of the request, which the tools, the audit trail and
 * the session registry read. It is set on a copy, and the client information of the thread is restored afterwards: threads
 * inherit the client information of the thread that started them, so changing it in place would move the requests of
 * other threads into this tenant. Refusals are audited.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
@RequiredArgsConstructor
public class CasMcpTenantFilter extends OncePerRequestFilter {
    private final RequestMatcher endpoint;

    private final ObjectProvider<TenantsManager> tenantsManager;

    private final ObjectProvider<CasMcpAuditor> auditor;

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
        val requested = StringUtils.trimToNull(request.getHeader(TenantExtractor.HEADER_TENANT_ID));
        val bound = CasMcpTenants.boundTenant(authentication);
        val tenant = Objects.requireNonNullElse(requested, StringUtils.defaultString(bound));
        val definition = StringUtils.isNotBlank(tenant) ? findTenant(tenant) : Optional.<TenantDefinition>empty();
        if (requested != null && definition.isEmpty()) {
            LOGGER.debug("MCP request of [{}] names a tenant that is not known", user);
            refuse(response, HttpStatus.BAD_REQUEST, user, requested, "Unknown tenant");
            return;
        }
        if (bound != null && (definition.isEmpty() || !Strings.CI.equals(bound, definition.get().getId()))) {
            LOGGER.warn("MCP request of [{}] names a tenant other than the tenant [{}] it is bound to", user, bound);
            refuse(response, HttpStatus.FORBIDDEN, user, tenant, "The caller may only act in its own tenant");
            return;
        }
        val previous = ClientInfoHolder.getClientInfo();
        val clientInfo = previous != null ? SerializationUtils.clone(previous) : ClientInfo.from(request);
        ClientInfoHolder.setClientInfo(clientInfo.setTenant(definition.map(TenantDefinition::getId).orElse(null)));
        try {
            chain.doFilter(request, response);
        } finally {
            if (previous != null) {
                ClientInfoHolder.setClientInfo(previous);
            } else {
                ClientInfoHolder.clear();
            }
        }
    }

    private Optional<TenantDefinition> findTenant(final String tenant) {
        val manager = tenantsManager.getIfAvailable();
        return manager != null ? manager.findTenant(tenant) : Optional.empty();
    }

    private void refuse(final HttpServletResponse response, final HttpStatus status, final String user,
                        final String tenant, final String message)
            throws IOException {
        val instance = auditor.getIfAvailable();
        if (instance != null) {
            instance.recordAccess(new CasMcpOperation(user, "tenant", Map.of("tenant", tenant),
                CasMcpOperation.Outcome.DENIED, currentClient()));
        }
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32600,\"message\":\"%s\"}}".formatted(message));
    }

    private static @Nullable String currentClient() {
        return SecurityContextHolder.getContext().getAuthentication() instanceof final CasMcpBearerTokenAuthentication token
            ? token.getClientId()
            : null;
    }
}
