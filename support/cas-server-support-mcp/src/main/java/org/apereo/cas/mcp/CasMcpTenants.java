package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.mcp.oauth.CasMcpBearerTokenAuthentication;
import org.apereo.cas.multitenancy.TenantExtractor;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * This is {@link CasMcpTenants}, the tenant of an MCP request. A request names its tenant with the
 * {@value TenantExtractor#HEADER_TENANT_ID} header, or acts in the tenant its caller is bound to; once the request is let
 * through, the tenant is the one of the client information of the request, which is what the tools read. Outside any
 * tenant, the tools are not limited to a tenant and see the records of every tenant, as other administrative endpoints do;
 * within a tenant, they only see the records of that tenant, and records that belong to no tenant are not part of it.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@UtilityClass
public class CasMcpTenants {

    /**
     * The tenant the MCP request at hand acts in.
     *
     * @return the tenant id, or null outside any tenant
     */
    public static @Nullable String currentTenant() {
        val clientInfo = ClientInfoHolder.getClientInfo();
        return clientInfo != null ? StringUtils.trimToNull(clientInfo.getTenant()) : null;
    }

    /**
     * Which records, by the tenant they belong to, are part of the tenant of the MCP request at hand: every record outside
     * any tenant, and only the records of the tenant within it. The tenant is read once, on the thread of the request, when
     * this is called: the streams of ticket registries and other repositories may run in parallel on threads that do not
     * see the client information of the request, so a stream must be filtered with what this returns, never by reading the
     * tenant of the request within the stream.
     *
     * @return the test of the tenant of a record, which may be null
     */
    public static Predicate<@Nullable String> scope() {
        val tenant = currentTenant();
        return recordTenant -> tenant == null || Strings.CI.equals(tenant, StringUtils.trimToNull(recordTenant));
    }

    /**
     * The tenant a caller is bound to, if any: callers whose access token was issued in a tenant, or who are MCP
     * administrators or operators only by the rules of one tenant, may act in that tenant alone.
     *
     * @param authentication the authentication of the caller
     * @return the tenant id, or null when the caller may act in any tenant
     */
    public static @Nullable String boundTenant(final @Nullable Authentication authentication) {
        return authentication instanceof final CasMcpBearerTokenAuthentication token ? token.getTenant() : null;
    }

    /**
     * The tenant the caller of the MCP request at hand is bound to, if any.
     *
     * @return the tenant id, or null when the caller may act in any tenant
     */
    public static @Nullable String boundTenant() {
        return boundTenant(SecurityContextHolder.getContext().getAuthentication());
    }
}
