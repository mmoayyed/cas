package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.support.Beans;
import org.apereo.cas.mcp.audit.CasMcpAuditInterceptor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.aop.Pointcut;
import org.springframework.aop.support.StaticMethodMatcherPointcut;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * This is {@link CasMcpDeadlineInterceptor}. It gives the MCP tools that only read but call systems outside of CAS, those
 * advertised with the {@code openWorldHint} annotation, such as LDAP, REST or SCIM sources, SAML2 metadata or certificate
 * revocation lists, a deadline: the tool runs on a virtual thread, and when it has not answered in time the call fails with
 * an error that says so, rather than holding the request until the outside system answers. The MCP Java SDK in use does
 * not cancel tool calls, so this is what bounds the wait of a client. The thread carries the security context, request,
 * client information, locale, and the audited, counted and observed call of the caller, so that the components the tool uses see
 * the same call and the tools it calls in turn are neither audited nor counted again; a tool called by another tool under a deadline runs on that thread,
 * without a deadline of its own.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
@RequiredArgsConstructor
public class CasMcpDeadlineInterceptor implements MethodInterceptor {
    /**
     * The pointcut that selects the MCP tools that only read and call systems outside of CAS.
     */
    public static final Pointcut OPEN_WORLD_READ_TOOLS = new StaticMethodMatcherPointcut() {
        @Override
        public boolean matches(final Method method, final Class<?> targetClass) {
            return isOpenWorldReadTool(method);
        }
    };

    private static final ScopedValue<Boolean> UNDER_DEADLINE = ScopedValue.newInstance();

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    private final ObjectProvider<CasConfigurationProperties> casProperties;

    /**
     * Whether a method is an MCP tool that only reads and calls systems outside of CAS.
     *
     * @param method the method
     * @return true or false
     */
    public static boolean isOpenWorldReadTool(final Method method) {
        val tool = AnnotatedElementUtils.findMergedAnnotation(method, McpTool.class);
        return tool != null && tool.annotations().readOnlyHint() && tool.annotations().openWorldHint();
    }

    @Override
    public Object invoke(final MethodInvocation invocation) throws Throwable {
        if (UNDER_DEADLINE.isBound()) {
            return invocation.proceed();
        }
        val timeout = Beans.newDuration(casProperties.getObject().getMcp().getToolTimeout());
        val securityContext = SecurityContextHolder.getContext();
        val requestAttributes = RequestContextHolder.getRequestAttributes();
        val clientInfo = ClientInfoHolder.getClientInfo();
        val locale = LocaleContextHolder.getLocaleContext();
        val bindings = CasMcpObservationInterceptor.carryObservedCall(CasMcpToolRateLimitInterceptor.carryToolCall(
            CasMcpAuditInterceptor.carryAuditedCall(ScopedValue.where(UNDER_DEADLINE, Boolean.TRUE))));
        val call = executor.submit(() -> {
            SecurityContextHolder.setContext(securityContext);
            RequestContextHolder.setRequestAttributes(requestAttributes);
            ClientInfoHolder.setClientInfo(clientInfo);
            LocaleContextHolder.setLocaleContext(locale);
            try {
                return bindings.call(() -> proceed(invocation));
            } finally {
                SecurityContextHolder.clearContext();
                RequestContextHolder.resetRequestAttributes();
                ClientInfoHolder.clear();
                LocaleContextHolder.resetLocaleContext();
            }
        });
        try {
            return call.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (final TimeoutException e) {
            call.cancel(true);
            LOGGER.warn("MCP tool [{}] did not answer within [{}]", invocation.getMethod().getName(), timeout);
            throw new IllegalStateException("The tool did not answer within %s; a system it calls may be slow or unreachable"
                .formatted(timeout));
        } catch (final ExecutionException e) {
            throw Objects.requireNonNullElse(e.getCause(), e);
        }
    }

    private static Object proceed(final MethodInvocation invocation) throws Exception {
        try {
            return invocation.proceed();
        } catch (final Exception e) {
            throw e;
        } catch (final Throwable e) {
            throw new UndeclaredThrowableException(e);
        }
    }
}
