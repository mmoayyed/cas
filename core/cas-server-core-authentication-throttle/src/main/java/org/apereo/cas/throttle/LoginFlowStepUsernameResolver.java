package org.apereo.cas.throttle;

import org.jspecify.annotations.Nullable;
import org.springframework.webflow.execution.FlowExecutionContext;

/**
 * This is {@link LoginFlowStepUsernameResolver}, which names the account that a step of the login flow proves a
 * credential for, when the user named that account in an earlier step and the flow selected it on the server, before
 * any authentication exists: a passwordless token form, for one, checks the token of the account the user named
 * first, whatever username the token submission sends along. A feature with such a step registers one with the
 * {@link AuthenticationThrottlingExecutionPlan}, so that authentication throttling keys the step by that account and a
 * client cannot spread its guesses over usernames of its choice. It is handed the flow execution the request resumes,
 * which the login flow executor restored from what this CAS server issued, and must only read it.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@FunctionalInterface
public interface LoginFlowStepUsernameResolver {

    /**
     * The username of the account the step the execution is paused at proves a credential for.
     *
     * @param execution the flow execution the request resumes, paused at the step
     * @return the username of the account, or null when the step is not one of the feature's or selected no account
     */
    @Nullable String resolve(FlowExecutionContext execution);
}
