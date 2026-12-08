package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.mcp.oauth.CasMcpBearerTokenAuthenticationFilter;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpSyncListFilter;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.function.ServerRequest;

/**
 * Lists to each caller only the tools its roles let it call: the tools that change CAS to callers with the
 * {@code MCP_OPERATOR} role, or with {@link CasMcpBearerTokenAuthenticationFilter#MCP_OPERATOR_STEP_UP} when their token
 * only lacks the {@code mcp:write} scope, so that calling one leads the client to step up; every other tool to callers
 * with the {@code MCP_ADMIN} role. A hidden tool can still be called
 * by name, which the role check of the tool itself refuses; the filter only keeps clients and their models from being
 * offered tools they cannot use. The caller is the Spring Security authentication of the MCP request, which
 * {@link #toTransportContext(ServerRequest)} puts in the transport context of the request; without it, every tool is listed.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@RequiredArgsConstructor
public class CasMcpToolListFilter implements McpSyncListFilter<McpSchema.Tool> {
    /**
     * The transport context key of the authentication of the MCP request.
     */
    public static final String AUTHENTICATION = CasMcpToolListFilter.class.getName() + ".authentication";

    private final Set<String> operatorTools;

    /**
     * The transport context of an MCP request: the authentication of its caller, when there is one.
     *
     * @param request the request
     * @return the transport context
     */
    public static McpTransportContext toTransportContext(final ServerRequest request) {
        val authentication = Optional.ofNullable(SecurityContextHolder.getContext().getAuthentication())
            .or(() -> request.principal().filter(Authentication.class::isInstance).map(Authentication.class::cast));
        return authentication
            .map(value -> McpTransportContext.create(Map.of(AUTHENTICATION, value)))
            .orElse(McpTransportContext.EMPTY);
    }

    @Override
    public boolean isVisible(final McpTransportContext transportContext, final McpSchema.Tool tool) {
        return Optional.ofNullable(transportContext.get(AUTHENTICATION))
            .filter(Authentication.class::isInstance)
            .map(Authentication.class::cast)
            .map(authentication -> {
                val roles = operatorTools.contains(tool.name())
                    ? Set.of(CasMcpBearerTokenAuthenticationFilter.ROLE_MCP_OPERATOR, CasMcpBearerTokenAuthenticationFilter.MCP_OPERATOR_STEP_UP)
                    : Set.of(CasMcpBearerTokenAuthenticationFilter.ROLE_MCP_ADMIN);
                return authentication.getAuthorities().stream().map(GrantedAuthority::getAuthority).anyMatch(roles::contains);
            })
            .orElse(Boolean.TRUE);
    }
}
