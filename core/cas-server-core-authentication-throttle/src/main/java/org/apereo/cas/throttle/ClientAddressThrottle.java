package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import jakarta.servlet.http.HttpServletRequest;

/**
 * This is {@link ClientAddressThrottle}, which throttles the failed authentications of a client address alone, by the
 * rules of failure throttling, for endpoints whose credentials are checked outside the throttle of the login flow and
 * the protocol endpoints, such as the MCP endpoint and the administrative endpoints. Once the window that opened with
 * the first failure of the address counts as many failures as the threshold, the address is refused until the window
 * closes, and locked for the lock window, which grows with repeated locks. Failures are kept as throttle records of their
 * own, keyed by a prefix and the client address, in the store of authentication throttling, so that they are listed and
 * unlocked with other throttled attempts and shared by the nodes of a cluster that keeps throttle records in a shared
 * store; without a throttle store, each node counts its own. Nothing is throttled while the threshold or range is not set.
 * Failures, locks and refused requests are counted by the metrics of authentication throttling, the failures by the
 * prefix of their keys.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@RequiredArgsConstructor
public class ClientAddressThrottle {
    private static final int MAX_ADDRESS_LENGTH = 256;

    private final CasConfigurationProperties casProperties;

    private final ObjectProvider<ThrottledSubmissionsStore> throttledSubmissionsStore;

    private final String keyPrefix;

    private final ObjectProvider<MeterRegistry> meterRegistry;

    @Getter(value = AccessLevel.PRIVATE, lazy = true)
    private final ThrottledSubmissionsStore<ThrottledSubmission> localThrottledSubmissionsStore =
        new ConcurrentThrottledSubmissionsStore(casProperties);

    /**
     * The client address of the request, as the audit engine resolved it, or the remote address of the request.
     *
     * @param request the request
     * @return the client address
     */
    public static String getClientAddress(final HttpServletRequest request) {
        return Optional.ofNullable(ClientInfoHolder.getClientInfo())
            .map(ClientInfo::getClientIpAddress)
            .filter(StringUtils::isNotBlank)
            .orElseGet(request::getRemoteAddr);
    }

    /**
     * Whether failed authentications are throttled at all: while both the threshold and the range are set.
     *
     * @return true or false
     */
    public boolean isEnabled() {
        val failure = casProperties.getAuthn().getThrottle().getFailure();
        return failure.getThreshold() > 0 && failure.getRangeSeconds() > 0;
    }

    /**
     * How long the client address of the request must wait, by its throttle record: while its lock is open, or while the
     * window of its failures counts as many as the threshold, in which case the address is locked for the lock window,
     * which grows with every earlier lock. The wait lasts until the lock and the window have closed, in whole seconds,
     * rounded up, and at least one. A wait is counted as a refused request, which the caller is to refuse.
     *
     * @param request the request
     * @return how long to wait, if the address is throttled
     */
    public Optional<Duration> throttledFor(final HttpServletRequest request) {
        if (!isEnabled()) {
            return Optional.empty();
        }
        val store = getThrottledSubmissionsStore();
        val range = AbstractThrottledSubmissionsStore.getFailureRange(casProperties);
        val record = store.get(newAttempt(request).getKey());
        if (record == null) {
            return Optional.empty();
        }
        val counted = ThrottledSubmissionsStore.isThrottling(record, casProperties.getAuthn().getThrottle().getFailure().getThreshold(), range);
        if (!record.isStillInExpirationWindow() && !counted) {
            return Optional.empty();
        }
        val now = Instant.now(Clock.systemUTC());
        val window = AbstractThrottledSubmissionsStore.getLockWindow(casProperties, record.getLocks());
        val newlyLocked = Optional.of(record)
            .filter(_ -> !record.isStillInExpirationWindow() && window.isPositive())
            .map(_ -> store.lock(record, ZonedDateTime.now(Clock.systemUTC()).plus(window)));
        newlyLocked.ifPresent(_ -> AuthenticationThrottlingMetrics.increment(meterRegistry, AuthenticationThrottlingMetrics.LOCKS, 1));
        val locked = newlyLocked.orElse(record);
        val lockEnd = locked.isStillInExpirationWindow()
            ? Optional.of(locked.getExpiration().toInstant())
            : Optional.of(window).filter(Duration::isPositive).map(now::plus);
        val windowEnd = Optional.of(record).filter(_ -> counted).map(throttled -> ThrottledSubmissionsStore.getWindowEnd(throttled, range));
        val wait = Stream.of(lockEnd, windowEnd)
            .flatMap(Optional::stream)
            .max(Comparator.naturalOrder())
            .map(until -> Duration.ofSeconds(Math.max(1L, Math.ceilDiv(Duration.between(now, until).toMillis(), TimeUnit.SECONDS.toMillis(1)))));
        wait.ifPresent(_ -> AuthenticationThrottlingMetrics.increment(meterRegistry, AuthenticationThrottlingMetrics.REFUSED, 1,
            "cause", record.isStillInExpirationWindow() ? "locked" : "failures"));
        return wait;
    }

    /**
     * Count a failed authentication of the client address of the request, when failed authentications are throttled at
     * all, under the prefix of its key in the metrics of authentication throttling.
     *
     * @param request  the request
     * @param username the username the authentication was attempted for, if any, which the record shows
     */
    public void recordFailure(final HttpServletRequest request, final @Nullable String username) {
        if (isEnabled()) {
            getThrottledSubmissionsStore().recordFailure(newAttempt(request).withUsername(username));
            AuthenticationThrottlingMetrics.increment(meterRegistry, AuthenticationThrottlingMetrics.FAILURES, 1,
                "kind", StringUtils.removeEnd(keyPrefix, ";"));
        }
    }

    /**
     * The attempt of the client address of the request, keyed by the prefix and the address, for its throttle record.
     *
     * @param request the request
     * @return the attempt
     */
    private ThrottledSubmission newAttempt(final HttpServletRequest request) {
        val address = StringUtils.left(StringUtils.normalizeSpace(getClientAddress(request)), MAX_ADDRESS_LENGTH);
        return ThrottledSubmission.builder()
            .id(UUID.randomUUID().toString())
            .key(keyPrefix + address)
            .clientIpAddress(address)
            .endpoint(StringUtils.left(StringUtils.normalizeSpace(request.getRequestURI()), MAX_ADDRESS_LENGTH))
            .node(casProperties.getHost().getName())
            .build();
    }

    @SuppressWarnings("unchecked")
    private ThrottledSubmissionsStore<ThrottledSubmission> getThrottledSubmissionsStore() {
        return Optional.ofNullable((ThrottledSubmissionsStore<ThrottledSubmission>) throttledSubmissionsStore.getIfAvailable())
            .orElseGet(this::getLocalThrottledSubmissionsStore);
    }
}
