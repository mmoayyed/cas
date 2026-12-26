package org.apereo.cas.mcp.tools;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.throttle.AuthenticationThrottlingExecutionPlan;
import org.apereo.cas.throttle.ThrottledRequestFilter;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * This is {@link CasThrottleTools}.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@RequiredArgsConstructor
public class CasThrottleTools {
    private static final int MAX_RECORDS = 100;

    private static final Comparator<ThrottledSubmission> NEWEST_LAST =
        Comparator.comparing(ThrottledSubmission::getValue, Comparator.nullsFirst(Comparator.<ZonedDateTime>naturalOrder()));

    private final CasConfigurationProperties casProperties;

    private final ObjectProvider<ThrottledSubmissionsStore> throttledSubmissionsStore;

    private final ObjectProvider<AuthenticationThrottlingExecutionPlan> authenticationThrottlingExecutionPlan;

    /**
     * Find failed login attempts that CAS is tracking or throttling.
     *
     * @param username        the username, optional
     * @param clientIpAddress the client IP address, optional
     * @return the throttle settings and the matching records
     */
    @McpTool(description = "Find failed login attempts that CAS authentication throttling is tracking, and whether each one is "
        + "throttled (locked out) right now: username, client IP address, tenant, how many failures and locks, the first and "
        + "last failure, the endpoint of the last failure and the end of the lock. A failed administrative or MCP login is "
        + "throttled by client address alone: its record has no username, only the attemptedUsername it named, which "
        + "finding or releasing that username does not match. "
        + "Also reports the failure threshold, range and lock window. Covers every throttle store: in memory, Hazelcast, "
        + "a database, MongoDB or Redis. At most " + MAX_RECORDS + " records are returned, most recent first."
        + CasMcpToolDescriptions.UNTRUSTED_DATA,
        title = "Find Throttled Logins",
        generateOutputSchema = true,
        annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
            idempotentHint = true, openWorldHint = false))
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public ThrottledLogins findThrottledLogins(
        @McpToolParam(description = "Only records for this username, matched the way throttling matches usernames: regardless of case, accents and spacing", required = false)
        @Nullable final String username,
        @McpToolParam(description = "Only records for this client IP address", required = false)
        @Nullable final String clientIpAddress) {
        val failure = casProperties.getAuthn().getThrottle().getFailure();
        val settings = new ThrottleSettings(failure.getThreshold(), failure.getRangeSeconds(),
            failure.getThrottleWindowSeconds());
        val plan = authenticationThrottlingExecutionPlan.getIfAvailable();
        val interceptors = plan != null ? plan.getAuthenticationThrottleInterceptors() : List.<HandlerInterceptor>of();
        val interceptorTypes = interceptors.stream().map(CasDeploymentTools::typeOf).toList();
        val store = throttledSubmissionsStore.getIfAvailable();
        if (interceptors.isEmpty() || store == null) {
            return new ThrottledLogins(settings, interceptorTypes, 0, List.of(),
                interceptors.isEmpty() ? "Authentication throttling is not turned on" : "No throttle store is available");
        }
        val range = Duration.ofSeconds(Math.max(1, failure.getRangeSeconds()));
        val usernameKey = StringUtils.isBlank(username) ? null : ThrottledRequestFilter.usernameKey(username);
        val matches = StringUtils.isNotBlank(username) && usernameKey == null
            ? Stream.empty()
            : (Stream<?>) store.find(usernameKey, StringUtils.trimToNull(clientIpAddress));
        val newest = new PriorityQueue<>(NEWEST_LAST);
        val count = new AtomicLong();
        matches
            .map(ThrottledSubmission.class::cast)
            .forEach(submission -> {
                count.incrementAndGet();
                keepNewest(newest, submission);
            });
        val logins = newest.stream()
            .sorted(NEWEST_LAST.reversed())
            .map(submission -> new ThrottledLogin(submission.getUsername(), submission.getAttemptedUsername(),
                submission.getClientIpAddress(), submission.getTenant(),
                submission.getFailures(), format(submission.getFirstFailure()), submission.getLocks(), submission.getEndpoint(),
                format(submission.getValue()), format(submission.getExpiration()),
                submission.isStillInExpirationWindow()
                    || (failure.getRangeSeconds() > 0 && ThrottledSubmissionsStore.isThrottling(submission, failure.getThreshold(), range))))
            .toList();
        return new ThrottledLogins(settings, interceptorTypes, count.get(), logins, null);
    }

    /**
     * Keep the submission among the {@value #MAX_RECORDS} newest seen so far, dropping the oldest of them once there
     * are more, so that a listing never holds or sorts more records than it returns, however large the store is.
     *
     * @param newest     the newest submissions seen so far, oldest first
     * @param submission the submission
     */
    private static void keepNewest(final PriorityQueue<ThrottledSubmission> newest, final ThrottledSubmission submission) {
        newest.add(submission);
        if (newest.size() > MAX_RECORDS) {
            newest.poll();
        }
    }

    private static @Nullable String format(@Nullable final ZonedDateTime dateTime) {
        return dateTime != null ? DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(dateTime) : null;
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ThrottledLogins(ThrottleSettings settings, List<String> interceptors, long count,
                                  List<ThrottledLogin> logins, @Nullable String reason) {
    }

    public record ThrottleSettings(int failureThreshold, int rangeSeconds, String throttleWindow) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ThrottledLogin(@Nullable String username, @Nullable String attemptedUsername,
                                 @Nullable String clientIpAddress, @Nullable String tenant,
                                 int failures, @Nullable String firstFailure, int locks, @Nullable String endpoint,
                                 @Nullable String lastFailure,
                                 @Nullable String lockedUntil, boolean throttled) {
    }
}
