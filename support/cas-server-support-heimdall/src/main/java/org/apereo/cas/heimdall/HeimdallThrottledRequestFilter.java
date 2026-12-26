package org.apereo.cas.heimdall;

import module java.base;
import org.apereo.cas.throttle.ThrottledRequestFilter;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpMethod;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Subjects caller authentication on the Heimdall endpoints to authentication throttling, which covers guessing
 * of CAS user passwords on {@code /heimdall/authorize} and of client secrets on {@code /heimdall/authzen}.
 * Only failed caller authentication ({@code 401}) is recorded; denials and malformed requests are not. A caller that
 * authenticates with HTTP Basic credentials is throttled by its client address and the username of those credentials,
 * the CAS user or the client. A CAS user is also counted from every client address, as a login is; a client id is not,
 * since it is no secret and anyone could otherwise lock the policy enforcement point out from every address.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
public class HeimdallThrottledRequestFilter implements ThrottledRequestFilter {
    /**
     * The path of the endpoint whose callers are CAS users.
     */
    public static final String AUTHORIZE_ENDPOINT = HeimdallAuthorizationController.BASE_URL + "/authorize";

    /**
     * The throttled endpoint paths.
     */
    public static final List<String> ENDPOINTS = List.of(
        AUTHORIZE_ENDPOINT,
        HeimdallAuthorizationController.BASE_URL + HeimdallAuthorizationController.AUTHZEN_PATH,
        HeimdallAuthorizationController.BASE_URL + HeimdallAuthorizationController.AUTHZEN_EVALUATIONS_PATH);

    @Override
    public boolean supports(final HttpServletRequest request, final HttpServletResponse response) {
        return isEndpoint(request);
    }

    /**
     * The username of the HTTP Basic credentials a request to a Heimdall endpoint authenticates its caller with: a CAS
     * user on {@code /heimdall/authorize}, an OAuth client on {@code /heimdall/authzen}.
     *
     * @param request the request
     * @return the username, or null when the request is not made to a Heimdall endpoint or carries no Basic credentials
     */
    @Override
    public @Nullable String getUsername(final HttpServletRequest request) {
        return isEndpoint(request) ? ThrottledRequestFilter.getBasicUsername(request) : null;
    }

    /**
     * Whether the username of the request's HTTP Basic credentials is an account whose failures count from every client
     * address: the CAS user of {@code /heimdall/authorize} is, the client id of an AuthZEN caller is not.
     *
     * @param request the request
     * @return true unless the request is made to an AuthZEN endpoint
     */
    @Override
    public boolean isAccountUsername(final HttpServletRequest request) {
        return !isEndpoint(request) || request.getRequestURI().endsWith(AUTHORIZE_ENDPOINT);
    }

    private static boolean isEndpoint(final HttpServletRequest request) {
        return HttpMethod.POST.matches(request.getMethod())
            && ENDPOINTS.stream().anyMatch(request.getRequestURI()::endsWith);
    }
}
