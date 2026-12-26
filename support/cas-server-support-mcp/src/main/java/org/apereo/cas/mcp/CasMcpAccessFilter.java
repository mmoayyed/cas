package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.mcp.audit.CasMcpAuditor;
import org.apereo.cas.mcp.audit.CasMcpOperation;
import org.apereo.cas.throttle.ClientAddressThrottle;
import org.apereo.cas.util.EncodingUtils;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apereo.inspektr.common.spi.PrincipalResolver;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.filter.OncePerRequestFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link CasMcpAccessFilter}. It guards the MCP endpoint before any credentials are checked:
 * <ul>
 *     <li>A request with an {@code Origin} header is refused with {@code 403} unless the origin is that of CAS itself, or one
 *     that the CORS settings of CAS allow, as the Streamable HTTP transport requires against DNS rebinding. Clients that do
 *     not run in a browser send no {@code Origin} and are not affected.</li>
 *     <li>A client address that failed to authenticate too often is answered with {@code 429} and a {@code Retry-After}
 *     header, by the rules of the authentication throttling of CAS: once the window that opened with its first failure
 *     counts as many failures as the threshold, the address is refused until the window closes, and locked for the lock
 *     window, which grows with repeated locks. Nothing is throttled while the threshold or range is not set.</li>
 *     <li>Requests refused by authentication or authorization are recorded in the audit trail: a failed authentication
 *     with the user name it was attempted for (a request without credentials, which MCP clients send to discover how to
 *     authenticate, is neither recorded nor counted), an access token that lacks the scope a request needs, which asks the client
 *     to step up, and a caller without an MCP role.</li>
 * </ul>
 * Failures are counted only while throttling is on, as throttle records of their own, keyed by the client address, in the
 * store of authentication throttling, so that they are listed and unlocked with other throttled attempts and shared by the
 * nodes of a cluster that keeps throttle records in a shared store; without a throttle store, each node counts its own.
 * Requests that carry credentials are counted before their credentials are checked, and give their count back when they
 * do not fail, so that guesses sent at the same time cannot all be checked before the first of them fails: no more of
 * them than the threshold, until a request from the address authenticates. Since every client behind an address shares
 * its key, an address whose request authenticated on this node is then held back only at a multiple of the threshold,
 * the address concurrency factor, until one of its requests fails, so that a signed-in client's many requests at once
 * do not hold one another back.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
@RequiredArgsConstructor
public class CasMcpAccessFilter extends OncePerRequestFilter {
    /**
     * Request attribute that names the person behind an access token, once the token is found.
     */
    public static final String REQUEST_ATTRIBUTE_PRINCIPAL = CasMcpAccessFilter.class.getName() + ".principal";

    /**
     * Request attribute that names the OAuth client of an access token, once the token is found.
     */
    public static final String REQUEST_ATTRIBUTE_CLIENT = CasMcpAccessFilter.class.getName() + ".client";

    /**
     * Prefix of the keys of the throttle records that count failed MCP authentications by client address.
     */
    public static final String THROTTLE_KEY_PREFIX = "mcp;";

    private static final String BASIC_PREFIX = "Basic ";

    private static final String INSUFFICIENT_SCOPE = "insufficient_scope";

    private static final String SCOPE = "scope";

    private static final int HTTPS_PORT = 443;

    private static final int HTTP_PORT = 80;

    private final RequestMatcher endpoint;

    private final CasConfigurationProperties casProperties;

    private final ObjectProvider<CasMcpAuditor> auditor;

    private final ObjectProvider<ThrottledSubmissionsStore> throttledSubmissionsStore;

    private final ObjectProvider<MeterRegistry> meterRegistry;

    @Getter(value = AccessLevel.PRIVATE, lazy = true)
    private final ClientAddressThrottle clientAddressThrottle =
        new ClientAddressThrottle(casProperties, throttledSubmissionsStore, THROTTLE_KEY_PREFIX, meterRegistry);

    @Override
    protected boolean shouldNotFilter(final HttpServletRequest request) {
        return !endpoint.matches(request);
    }

