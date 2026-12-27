package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.authentication.AuthenticationHandlerExecutionResult;
import org.apereo.cas.authentication.Credential;
import org.apereo.cas.authentication.credential.UsernamePasswordCredential;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.web.flow.CasWebflowConfigurer;
import org.apereo.cas.web.flow.CasWebflowConstants;
import org.apereo.cas.web.flow.executor.CasFlowExecutor;
import org.apereo.cas.web.flow.executor.ClientFlowExecutionRepository;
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
 * This is {@link InProgressLoginFlowAuthentication}, the account that a request of the login flow continues to
 * authenticate when the request is a later step of a sign-in, such as a multifactor token submission or the token form
 * of passwordless authentication. Such a step proves a credential for an account the flow established on the server,
 * by an earlier step: a username the request sends along is chosen by the client and ignored by the step's form, so
 * throttling keys the step by that account, read on the server from the flow execution the request resumes.
 *
 * @author Misagh Moayyed
 * @param principal the id of the principal the flow's authentication established for the account: with a username and
 *                  password credential, the principal the handler that checked it established (surrogate
 *                  authentication replaces the authentication's principal with the user being impersonated), otherwise
 *                  the principal of the authentication; null when there is none or it cannot be told, or when a
 *                  resolver of the throttling plan named the account
 * @param username  the username the step is keyed on before it is normalized: the account a resolver of the throttling
 *                  plan names for the step (see {@link LoginFlowStepUsernameResolver}), or else the username the user
 *                  submitted with the username and password credential of the flow's authentication; null when
 *                  neither is known, in which case the step is keyed on the principal, or on its client address
 *                  alone when that is unknown too
 * @since 8.2.0
 */
@Slf4j
public record InProgressLoginFlowAuthentication(@Nullable String principal, @Nullable String username) {
    /**
     * The name of the executor bean of the login flow.
     */
    public static final String LOGIN_FLOW_EXECUTOR_BEAN_NAME = "loginFlowExecutor";

    /**
     * The account of the login flow execution the request resumes, when the request is a later step of a sign-in: a
     * request to the login flow, or to the password reset flow that the login flow executor runs too (see
     * {@link ThrottledRequestFilter#isLoginFlowExecutorRequest(HttpServletRequest)}), whose {@code execution} parameter
     * names an execution that the login flow executor
     * restores, which only an execution that this CAS server issued (an encrypted and signed client-side execution, or
     * one kept in the request's session) passes, that is paused at a state other than the primary login form, and for
     * which either a resolver of the throttling plan names the account the paused step proves a credential for (such as
     * the account a passwordless token form checks, which the user named before any authentication exists) or the
     * conversation carries an authentication. A resolver takes precedence over the authentication, since the step it
     * names checks a credential of that account whatever authentication the conversation carries. With an
     * authentication, the step is keyed on the username the user submitted with its username and password credential,
     * so that the failures of a later step count under the same key as the failures of the password (the principal id
     * may differ from what the user typed, such as {@code jdoe} for {@code jdoe@example.org}), and on its principal when
     * it has no such credential. Anything else, a request outside the login flow, without an execution, with an execution
     * that cannot be restored, paused at the login form (as when a user signed in already signs in again) or with neither
     * an account named by a resolver nor an authentication, is no later step, and keeps the username it names: a request
     * whose execution cannot be restored is refused by the flow before any credential is checked, so its keying matters
     * for no guess. Executions kept in the session are read only when the request has a session, so that reading never
     * creates one. Every request to the login flow that carries an execution is read this way before throttling decides on
     * it, refused requests included, since the key of a later step depends on its account. An execution kept on the client
     * is verified, decrypted, decompressed and deserialized once per request: the repository keeps what it decoded on the
     * request for the flow's own restore of the same execution (see
     * {@link ClientFlowExecutionRepository#getFlowExecutionAheadOfFlow}), and the resolvers and this read only read the
     * execution. An execution kept in the session is restored twice, here and by the flow. The flow execution repository
     * logs its own refusals, such as an execution pinned to another client, for this read as well as for the flow's. This
     * side logs at debug level only. The result is kept on the request, so that it is read once per request.
     *
     * @param applicationContext the application context
     * @param casProperties      the CAS properties
     * @param plan               the throttling plan, whose login flow step resolvers name accounts, if any
     * @param request            the request
     * @return the in-progress authentication, or null when the request is no later step of a sign-in
     */
    public static @Nullable InProgressLoginFlowAuthentication resolve(final ApplicationContext applicationContext,
                                                                      final CasConfigurationProperties casProperties,
                                                                      final @Nullable AuthenticationThrottlingExecutionPlan plan,
                                                                      final HttpServletRequest request) {
        val executionKey = request.getParameter(CasWebflowConstants.PARAMETER_FLOW_EXECUTION_KEY);
        if (StringUtils.isBlank(executionKey) || !ThrottledRequestFilter.isLoginFlowExecutorRequest(request)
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
            val key = repository.parseFlowExecutionKey(executionKey);
            val execution = repository instanceof final ClientFlowExecutionRepository clientRepository
                ? clientRepository.getFlowExecutionAheadOfFlow(key)
                : repository.getFlowExecution(key);
            val session = execution.getActiveSession();
            if (CasWebflowConfigurer.FLOW_ID_LOGIN.equals(session.getDefinition().getId())
                && CasWebflowConstants.STATE_ID_VIEW_LOGIN_FORM.equals(session.getState().getId())) {
                return null;
            }
            val selected = plan != null ? plan.resolveLoginFlowStepUsername(execution) : null;
            if (selected != null) {
                return new InProgressLoginFlowAuthentication(null, selected);
            }
            return Optional.ofNullable(WebUtils.getAuthentication(execution.getConversationScope()))
                .map(InProgressLoginFlowAuthentication::of)
                .orElse(null);
        } catch (final Exception e) {
            LOGGER.debug("Unable to restore the login flow execution of the request: [{}]", e.getMessage());
            LOGGER.trace(e.getMessage(), e);
            return null;
        } finally {
            ExternalContextHolder.setExternalContext(previous);
        }
    }

    /**
     * The account of a later step from the flow's authentication. With a username and password credential, the step is
     * keyed on the username the user submitted with it (which the authentication keeps as it was checked, after a
     * surrogate username was split off), and its principal is the principal the handler that checked that credential
     * established, not the principal of the authentication, which surrogate authentication replaces with the user
     * being impersonated; when no handler result of that credential names a principal, the step has none. Without such
     * a credential, the step is keyed on the principal of the authentication.
     *
     * @param authentication the authentication
     * @return the in-progress authentication
     */
    private static InProgressLoginFlowAuthentication of(final Authentication authentication) {
        val submitted = authentication.getCredentials()
            .stream()
            .filter(UsernamePasswordCredential.class::isInstance)
            .filter(credential -> StringUtils.isNotBlank(credential.getId()))
            .findFirst();
        if (submitted.isPresent()) {
            val credential = submitted.get();
            val principal = authentication.getSuccesses()
                .values()
                .stream()
                .filter(result -> isSameCredential(result.getCredential(), credential))
                .map(AuthenticationHandlerExecutionResult::getPrincipal)
                .filter(Objects::nonNull)
                .map(found -> StringUtils.trimToNull(found.getId()))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
            return new InProgressLoginFlowAuthentication(principal, StringUtils.trim(credential.getId()));
        }
        return new InProgressLoginFlowAuthentication(
            authentication.getPrincipal() != null ? StringUtils.trimToNull(authentication.getPrincipal().getId()) : null, null);
    }

    /**
     * Whether a handler result's credential is the submitted credential: the same credential, or a copy that carries
     * its metadata, as handlers check a copy whose username they transform.
     *
     * @param candidate the credential of the handler result
     * @param submitted the submitted credential
     * @return true or false
     */
    private static boolean isSameCredential(final @Nullable Credential candidate, final Credential submitted) {
        if (candidate instanceof UsernamePasswordCredential) {
            return Objects.equals(candidate, submitted) || Objects.equals(candidate.getCredentialMetadata(), submitted.getCredentialMetadata());
        }
        return false;
    }
}
