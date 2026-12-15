package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.util.spring.RefreshableHandlerInterceptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.servlet.HandlerInterceptor;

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
