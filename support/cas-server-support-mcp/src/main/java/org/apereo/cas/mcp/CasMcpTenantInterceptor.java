package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.mcp.audit.CasMcpOperation;
import lombok.val;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.jspecify.annotations.Nullable;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.access.AccessDeniedException;

/**
 * This is {@link CasMcpTenantInterceptor}. It refuses a caller bound to a tenant any MCP tool, resource or completion that
 * is not marked {@link CasMcpTenantAware}, since such tools read or change what the whole deployment shares, with an
 * {@link AccessDeniedException} that the audit trail records as denied. It runs before method security, so the caller
 * learns that the tool is out of reach of its tenant rather than which role it lacks. Callers that may act in any tenant
 * are not affected, whatever tenant the request names.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
public class CasMcpTenantInterceptor implements MethodInterceptor {
    @Override
    public @Nullable Object invoke(final MethodInvocation invocation) throws Throwable {
        val tenant = CasMcpTenants.boundTenant();
        if (tenant != null && !AnnotatedElementUtils.hasAnnotation(invocation.getMethod(), CasMcpTenantAware.class)) {
            throw new AccessDeniedException("%s %s is not available within tenant %s, since it is not limited to a tenant"
                .formatted(CasMcpOperation.kindOf(invocation.getMethod()), CasMcpOperation.nameOf(invocation.getMethod()), tenant));
        }
        return invocation.proceed();
    }
}
