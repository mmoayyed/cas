package org.apereo.cas.web.security;

import module java.base;
import org.apereo.cas.throttle.ClientAddressThrottle;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.www.BasicAuthenticationConverter;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link CasAdministrativeLoginThrottleFilter}, which throttles failed logins to the administrative endpoints of
 * CAS, such as the actuator endpoints and Palantir, whose credentials Spring Security checks, by HTTP Basic or by the
 * administrative login form, outside the throttle of the login flow and the protocol endpoints. A client address that
 * failed too often is answered with {@code 429} and a {@code Retry-After} header, by the rules of failure throttling that
 * {@link ClientAddressThrottle} applies. A login fails when its HTTP Basic credentials are answered with {@code 401}, or
 * when the login form refuses its credentials; a request without credentials, and HTTP Basic credentials sent to
 * protocol endpoints or to endpoints that throttle their failed logins on their own, which check them on their own,
 * are not counted. A login is counted before its credentials are checked and gives its count back when it does not
 * fail, so that guesses sent at the same time cannot all be checked before the first of them fails; a login that gives
 * its count back tells whether it authenticated, as the security context then holds an authentication that is not
 * anonymous, so that only an address that showed valid credentials earns the address concurrency factor.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
@RequiredArgsConstructor
public class CasAdministrativeLoginThrottleFilter extends OncePerRequestFilter {
    /**
     * Prefix of the keys of the throttle records that count failed administrative logins by client address.
     */
    public static final String THROTTLE_KEY_PREFIX = "admin;";

    private static final String REQUEST_ATTRIBUTE_FAILED_LOGIN = CasAdministrativeLoginThrottleFilter.class.getName() + ".failed";

    private static final String BASIC_PREFIX = "Basic ";

    private static final String USERNAME_PARAMETER = "username";

    private final ClientAddressThrottle throttle;

    private final RequestMatcher protocolEndpoints;

    private final RequestMatcher formLogins;

    /**
     * Mark the request as a login that the administrative login form refused.
     *
     * @param request the request
     */
    public static void markFailedLogin(final HttpServletRequest request) {
        request.setAttribute(REQUEST_ATTRIBUTE_FAILED_LOGIN, Boolean.TRUE);
    }

    @Override
    protected boolean shouldNotFilter(final HttpServletRequest request) {
        return !throttle.isEnabled() || !(isBasicLogin(request) || formLogins.matches(request));
    }

    @Override
    protected void doFilterInternal(final HttpServletRequest request, final HttpServletResponse response,
                                    final FilterChain chain)
            throws ServletException, IOException {
        val retryAfter = throttle.reserve(request);
        if (retryAfter.isPresent()) {
            LOGGER.debug("Throttling administrative login from [{}] after repeated authentication failures",
                ClientAddressThrottle.getClientAddress(request));
            response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfter.get().toSeconds()));
            response.sendError(HttpStatus.TOO_MANY_REQUESTS.value(), "Too many failed authentication attempts; try again later");
            return;
        }
        try {
            chain.doFilter(request, response);
        } finally {
            if (response.getStatus() == HttpStatus.UNAUTHORIZED.value() || Boolean.TRUE.equals(request.getAttribute(REQUEST_ATTRIBUTE_FAILED_LOGIN))) {
                throttle.recordFailure(request, attemptedUser(request));
            } else {
                throttle.giveBack(request, new AuthenticationTrustResolverImpl()
                    .isAuthenticated(SecurityContextHolder.getContextHolderStrategy().getContext().getAuthentication()));
            }
        }
    }

    private boolean isBasicLogin(final HttpServletRequest request) {
        return Strings.CI.startsWith(request.getHeader(HttpHeaders.AUTHORIZATION), BASIC_PREFIX) && !protocolEndpoints.matches(request);
    }

    private @Nullable String attemptedUser(final HttpServletRequest request) {
        if (!isBasicLogin(request)) {
            return request.getParameter(USERNAME_PARAMETER);
        }
        try {
            return Optional.ofNullable(new BasicAuthenticationConverter().convert(request))
                .map(token -> token.getPrincipal().toString())
                .orElse(null);
        } catch (final AuthenticationException e) {
            LOGGER.trace("Basic credentials of the request cannot be read", e);
            return null;
        }
    }
}
