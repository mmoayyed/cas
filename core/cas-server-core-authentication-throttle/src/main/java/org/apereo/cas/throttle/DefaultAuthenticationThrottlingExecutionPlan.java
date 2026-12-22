package org.apereo.cas.throttle;

import module java.base;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import lombok.Getter;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.springframework.web.servlet.HandlerInterceptor;
import jakarta.servlet.http.HttpServletRequest;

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
    public ThrottledRequestFilter getAuthenticationThrottleFilter() {
        return (request, response) -> authenticationThrottleFilters
            .stream()
            .anyMatch(filter -> filter.supports(request, response));
    }
}
