package org.apereo.cas.throttle;

import module java.base;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import lombok.Getter;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.webflow.execution.FlowExecutionContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link DefaultAuthenticationThrottlingExecutionPlan}.
 *
 * @author Misagh Moayyed
 * @since 5.3.0
 */
public class DefaultAuthenticationThrottlingExecutionPlan implements AuthenticationThrottlingExecutionPlan {
    @Getter
    private final List<HandlerInterceptor> authenticationThrottleInterceptors = new ArrayList<>();

    private final List<ThrottledRequestFilter> authenticationThrottleFilters = new ArrayList<>();

    private final List<ThrottledUsernameResolver> usernameResolvers = new ArrayList<>();

    private final List<LoginFlowStepUsernameResolver> loginFlowStepUsernameResolvers = new ArrayList<>();

    @Override
    @CanIgnoreReturnValue
    public AuthenticationThrottlingExecutionPlan registerAuthenticationThrottleInterceptor(final HandlerInterceptor handler) {
        this.authenticationThrottleInterceptors.add(handler);
        return this;
    }

    @Override
    @CanIgnoreReturnValue
    public AuthenticationThrottlingExecutionPlan registerAuthenticationThrottleFilter(final ThrottledRequestFilter filter) {
        this.authenticationThrottleFilters.add(filter);
        return this;
    }

    @Override
    @CanIgnoreReturnValue
    public AuthenticationThrottlingExecutionPlan registerUsernameResolver(final ThrottledUsernameResolver resolver) {
        this.usernameResolvers.add(resolver);
        return this;
    }

    @Override
    public String resolveUsername(final HttpServletRequest request, final String username) {
        var resolved = username;
        for (val resolver : usernameResolvers) {
            resolved = StringUtils.defaultIfBlank(resolver.resolve(request, resolved), resolved);
        }
        return resolved;
    }

    @Override
    @CanIgnoreReturnValue
    public AuthenticationThrottlingExecutionPlan registerLoginFlowStepUsernameResolver(final LoginFlowStepUsernameResolver resolver) {
        this.loginFlowStepUsernameResolvers.add(resolver);
        return this;
    }

    @Override
    public @Nullable String resolveLoginFlowStepUsername(final FlowExecutionContext execution) {
        return loginFlowStepUsernameResolvers
            .stream()
            .map(resolver -> StringUtils.trimToNull(resolver.resolve(execution)))
            .filter(Objects::nonNull)
            .findFirst()
            .orElse(null);
    }

    /**
     * The filter that supports a request when any registered filter supports it, and names the username the first
     * registered filter that names one for the request, which also tells whether that username is an account.
     *
     * @return the authentication throttle filter
     */
    @Override
    public ThrottledRequestFilter getAuthenticationThrottleFilter() {
        return new ThrottledRequestFilter() {
            @Override
            public boolean supports(final HttpServletRequest request, final HttpServletResponse response) {
                return authenticationThrottleFilters.stream().anyMatch(filter -> filter.supports(request, response));
            }

            @Override
            public @Nullable String getUsername(final HttpServletRequest request) {
                return authenticationThrottleFilters
                    .stream()
                    .map(filter -> filter.getUsername(request))
                    .filter(Objects::nonNull)
                    .findFirst()
                    .orElse(null);
            }

            @Override
            public boolean isAccountUsername(final HttpServletRequest request) {
                return authenticationThrottleFilters
                    .stream()
                    .filter(filter -> filter.getUsername(request) != null)
                    .findFirst()
                    .map(filter -> filter.isAccountUsername(request))
                    .orElse(Boolean.TRUE);
            }
        };
    }
}
