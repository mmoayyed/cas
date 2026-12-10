package org.apereo.cas.mcp.audit;

import module java.base;
import org.apereo.cas.mcp.CasMcpConfirmationInterceptor;
import org.apereo.cas.mcp.CasMcpOperationNotConfirmedException;
import org.apereo.cas.mcp.CasMcpRedaction;
import org.apereo.cas.mcp.CasMcpToolRateLimitExceededException;
import org.apereo.cas.mcp.oauth.CasMcpBearerTokenAuthentication;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.apache.commons.lang3.StringUtils;
import org.apereo.inspektr.common.spi.PrincipalResolver;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpPrompt;
import org.springframework.ai.mcp.annotation.McpResource;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * This is {@link CasMcpAuditInterceptor}. It wraps every MCP tool, resource and prompt method, outside method security
 * so that denied calls are recorded too, and hands each call to the {@link CasMcpAuditor}: who called, which operation,
 * with which arguments, and whether it succeeded, was denied, was refused for calling a tool too often, or failed.
 * Completions are not recorded: clients ask for them as the person types. A tool that calls other tools, such as explainLogin, is
 * recorded once: calls made while an audited call is running on the same thread are not recorded again, nor are those
 * made on another thread that the audited call hands its work to with {@link #carryAuditedCall(ScopedValue.Carrier)}.
 * Arguments are recorded with their secrets replaced, as {@link CasMcpRedaction} does: tokens, passwords, the secrets of
 * service definitions and of URLs never reach the audit trail, and ticket identifiers are recorded as session references.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@RequiredArgsConstructor
public class CasMcpAuditInterceptor implements MethodInterceptor {
    private static final int MAX_ARGUMENT_LENGTH = 256;

    private static final ScopedValue<Boolean> AUDITED_CALL = ScopedValue.newInstance();

    private final ObjectProvider<CasMcpAuditor> auditor;

    /**
     * Add the audited call running on the current thread, if any, to the bindings of work that is handed to another thread,
     * so that the tools called there are not recorded again. Scoped values are not inherited by threads of an executor.
     *
     * @param carrier the bindings of the work
     * @return the bindings, with the audited call when one is running
     */
    public static ScopedValue.Carrier carryAuditedCall(final ScopedValue.Carrier carrier) {
        return AUDITED_CALL.isBound() ? carrier.where(AUDITED_CALL, AUDITED_CALL.get()) : carrier;
    }

    @Override
    public @Nullable Object invoke(final MethodInvocation invocation) throws Throwable {
        if (AUDITED_CALL.isBound()) {
            return invocation.proceed();
        }
        return ScopedValue.where(AUDITED_CALL, Boolean.TRUE).call(() -> audit(invocation));
    }

    private @Nullable Object audit(final MethodInvocation invocation) throws Throwable {
        try {
            val result = invocation.proceed();
            record(invocation, CasMcpOperation.Outcome.SUCCESS);
            return result;
        } catch (final AccessDeniedException | AuthenticationException e) {
            record(invocation, CasMcpOperation.Outcome.DENIED);
            throw e;
        } catch (final CasMcpOperationNotConfirmedException e) {
            record(invocation, CasMcpOperation.Outcome.NOT_CONFIRMED);
            throw e;
        } catch (final CasMcpToolRateLimitExceededException e) {
            record(invocation, CasMcpOperation.Outcome.THROTTLED);
            throw e;
        } catch (final Throwable e) {
            record(invocation, CasMcpOperation.Outcome.FAILED);
            throw e;
        }
    }

    private void record(final MethodInvocation invocation, final CasMcpOperation.Outcome outcome) {
        val instance = auditor.getIfAvailable();
        if (instance != null) {
            instance.record(new CasMcpOperation(currentOperator(), operationName(invocation.getMethod()),
                arguments(invocation), outcome, currentClient()));
        }
    }

    private static String currentOperator() {
        val authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && StringUtils.isNotBlank(authentication.getName())
            ? authentication.getName()
            : PrincipalResolver.UNKNOWN_USER;
    }

    private static @Nullable String currentClient() {
        return SecurityContextHolder.getContext().getAuthentication() instanceof final CasMcpBearerTokenAuthentication token
            ? token.getClientId()
            : null;
    }

    private static String operationName(final Method method) {
        val tool = method.getAnnotation(McpTool.class);
        if (tool != null) {
            return StringUtils.defaultIfBlank(tool.name(), method.getName());
        }
        val resource = method.getAnnotation(McpResource.class);
        if (resource != null) {
            return StringUtils.defaultIfBlank(resource.uri(), method.getName());
        }
        val prompt = method.getAnnotation(McpPrompt.class);
        return prompt != null ? StringUtils.defaultIfBlank(prompt.name(), method.getName()) : method.getName();
    }

    private static Map<String, String> arguments(final MethodInvocation invocation) {
        val parameters = invocation.getMethod().getParameters();
        val values = invocation.getArguments();
        return IntStream.iterate(0, i -> i < parameters.length && i < values.length, i -> i + 1)
            .filter(i -> values[i] != null && !CasMcpConfirmationInterceptor.isMcpContext(values[i]))
            .boxed()
            .collect(Collectors.toMap(i -> parameters[i].getName(),
                i -> StringUtils.abbreviate(CasMcpRedaction.redactArgument(parameters[i].getName(), values[i]), MAX_ARGUMENT_LENGTH),
                (a, b) -> b, LinkedHashMap::new));
    }
}
