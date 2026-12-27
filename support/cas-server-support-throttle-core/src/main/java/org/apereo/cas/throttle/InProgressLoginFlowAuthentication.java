package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.web.flow.CasWebflowConfigurer;
import org.apereo.cas.web.flow.CasWebflowConstants;
import org.apereo.cas.web.flow.executor.CasFlowExecutor;
import org.apereo.cas.web.support.WebUtils;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationContext;
import org.springframework.webflow.context.ExternalContextHolder;
import org.springframework.webflow.context.servlet.ServletExternalContext;
import jakarta.servlet.http.HttpServletRequest;

/**
 * This is {@link InProgressLoginFlowAuthentication}, the principal that a request of the login flow continues to
 * authenticate when the request is a later step of a sign-in whose credential step has completed, such as a multifactor
 * token submission. Such a step names no username of its own: a username the request sends along is chosen by the
 * client and ignored by the step's form, so throttling keys the step by the principal the flow's authentication
 * established, read on the server from the flow execution the request resumes.
 *
 * @author Misagh Moayyed
 * @param principal the id of the principal the flow's authentication established, or null when it has none, in which
 *                  case the step is throttled by its client address alone
 * @since 8.2.0
 */
@Slf4j
public record InProgressLoginFlowAuthentication(@Nullable String principal) {
    /**
     * The name of the executor bean of the login flow.
     */
    public static final String LOGIN_FLOW_EXECUTOR_BEAN_NAME = "loginFlowExecutor";

    /**
     * The in-progress authentication of the login flow execution the request resumes, when the request is a later step
     * of a sign-in: a request to the login flow whose {@code execution} parameter names an execution that the login flow
     * executor restores, which only an execution that this CAS server issued (an encrypted and signed client-side
     * execution, or one kept in the request's session) passes, that is paused at a state other than the primary login
     * form and whose conversation carries an authentication. Anything else, a request outside the login flow, without
     * an execution, with an execution that cannot be restored, paused at the login form (as when a user signed in
     * already signs in again) or without an authentication, is no later step, and keeps the username it names: a
     * request whose execution cannot be restored is refused by the flow before any credential is checked, so its keying
     * matters for no guess. Executions kept in the session are read only when the request has a session, so that reading
     * never creates one. Every request to the login flow that carries an execution is read this way before throttling
     * decides on it, refused requests included, since the key of a later step depends on the principal: an execution
     * kept on the client is verified, decrypted, decompressed and deserialized once more than the flow does, and the
     * flow execution repository logs its own refusals, such as an execution pinned to another client, for this read as
     * well as for the flow's. This side logs at debug level only. The result is kept on the request, so that it is read
     * once per request.
     *
     * @param applicationContext the application context
     * @param casProperties      the CAS properties
     * @param request            the request
     * @return the in-progress authentication, or null when the request is no later step of a sign-in
     */
    public static @Nullable InProgressLoginFlowAuthentication resolve(final ApplicationContext applicationContext,
                                                                      final CasConfigurationProperties casProperties,
                                                                      final HttpServletRequest request) {
        val executionKey = request.getParameter(CasWebflowConstants.PARAMETER_FLOW_EXECUTION_KEY);
        if (StringUtils.isBlank(executionKey) || !ThrottledRequestFilter.isLoginFlowRequest(request)
            || !applicationContext.containsBean(LOGIN_FLOW_EXECUTOR_BEAN_NAME)
            || (casProperties.getWebflow().getSession().isStorage() && request.getSession(false) == null)) {
            return null;
        }
        val previous = ExternalContextHolder.getExternalContext();
        try {
            if (!(applicationContext.getBean(LOGIN_FLOW_EXECUTOR_BEAN_NAME) instanceof final CasFlowExecutor flowExecutor)) {
                return null;
            }
            ExternalContextHolder.setExternalContext(new ServletExternalContext(request.getServletContext(), request, null));
            val repository = flowExecutor.getFlowExecutionRepository();
            val execution = repository.getFlowExecution(repository.parseFlowExecutionKey(executionKey));
            val session = execution.getActiveSession();
            if (CasWebflowConfigurer.FLOW_ID_LOGIN.equals(session.getDefinition().getId())
                && CasWebflowConstants.STATE_ID_VIEW_LOGIN_FORM.equals(session.getState().getId())) {
                return null;
            }
            return Optional.ofNullable(WebUtils.getAuthentication(execution.getConversationScope()))
                .map(authentication -> new InProgressLoginFlowAuthentication(
                    authentication.getPrincipal() != null ? StringUtils.trimToNull(authentication.getPrincipal().getId()) : null))
                .orElse(null);
        } catch (final Exception e) {
            LOGGER.debug("Unable to restore the login flow execution of the request: [{}]", e.getMessage());
            LOGGER.trace(e.getMessage(), e);
            return null;
        } finally {
            ExternalContextHolder.setExternalContext(previous);
        }
    }
}