    @Override
    protected void doFilterInternal(final HttpServletRequest request, final HttpServletResponse response,
                                    final FilterChain chain)
            throws ServletException, IOException {
        val origin = request.getHeader(HttpHeaders.ORIGIN);
        if (StringUtils.isNotBlank(origin) && !isAllowedOrigin(origin)) {
            LOGGER.warn("Refusing MCP request from origin [{}]", origin);
            audit(request, "origin", Map.of(HttpHeaders.ORIGIN, origin), CasMcpOperation.Outcome.DENIED);
            refuse(response, HttpStatus.FORBIDDEN, "The origin of the request is not allowed");
            return;
        }
        val retryAfter = StringUtils.isNotBlank(request.getHeader(HttpHeaders.AUTHORIZATION))
            ? getClientAddressThrottle().reserve(request)
            : Optional.<Duration>empty();
        if (retryAfter.isPresent()) {
            LOGGER.debug("Throttling MCP request from [{}] after repeated authentication failures", ClientAddressThrottle.getClientAddress(request));
            audit(request, "authentication", Map.of(), CasMcpOperation.Outcome.THROTTLED);
            response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(Math.max(1L, retryAfter.get().toSeconds())));
            refuse(response, HttpStatus.TOO_MANY_REQUESTS, "Too many failed authentication attempts; try again later");
            return;
        }
        try {
            chain.doFilter(request, response);
        } finally {
            recordRefusal(request, response);
        }
    }

    /**
     * Whether a browser may call the MCP endpoint from an origin: the origin of CAS, or one allowed by the CORS settings
     * of CAS when CORS is turned on. Origins are compared without the default port of their scheme, which browsers never
     * send, so a server name such as {@code https://cas.example.org:443} matches the origin {@code https://cas.example.org}.
     *
     * @param origin the origin
     * @return true or false
     */
    protected boolean isAllowedOrigin(final String origin) {
        val casOrigin = toOrigin(casProperties.getServer().getName());
        if (casOrigin != null && Strings.CI.equals(toOrigin(origin), casOrigin)) {
            return true;
        }
        val cors = casProperties.getHttpWebRequest().getCors();
        if (!cors.isEnabled()) {
            return false;
        }
        val configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(cors.getAllowOrigins());
        configuration.setAllowedOriginPatterns(cors.getAllowOriginPatterns());
        return configuration.checkOrigin(origin) != null;
    }

    /**
     * Record the outcome of the request once the security chain decided it: a failed authentication with credentials is
     * counted as a failure of the client address, when failed authentications are throttled at all, and audited; refused
     * authorizations are audited. Any other request gives back the count it took when it started, telling whether its
     * credentials authenticated, as the security context holds an authentication that is not anonymous.
     *
     * @param request  the request
     * @param response the response
     */
    private void recordRefusal(final HttpServletRequest request, final HttpServletResponse response) {
        val failed = response.getStatus() == HttpStatus.UNAUTHORIZED.value() && StringUtils.isNotBlank(request.getHeader(HttpHeaders.AUTHORIZATION));
        if (failed) {
            getClientAddressThrottle().recordFailure(request, attemptedUser(request));
            audit(request, "authentication", Map.of(), CasMcpOperation.Outcome.UNAUTHENTICATED);
            return;
        }
        getClientAddressThrottle().giveBack(request, isAuthenticated());
        if (response.getStatus() == HttpStatus.FORBIDDEN.value()) {
            val challenge = StringUtils.defaultString(response.getHeader(HttpHeaders.WWW_AUTHENTICATE));
            if (Strings.CS.contains(challenge, INSUFFICIENT_SCOPE)) {
                audit(request, SCOPE, Map.of(SCOPE, StringUtils.defaultString(
                    StringUtils.substringBetween(challenge, "scope=\"", "\""))), CasMcpOperation.Outcome.INSUFFICIENT_SCOPE);
            } else {
                audit(request, "role", Map.of(), CasMcpOperation.Outcome.DENIED);
            }
        }
    }

    private static boolean isAuthenticated() {
        return new AuthenticationTrustResolverImpl().isAuthenticated(SecurityContextHolder.getContextHolderStrategy().getContext().getAuthentication());
    }

    private void audit(final HttpServletRequest request, final String operation, final Map<String, String> arguments,
                       final CasMcpOperation.Outcome outcome) {
        val instance = auditor.getIfAvailable();
        if (instance != null) {
            val client = (String) request.getAttribute(REQUEST_ATTRIBUTE_CLIENT);
            instance.recordAccess(new CasMcpOperation(attemptedUser(request), operation, arguments, outcome, client));
        }
    }

    private static String attemptedUser(final HttpServletRequest request) {
        val principal = request.getAttribute(REQUEST_ATTRIBUTE_PRINCIPAL);
        if (principal != null) {
            return principal.toString();
        }
        val authorization = StringUtils.defaultString(request.getHeader(HttpHeaders.AUTHORIZATION));
        if (Strings.CI.startsWith(authorization, BASIC_PREFIX)) {
            try {
                val decoded = EncodingUtils.decodeBase64ToString(authorization.substring(BASIC_PREFIX.length()).strip());
                if (StringUtils.contains(decoded, ':')) {
                    return StringUtils.defaultIfBlank(StringUtils.substringBefore(decoded, ":"), PrincipalResolver.UNKNOWN_USER);
                }
            } catch (final IllegalArgumentException e) {
                LOGGER.trace("Basic credentials cannot be decoded: [{}]", e.getMessage());
            }
        }
        return PrincipalResolver.UNKNOWN_USER;
    }

    /**
     * The origin of a URL, its scheme, host and port, without the port when it is the default one of the scheme.
     *
     * @param url the url
     * @return the origin, or nothing when the url cannot be read
     */
    private static @Nullable String toOrigin(final String url) {
        try {
            val uri = URI.create(url);
            if (uri.getScheme() == null || uri.getHost() == null) {
                return null;
            }
            val defaultPort = Strings.CI.equals(uri.getScheme(), "https") ? HTTPS_PORT : HTTP_PORT;
            val port = uri.getPort() > 0 && uri.getPort() != defaultPort ? ":" + uri.getPort() : StringUtils.EMPTY;
            return uri.getScheme() + "://" + uri.getHost() + port;
        } catch (final IllegalArgumentException e) {
            return null;
        }
    }

    private static void refuse(final HttpServletResponse response, final HttpStatus status, final String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32600,\"message\":\"%s\"}}".formatted(message));
    }
}
