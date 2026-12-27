package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.util.NamedObject;
import lombok.val;
import org.jspecify.annotations.NonNull;
import org.springframework.web.servlet.AsyncHandlerInterceptor;
import org.springframework.web.servlet.ModelAndView;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link ThrottledSubmissionHandlerInterceptor}.
 *
 * @author Misagh Moayyed
 * @since 5.0.0
 */
public interface ThrottledSubmissionHandlerInterceptor extends AsyncHandlerInterceptor, NamedObject {

    /**
     * Default bean name.
     */
    String BEAN_NAME = "authenticationThrottle";

    /**
     * Request attribute that marks a failed authentication attempt whose response is not a {@code 401}.
     */
    String REQUEST_ATTRIBUTE_AUTHENTICATION_FAILURE = "casThrottledAuthenticationFailure";

    /**
     * Request attribute that holds the usernames a successful authentication of the request established.
     */
    String REQUEST_ATTRIBUTE_AUTHENTICATION_SUCCESS = "casThrottledAuthenticationSuccess";

    /**
     * Request attribute that holds the usernames of the username and password credentials that failed to authenticate.
     */
    String REQUEST_ATTRIBUTE_FAILED_USERNAMES = "casThrottledFailedUsernames";

    /**
     * Request attribute that marks a request whose client or token credential was verified.
     */
    String REQUEST_ATTRIBUTE_CLIENT_AUTHENTICATION_SUCCESS = "casThrottledClientAuthenticationSuccess";

    /**
     * Mark the request as a failed authentication attempt, for endpoints that must answer a failed
     * attempt with a status other than {@code 401}, such as a SOAP fault.
     *
     * @param request the request
     */
    static void markAuthenticationFailure(final HttpServletRequest request) {
        request.setAttribute(REQUEST_ATTRIBUTE_AUTHENTICATION_FAILURE, Boolean.TRUE);
    }

    /**
     * Whether the request was marked as a failed authentication attempt.
     *
     * @param request the request
     * @return true if marked
     */
    static boolean isAuthenticationFailure(final HttpServletRequest request) {
        return Boolean.TRUE.equals(request.getAttribute(REQUEST_ATTRIBUTE_AUTHENTICATION_FAILURE));
    }

    /**
     * Mark the request as one that authenticated successfully, with the usernames the authentication established, such
     * as the ids of its credentials and of its principal, so that throttling can clear the failures of the request's key
     * once the request completes, if the key names one of them.
     *
     * @param request   the request
     * @param usernames the usernames the authentication established
     */
    static void markAuthenticationSuccess(final HttpServletRequest request, final Collection<String> usernames) {
        val authenticated = new HashSet<>(getAuthenticatedUsernames(request));
        usernames.stream().filter(Objects::nonNull).forEach(authenticated::add);
        request.setAttribute(REQUEST_ATTRIBUTE_AUTHENTICATION_SUCCESS, Set.copyOf(authenticated));
    }

    /**
     * Mark the request as one whose client or token credential was verified, such as the secret, client assertion or
     * certificate of a confidential OAuth client, or a valid access token or JWT presented to an application endpoint.
     * The mark names no username: a client id is never matched against the username a request names, so verifying a
     * client clears no failures of any user, however the request names one. It only tells throttling that the client
     * address showed a valid client or token credential, so that attempts of that address alone at application
     * endpoints may be in progress at the address concurrency factor rather than at the threshold; attempts of the
     * login flow, such as multifactor token submissions, never are.
     *
     * @param request the request
     */
    static void markClientAuthenticationSuccess(final HttpServletRequest request) {
        request.setAttribute(REQUEST_ATTRIBUTE_CLIENT_AUTHENTICATION_SUCCESS, Boolean.TRUE);
    }

    /**
     * Whether the request was marked as one whose client or token credential was verified.
     *
     * @param request the request
     * @return true if marked
     */
    static boolean isClientAuthenticationSuccess(final HttpServletRequest request) {
        return Boolean.TRUE.equals(request.getAttribute(REQUEST_ATTRIBUTE_CLIENT_AUTHENTICATION_SUCCESS));
    }

    /**
     * The usernames that successful authentications of the request established.
     *
     * @param request the request
     * @return the usernames, empty when the request did not authenticate successfully
     */
    @SuppressWarnings("unchecked")
    static Set<String> getAuthenticatedUsernames(final HttpServletRequest request) {
        return request.getAttribute(REQUEST_ATTRIBUTE_AUTHENTICATION_SUCCESS) instanceof final Set<?> usernames
            ? (Set<String>) usernames
            : Set.of();
    }

    /**
     * Mark the request with the usernames of the username and password credentials that failed to authenticate in it,
     * so that throttling counts a failure of the request under the username the request names only when that username
     * is one of them, and under the client address alone otherwise, such as for a credential other than a password sent
     * with a username its form never checks; a later step of a sign-in in the login flow, such as the security questions
     * of a password reset, is keyed by the account the flow established instead, whatever username it sends.
     *
     * @param request   the request
     * @param usernames the usernames whose username and password failed to authenticate
     */
    static void markFailedUsernames(final HttpServletRequest request, final Collection<String> usernames) {
        val failed = new HashSet<>(getFailedUsernames(request));
        usernames.stream().filter(Objects::nonNull).forEach(failed::add);
        request.setAttribute(REQUEST_ATTRIBUTE_FAILED_USERNAMES, Set.copyOf(failed));
    }

    /**
     * The usernames of the username and password credentials that failed to authenticate in the request.
     *
     * @param request the request
     * @return the usernames, empty when no username and password failed to authenticate
     */
    @SuppressWarnings("unchecked")
    static Set<String> getFailedUsernames(final HttpServletRequest request) {
        return request.getAttribute(REQUEST_ATTRIBUTE_FAILED_USERNAMES) instanceof final Set<?> usernames
            ? (Set<String>) usernames
            : Set.of();
    }

    /**
     * No op throttled submission handler interceptor.
     *
     * @return the throttled submission handler interceptor
     */
    static ThrottledSubmissionHandlerInterceptor noOp() {
        return new ThrottledSubmissionHandlerInterceptor() {
        };
    }

    /**
     * Record submission failure.
     *
     * @param request the request
     */
    default void recordSubmissionFailure(final HttpServletRequest request) {
    }

    /**
     * Record a successful authentication, which clears the failures counted for the request.
     *
     * @param request the request
     */
    default void recordSubmissionSuccess(final HttpServletRequest request) {
    }

    /**
     * Determine whether threshold has been exceeded.
     *
     * @param request the request
     * @return true, if successful
     */
    default boolean exceedsThreshold(final HttpServletRequest request) {
        return false;
    }
    

    /**
     * Decrement the throttle so authentication can resume.
     */
    default void release() {
    }

    /**
     * Clear records and remove all.
     */
    default void clear() {
    }

    @Override
    default boolean preHandle(
        final @NonNull HttpServletRequest request,
        final @NonNull HttpServletResponse response,
        final @NonNull Object handler) {
        return true;
    }

    @Override
    default void postHandle(
        final @NonNull HttpServletRequest request,
        final @NonNull HttpServletResponse response,
        final @NonNull Object handler,
        final ModelAndView modelAndView) {
    }

    @Override
    default void afterCompletion(
        final @NonNull HttpServletRequest request,
        final @NonNull HttpServletResponse response,
        final @NonNull Object handler,
        final Exception e) {
    }

    @Override
    default void afterConcurrentHandlingStarted(
        @NonNull final HttpServletRequest request,
        @NonNull final HttpServletResponse response,
        @NonNull final Object handler) {
    }
}
