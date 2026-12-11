package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.model.support.throttle.ThrottleFailureProperties;
import org.apereo.cas.configuration.support.Beans;
import org.apereo.cas.mcp.audit.CasMcpAuditor;
import org.apereo.cas.mcp.audit.CasMcpOperation;
import org.apereo.cas.util.EncodingUtils;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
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
 *     header, by the failure threshold and range of the authentication throttling of CAS: when as many failures as the
 *     threshold fell within the range, the address waits until the oldest of them leaves it, or for the throttle window
 *     after the last one, whichever is later. Nothing is throttled while the threshold or range is not set.</li>
 *     <li>Requests refused by authentication or authorization are recorded in the audit trail: a failed authentication
 *     with the user name it was attempted for (a request without credentials, which MCP clients send to discover how to
 *     authenticate, is neither recorded nor counted), an access token that lacks the scope a request needs, which asks the client
 *     to step up, and a caller without an MCP role.</li>
 * </ul>
 * Failures are counted only while throttling is on, and no more of them are kept for an address than the threshold: exactly
 * in the memory of each CAS node, and through {@link CasMcpSharedCounters} in the ticket registry for all nodes, so a client
 * that spreads its attempts over the nodes of a cluster is throttled too.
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

    private static final String BASIC_PREFIX = "Basic ";

    private static final String INSUFFICIENT_SCOPE = "insufficient_scope";

    private static final String SCOPE = "scope";

    private static final int MAX_TRACKED_ADDRESSES = 100_000;

    private static final int HTTPS_PORT = 443;

    private static final int HTTP_PORT = 80;

    private final Cache<String, Deque<Instant>> failures = Caffeine.newBuilder()
        .expireAfterAccess(Duration.ofDays(1))
        .maximumSize(MAX_TRACKED_ADDRESSES)
        .build();

    private final RequestMatcher endpoint;

    private final CasConfigurationProperties casProperties;

    private final ObjectProvider<CasMcpAuditor> auditor;

    private final ObjectProvider<CasMcpSharedCounters> sharedCounters;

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
        val retryAfter = throttledFor(address);
        if (retryAfter.isPresent()) {
            LOGGER.warn("Throttling MCP request from [{}] after repeated authentication failures", address);
            audit(request, "authentication", Map.of(), CasMcpOperation.Outcome.THROTTLED);
            response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(Math.max(1L, retryAfter.get().toSeconds())));
            refuse(response, HttpStatus.TOO_MANY_REQUESTS, "Too many failed authentication attempts; try again later");
            return;
        }
        chain.doFilter(request, response);
        recordRefusal(request, response, address);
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

    private void recordRefusal(final HttpServletRequest request, final HttpServletResponse response, final String address) {
        if (response.getStatus() == HttpStatus.UNAUTHORIZED.value()) {
            if (StringUtils.isBlank(request.getHeader(HttpHeaders.AUTHORIZATION))) {
                return;
            }
            recordFailure(address);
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

    /**
     * Count a failed authentication of a client address, when failed authentications are throttled at all, on this node
     * and in the count all nodes share. Only the most recent failures, as many as the threshold, are kept, since no older
     * one can decide whether the address is throttled; an address that fails without end, from a client that is never
     * authenticated, therefore takes a bounded amount of memory, and none while throttling is off.
     *
     * @param address the client address
     */
    private void recordFailure(final String address) {
        val failure = casProperties.getAuthn().getThrottle().getFailure();
        if (!isThrottlingEnabled(failure)) {
            return;
        }
        val now = Instant.now(Clock.systemUTC());
        failures.asMap().compute(address, (_, previous) -> {
            val attempts = Objects.requireNonNullElseGet(previous, ConcurrentLinkedDeque<Instant>::new);
            attempts.add(now);
            while (attempts.size() > failure.getThreshold()) {
                attempts.pollFirst();
            }
            return attempts;
        });
        sharedCounters.ifAvailable(counters -> counters.record(CasMcpSharedCounters.FAILED_AUTHENTICATIONS, address,
            now, keptFor(failure), failure.getThreshold()));
    }

    private static Duration keptFor(final ThrottleFailureProperties failure) {
        val range = Duration.ofSeconds(failure.getRangeSeconds());
        val window = Beans.newDuration(failure.getThrottleWindowSeconds());
        return range.compareTo(window) >= 0 ? range : window;
    }

    private static boolean isThrottlingEnabled(final ThrottleFailureProperties failure) {
        return failure.getThreshold() > 0 && failure.getRangeSeconds() > 0;
    }

    /**
     * How long a client address must wait, by the failures this node counted and by those all nodes counted, whichever
     * makes it wait longer.
     *
     * @param address the client address
     * @return how long to wait, if the address is throttled
     */
    private Optional<Duration> throttledFor(final String address) {
        val failure = casProperties.getAuthn().getThrottle().getFailure();
        if (!isThrottlingEnabled(failure)) {
            return Optional.empty();
        }
        val now = Instant.now(Clock.systemUTC());
        val kept = keptFor(failure);
        val local = Optional.ofNullable(failures.getIfPresent(address))
            .map(attempts -> {
                attempts.removeIf(attempt -> attempt.isBefore(now.minus(kept)));
                return List.copyOf(attempts);
            })
            .orElseGet(List::of);
        val counters = sharedCounters.getIfAvailable();
        val shared = counters != null ? counters.recent(CasMcpSharedCounters.FAILED_AUTHENTICATIONS, address, kept) : List.<Instant>of();
        return Stream.of(local, shared)
            .map(attempts -> waitAfter(attempts, failure, now))
            .flatMap(Optional::stream)
            .max(Comparator.naturalOrder());
    }

    /**
     * How long to wait after failures: when as many as the threshold fell within the range, until the oldest of them
     * leaves it, or for the throttle window after the last one, whichever is later.
     *
     * @param attempts the failures
     * @param failure  the throttling settings
     * @param now      the current time
     * @return how long to wait, if at all
     */
    private static Optional<Duration> waitAfter(final List<Instant> attempts, final ThrottleFailureProperties failure,
                                                final Instant now) {
        val range = Duration.ofSeconds(failure.getRangeSeconds());
        val window = Beans.newDuration(failure.getThrottleWindowSeconds());
        val recent = attempts.stream().filter(attempt -> !attempt.isBefore(now.minus(range))).sorted().toList();
        if (recent.size() < failure.getThreshold()) {
            return Optional.empty();
        }
        val untilRange = Duration.between(now, recent.get(recent.size() - failure.getThreshold()).plus(range));
        val untilWindow = Duration.between(now, recent.getLast().plus(window));
        return Optional.of(untilRange.compareTo(untilWindow) >= 0 ? untilRange : untilWindow);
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
