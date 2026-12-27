package org.apereo.cas.web.security;

import module java.base;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.util.spring.SecurityContextUtils;
import org.apereo.cas.web.flow.executor.CasFlowExecutor;
import org.apereo.cas.web.flow.executor.ClientFlowExecutionRepository;
import org.apereo.cas.web.support.WebUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.web.context.HttpRequestResponseHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.webflow.context.ExternalContextHolder;
import org.springframework.webflow.context.servlet.ServletExternalContext;
import org.springframework.webflow.executor.FlowExecutor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link CasWebflowSecurityContextRepository}.
 *
 * @author Misagh Moayyed
 * @since 7.1.0
 */
@RequiredArgsConstructor
@Slf4j
public class CasWebflowSecurityContextRepository implements SecurityContextRepository {
    private static final String LOGIN_FLOW_EXECUTOR_BEAN_NAME = "loginFlowExecutor";

    private final SecurityContextHolderStrategy securityContextHolderStrategy = SecurityContextHolder.getContextHolderStrategy();

    private final ConfigurableApplicationContext applicationContext;

    @Override
    public @NonNull SecurityContext loadContext(final HttpRequestResponseHolder requestResponseHolder) {
        val request = requestResponseHolder.getRequest();
        if (containsContext(request)) {
            val authentication = Objects.requireNonNull(getInProgressAuthentication(request));
            val principal = authentication.getPrincipal();
            return SecurityContextUtils.createSecurityContext(principal, request);
        }
        return securityContextHolderStrategy.createEmptyContext();
    }

    @Override
    public void saveContext(final @NonNull SecurityContext context, final @NonNull HttpServletRequest request, final @NonNull HttpServletResponse response) {
    }

    @Override
    public boolean containsContext(final @NonNull HttpServletRequest request) {
        return getInProgressAuthentication(request) != null;
    }

    /**
     * The authentication of the login in progress in the flow execution the request names, if any. The executor of the
     * login flow is asked first. A client-side execution is restored as a reader ahead of the flow (see
     * {@link ClientFlowExecutionRepository#getFlowExecutionAheadOfFlow}), so that this read, authentication throttling
     * and the flow itself decode it once per request; this read only reads the execution.
     *
     * @param request the request
     * @return the authentication, or null
     */
    private @Nullable Authentication getInProgressAuthentication(final HttpServletRequest request) {
        val flowExecutors = applicationContext.getBeansOfType(FlowExecutor.class)
            .entrySet()
            .stream()
            .filter(entry -> entry.getValue() instanceof CasFlowExecutor)
            .sorted(Comparator.comparing((Map.Entry<String, FlowExecutor> entry) -> !LOGIN_FLOW_EXECUTOR_BEAN_NAME.equals(entry.getKey())))
            .map(entry -> (CasFlowExecutor) entry.getValue())
            .distinct()
            .toList();
        for (val casFlowExecutor : flowExecutors) {
            val flowExecutionRepository = casFlowExecutor.getFlowExecutionRepository();
            val execution = casFlowExecutor.getFlowUrlHandler().getFlowExecutionKey(request);
            if (StringUtils.isNotBlank(execution)) {
                val previous = ExternalContextHolder.getExternalContext();
                try {
                    ExternalContextHolder.setExternalContext(new ServletExternalContext(request.getServletContext(), request, null));
                    val flowExecutionKey = flowExecutionRepository.parseFlowExecutionKey(execution);
                    val flowExecution = flowExecutionRepository instanceof final ClientFlowExecutionRepository clientRepository
                        ? clientRepository.getFlowExecutionAheadOfFlow(flowExecutionKey)
                        : flowExecutionRepository.getFlowExecution(flowExecutionKey);
                    return WebUtils.getAuthentication(flowExecution.getConversationScope());
                } catch (final Exception e) {
                    LOGGER.debug("Unable to determine authentication attempt from the webflow context: [{}]", e.getMessage());
                    LOGGER.trace(e.getMessage(), e);
                } finally {
                    ExternalContextHolder.setExternalContext(previous);
                }
            }
        }
        return null;
    }
}
