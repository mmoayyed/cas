package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.mcp.oauth.CasMcpBearerTokenAuthenticationFilter;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpSyncListFilter;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.servlet.function.ServerRequest;

/**
 * Lists to each caller only the tools its roles let it call: the tools that change CAS to callers with the
 * {@code MCP_OPERATOR} role, or with {@link CasMcpBearerTokenAuthenticationFilter#MCP_OPERATOR_STEP_UP} when their token
 * only lacks the {@code mcp:write} scope, so that calling one leads the client to step up; every other tool to callers
 * with the {@code MCP_ADMIN} role. Callers bound to a tenant are only offered the tools marked {@link CasMcpTenantAware}.
 * A hidden tool can still be called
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

    private static final String MCP_PACKAGE = "org.apereo.cas.mcp.";

    private final Set<String> operatorTools;

    private final Set<String> tenantAwareTools;

    /**
     * The names of the tools that change CAS, which require the {@code MCP_OPERATOR} role, among the MCP tools of CAS
     * defined in the application context.
     *
     * @param beanFactory the bean factory
     * @return the tool names
     */
    public static Set<String> findOperatorTools(final ListableBeanFactory beanFactory) {
        return findTools(beanFactory, method -> Optional.ofNullable(method.getAnnotation(PreAuthorize.class))
            .filter(authorize -> Strings.CS.contains(authorize.value(),
                Strings.CS.removeStart(CasMcpBearerTokenAuthenticationFilter.ROLE_MCP_OPERATOR, "ROLE_")))
            .isPresent());
    }

    /**
     * The names of the tools marked {@link CasMcpTenantAware}, which callers bound to a tenant may use, among the MCP tools
     * of CAS defined in the application context.
     *
     * @param beanFactory the bean factory
     * @return the tool names
     */
    public static Set<String> findTenantAwareTools(final ListableBeanFactory beanFactory) {
        return findTools(beanFactory, method -> method.isAnnotationPresent(CasMcpTenantAware.class));
    }

    private static Set<String> findTools(final ListableBeanFactory beanFactory, final Predicate<Method> filter) {
        return Arrays.stream(beanFactory.getBeanNamesForType(Object.class, false, false))
            .map(name -> beanFactory.getType(name, false))
            .filter(Objects::nonNull)
            .map(ClassUtils::getUserClass)
            .filter(type -> type.getName().startsWith(MCP_PACKAGE))
            .flatMap(type -> Arrays.stream(ReflectionUtils.getUniqueDeclaredMethods(type)))
            .filter(filter)
            .flatMap(method -> Optional.ofNullable(method.getAnnotation(McpTool.class))
                .map(tool -> StringUtils.defaultIfBlank(tool.name(), method.getName()))
                .stream())
            .collect(Collectors.toUnmodifiableSet());
    }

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
                if (CasMcpTenants.boundTenant(authentication) != null && !tenantAwareTools.contains(tool.name())) {
                    return false;
                }
                val roles = operatorTools.contains(tool.name())
                    ? Set.of(CasMcpBearerTokenAuthenticationFilter.ROLE_MCP_OPERATOR, CasMcpBearerTokenAuthenticationFilter.MCP_OPERATOR_STEP_UP)
                    : Set.of(CasMcpBearerTokenAuthenticationFilter.ROLE_MCP_ADMIN);
                return authentication.getAuthorities().stream().map(GrantedAuthority::getAuthority).anyMatch(roles::contains);
            })
            .orElse(Boolean.TRUE);
    }
}
