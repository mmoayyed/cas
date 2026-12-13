package org.apereo.cas.mcp;

import module java.base;

/**
 * This is {@link CasMcpTenantAware}. It marks an MCP tool or resource that may be offered to a caller bound to a tenant:
 * within the tenant of the request it only reads or changes what belongs to that tenant, such as its single sign-on
 * sessions, tokens, events, audit records, devices and consent decisions, resolves people and applications the way the
 * tenant does, or touches nothing that belongs to anyone. Tools and resources without it are deployment-wide, such as
 * registered services, settings and log levels: callers bound to a tenant do not see them and may not call them.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface CasMcpTenantAware {
}
