package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.util.spring.RefreshableHandlerInterceptor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.webflow.execution.FlowExecutionContext;
import jakarta.servlet.http.HttpServletRequest;

/**
 * This is {@link AuthenticationThrottlingExecutionPlan}.
 *
 * @author Misagh Moayyed
 * @since 5.3.0
 */
public interface AuthenticationThrottlingExecutionPlan {
    /**
     * Default bean name.
     */
    String BEAN_NAME = "authenticationThrottlingExecutionPlan";

    /**
     * A handler interceptor that runs the throttle interceptors of the plan the provider resolves on every request.
     * The plan and its throttle are rebuilt on a configuration refresh and are not proxied, so an interceptor that held
     * the plan it was registered with would keep throttling with the settings and records of before the refresh, while
     * the actuator endpoint, the admin dashboard and the MCP server unlock users in the new store.
     *
     * @param authenticationThrottlingExecutionPlan the provider of the plan
     * @return the handler interceptor
     */
    static HandlerInterceptor asHandlerInterceptor(final ObjectProvider<AuthenticationThrottlingExecutionPlan> authenticationThrottlingExecutionPlan) {
        return new RefreshableHandlerInterceptor(() -> Optional.ofNullable(authenticationThrottlingExecutionPlan.getIfAvailable())
            .map(AuthenticationThrottlingExecutionPlan::getAuthenticationThrottleInterceptors)
            .orElseGet(List::of));
    }

    /**
     * Register authentication throttle interceptor.
     *
     * @param handler the handler
     * @return the authentication throttling execution plan
     */
    AuthenticationThrottlingExecutionPlan registerAuthenticationThrottleInterceptor(HandlerInterceptor handler);

    /**
     * Register authentication throttle filter.
     *
     * @param filter the filter
     * @return the authentication throttling execution plan
     */
    AuthenticationThrottlingExecutionPlan registerAuthenticationThrottleFilter(ThrottledRequestFilter filter);

    /**
     * Register a resolver of the username a request submits into the username of the account it checks.
     *
     * @param resolver the resolver
     * @return the authentication throttling execution plan
     */
    AuthenticationThrottlingExecutionPlan registerUsernameResolver(ThrottledUsernameResolver resolver);

    /**
     * The username of the account whose credentials a request checks, by the registered resolvers, each applied to the
     * result of the one before it in the order they were registered.
     *
     * @param request  the request
     * @param username the submitted username, never blank
     * @return the username of the account
     */
    String resolveUsername(HttpServletRequest request, String username);

    /**
     * Register a resolver of the account that a step of the login flow proves a credential for.
     *
     * @param resolver the resolver
     * @return the authentication throttling execution plan
     */
    AuthenticationThrottlingExecutionPlan registerLoginFlowStepUsernameResolver(LoginFlowStepUsernameResolver resolver);

    /**
     * The username of the account that the step of the login flow the execution is paused at proves a credential for,
     * as the first registered resolver that names one tells.
     *
     * @param execution the flow execution the request resumes
     * @return the username, or null when no resolver names one
     */
    @Nullable String resolveLoginFlowStepUsername(FlowExecutionContext execution);

    /**
     * Gets authentication throttle interceptor.
     *
     * @return the authentication throttle interceptor
     */
    List<HandlerInterceptor> getAuthenticationThrottleInterceptors();

    /**
     * Gets authentication throttle filter.
     *
     * @return the authentication throttle filter
     */
    ThrottledRequestFilter getAuthenticationThrottleFilter();
}
