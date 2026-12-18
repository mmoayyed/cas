package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.model.support.throttle.ThrottleFailureProperties;
import org.apereo.cas.mcp.audit.CasMcpAuditor;
import org.apereo.cas.mcp.audit.CasMcpOperation;
import org.apereo.cas.throttle.AbstractThrottledSubmissionsStore;
import org.apereo.cas.throttle.ConcurrentThrottledSubmissionsStore;
import org.apereo.cas.util.EncodingUtils;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apereo.inspektr.common.spi.PrincipalResolver;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
 * Requests are not counted before they are made, as attempts of other keys that name no user are not, since every client
 * behind an address shares its key and its requests, a client's many at once included, would hold one another back.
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

    private static final int MAX_ADDRESS_LENGTH = 256;

    private static final int HTTP_PORT = 80;

    private final RequestMatcher endpoint;

    private final CasConfigurationProperties casProperties;

    private final ObjectProvider<CasMcpAuditor> auditor;

    private final ObjectProvider<ThrottledSubmissionsStore> throttledSubmissionsStore;

    @Getter(value = AccessLevel.PRIVATE, lazy = true)
    private final ThrottledSubmissionsStore<ThrottledSubmission> localThrottledSubmissionsStore =
        new ConcurrentThrottledSubmissionsStore(casProperties);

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
        val address = clientAddress(request);
        val retryAfter = throttledFor(request, address);
        if (retryAfter.isPresent()) {
            LOGGER.warn("Throttling MCP request from [{}] after repeated authentication failures", address);
            audit(request, "authentication", Map.of(), CasMcpOperation.Outcome.THROTTLED);
            response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(Math.max(1L, retryAfter.get().toSeconds())));
            refuse(response, HttpStatus.TOO_MANY_REQUESTS, "Too many failed authentication attempts; try again later");
            return;
        }
        chain.doFilter(request, response);
        recordRefusal(request, response, newAttempt(request, address));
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
     * authorizations are audited.
     *
     * @param request  the request
     * @param response the response
     * @param attempt  the attempt of the client address
     */
    private void recordRefusal(final HttpServletRequest request, final HttpServletResponse response, final ThrottledSubmission attempt) {
        val failed = response.getStatus() == HttpStatus.UNAUTHORIZED.value() && StringUtils.isNotBlank(request.getHeader(HttpHeaders.AUTHORIZATION));
        if (failed && isThrottlingEnabled(casProperties.getAuthn().getThrottle().getFailure())) {
            getThrottledSubmissionsStore().recordFailure(attempt.withUsername(attemptedUser(request)));
        }
        if (failed) {
            audit(request, "authentication", Map.of(), CasMcpOperation.Outcome.UNAUTHENTICATED);
        } else if (response.getStatus() == HttpStatus.FORBIDDEN.value()) {
            val challenge = StringUtils.defaultString(response.getHeader(HttpHeaders.WWW_AUTHENTICATE));
            if (Strings.CS.contains(challenge, INSUFFICIENT_SCOPE)) {
                audit(request, SCOPE, Map.of(SCOPE, StringUtils.defaultString(
                    StringUtils.substringBetween(challenge, "scope=\"", "\""))), CasMcpOperation.Outcome.INSUFFICIENT_SCOPE);
            } else {
                audit(request, "role", Map.of(), CasMcpOperation.Outcome.DENIED);
            }
        }
    }

    private static boolean isThrottlingEnabled(final ThrottleFailureProperties failure) {
        return failure.getThreshold() > 0 && failure.getRangeSeconds() > 0;
    }

    /**
     * How long a client address must wait, by its throttle record: while its lock is open, or while the window of its
     * failures counts as many as the threshold, in which case the address is locked for the lock window, which grows
     * with every earlier lock. The wait lasts until the lock and the window have closed.
     *
     * @param request the request
     * @param address the client address
     * @return how long to wait, if the address is throttled
     */
    private Optional<Duration> throttledFor(final HttpServletRequest request, final String address) {
        val failure = casProperties.getAuthn().getThrottle().getFailure();
        if (!isThrottlingEnabled(failure)) {
            return Optional.empty();
        }
        val store = getThrottledSubmissionsStore();
        val range = AbstractThrottledSubmissionsStore.getFailureRange(casProperties);
        val record = store.get(newAttempt(request, address).getKey());
        if (record == null) {
            return Optional.empty();
        }
        val counted = ThrottledSubmissionsStore.isThrottling(record, failure.getThreshold(), range);
        if (!record.isStillInExpirationWindow() && !counted) {
            return Optional.empty();
        }
        val now = Instant.now(Clock.systemUTC());
        val window = AbstractThrottledSubmissionsStore.getLockWindow(casProperties, record.getLocks());
        val locked = record.isStillInExpirationWindow() || !window.isPositive()
            ? record
            : Objects.requireNonNullElse(store.lock(record, ZonedDateTime.now(Clock.systemUTC()).plus(window)), record);
        val lockEnd = locked.isStillInExpirationWindow()
            ? Optional.of(locked.getExpiration().toInstant())
            : Optional.of(window).filter(Duration::isPositive).map(now::plus);
        val windowEnd = Optional.of(record).filter(_ -> counted).map(throttled -> ThrottledSubmissionsStore.getWindowEnd(throttled, range));
        return Stream.of(lockEnd, windowEnd)
            .flatMap(Optional::stream)
            .max(Comparator.naturalOrder())
            .map(until -> Duration.ofSeconds(Math.max(1L, Math.ceilDiv(Duration.between(now, until).toMillis(), TimeUnit.SECONDS.toMillis(1)))));
    }

    /**
     * The attempt of a client address, keyed for MCP by the address, for its throttle record.
     *
     * @param request the request
     * @param address the client address
     * @return the attempt
     */
    private ThrottledSubmission newAttempt(final HttpServletRequest request, final String address) {
        return ThrottledSubmission.builder()
            .id(UUID.randomUUID().toString())
            .key(THROTTLE_KEY_PREFIX + StringUtils.left(StringUtils.normalizeSpace(address), MAX_ADDRESS_LENGTH))
            .clientIpAddress(StringUtils.left(StringUtils.normalizeSpace(address), MAX_ADDRESS_LENGTH))
            .endpoint(request.getRequestURI())
            .node(casProperties.getHost().getName())
            .build();
    }

    @SuppressWarnings("unchecked")
    private ThrottledSubmissionsStore<ThrottledSubmission> getThrottledSubmissionsStore() {
        return Optional.ofNullable((ThrottledSubmissionsStore<ThrottledSubmission>) throttledSubmissionsStore.getIfAvailable())
            .orElseGet(this::getLocalThrottledSubmissionsStore);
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

    private static String clientAddress(final HttpServletRequest request) {
        return Optional.ofNullable(ClientInfoHolder.getClientInfo())
            .map(ClientInfo::getClientIpAddress)
            .filter(StringUtils::isNotBlank)
            .orElseGet(request::getRemoteAddr);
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
