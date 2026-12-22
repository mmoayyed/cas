package org.apereo.cas.throttle;

import jakarta.servlet.http.HttpServletRequest;

/**
 * This is {@link ThrottledUsernameResolver}, which turns the username a request submits into the username of the
 * account whose credentials the request checks, for throttling to count failed attempts against. A feature that lets a
 * username carry more than the account, such as surrogate authentication with its {@code surrogate+primary} syntax,
 * registers one with the {@link AuthenticationThrottlingExecutionPlan}, so that changing the rest of the username
 * cannot start a fresh count for the same account.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@FunctionalInterface
public interface ThrottledUsernameResolver {

    /**
     * The username of the account whose credentials the request checks, which depends on the endpoint the request is
     * made to, since a feature may read usernames its own way at some endpoints only.
     *
     * @param request  the request
     * @param username the submitted username, never blank
     * @return the username of the account, or the submitted username when it names the account itself
     */
    String resolve(HttpServletRequest request, String username);
}
