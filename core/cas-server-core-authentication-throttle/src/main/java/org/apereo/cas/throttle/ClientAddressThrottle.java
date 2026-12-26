package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.MeterRegistry;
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
import jakarta.servlet.http.HttpServletRequest;

/**
 * This is {@link ClientAddressThrottle}, which throttles the failed authentications of a client address alone, by the
 * rules of failure throttling, for endpoints whose credentials are checked outside the throttle of the login flow and
 * the protocol endpoints, such as the MCP endpoint and the administrative endpoints. Once the window that opened with
 * the first failure of the address counts as many failures as the threshold, the address is refused until the window
 * closes, and locked for the lock window, which grows with repeated locks. Attempts are counted when they start,
 * before their credentials are checked, and give their count back when they do not fail, so that attempts sent at the
 * same time cannot all get through before the first of them fails. They are held back at the threshold, unless an
 * attempt of the address authenticated on this node not long ago and none failed since: since everyone behind the
 * address shares its key, its attempts are then held back only at the threshold times the address concurrency factor,
 * until one of them fails, and from then on until the window of failures closes, at the threshold again. An address
 * therefore earns the factor only by showing valid credentials, so that a first burst of guesses gets no more attempts
 * through than the threshold. Which addresses authenticated is remembered on each node, for a bounded number of
 * addresses and an hour after their last successful authentication; a node that does not remember an address holds it
 * back at the threshold until one of its attempts authenticates there. Failures are kept as throttle records of their
 * own, keyed by a prefix and the client address, in the store of authentication throttling, so that they are listed
 * and unlocked with other throttled attempts and shared by the nodes of a cluster that keeps throttle records in a
 * shared store; without a throttle store, each node counts its own. The records throttle the address, not a user: the
 * username an attempt named is only shown, never matched when a user is looked up or unlocked. Nothing is throttled
 * while the threshold or range is not set. Failures, locks and refused requests are counted by the metrics of
 * authentication throttling, the failures by the prefix of their keys. A lock is logged as a warning once, and refused
 * requests only at debug level.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
@RequiredArgsConstructor
public class ClientAddressThrottle {
    private static final int MAX_ADDRESS_LENGTH = 256;

    private static final String REQUEST_ATTRIBUTE_RESERVED = ClientAddressThrottle.class.getName() + ".reserved.";

    private static final int MAX_AUTHENTICATED_ADDRESSES = 10_000;

    private static final Duration AUTHENTICATED_ADDRESS_LIFETIME = Duration.ofHours(1);

    private final CasConfigurationProperties casProperties;

    private final ObjectProvider<ThrottledSubmissionsStore> throttledSubmissionsStore;

    private final String keyPrefix;

    private final ObjectProvider<MeterRegistry> meterRegistry;

    @Getter(value = AccessLevel.PRIVATE, lazy = true)
    private final ThrottledSubmissionsStore<ThrottledSubmission> localThrottledSubmissionsStore =
        new ConcurrentThrottledSubmissionsStore(casProperties);

    private final Cache<String, Boolean> authenticatedAddresses = Caffeine.newBuilder()
        .maximumSize(MAX_AUTHENTICATED_ADDRESSES)
        .expireAfterWrite(AUTHENTICATED_ADDRESS_LIFETIME)
        .build();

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
     * Count the attempt of the client address of the request before it is made, unless the address must wait: while
     * its lock is open, or while the window of its failures counts as many as the threshold, in which case the address
     * is locked for the lock window, which grows with every earlier lock, or while the failures of its window and its
     * attempts in progress together reach the threshold, or the threshold times the address concurrency factor once an
     * attempt of the address authenticated on this node (see {@link #giveBack(HttpServletRequest, boolean)}) and as
     * long as no attempt failed since and the open window counts no failure: attempts of valid credentials, such as
     * the parallel calls of an MCP client that has signed in, never fail and keep the factor, while a burst of guesses
     * gets no more through than the threshold, before any of them has failed as after. An address that must wait is
     * told how long: until its lock and its window have closed, or a second when only attempts in progress hold it
     * back, in whole seconds, rounded up, and at least one; the wait is counted as a refused request, which the caller
     * is to refuse. A counted attempt is settled once the caller knows its outcome, as a failure (see
     * {@link #recordFailure(HttpServletRequest, String)}) or given back (see {@link #giveBack(HttpServletRequest, boolean)}).
     *
     * @param request the request
     * @return how long to wait, if the attempt is refused; nothing once it is counted, or while throttling is off
     */
    public Optional<Duration> reserve(final HttpServletRequest request) {
        if (!isEnabled()) {
            return Optional.empty();
        }
        val store = getThrottledSubmissionsStore();
        val attempt = newAttempt(request);
        val current = store.get(attempt.getKey());
        val wait = throttledFor(current);
        if (wait.isPresent()) {
            return wait;
        }
        val failure = casProperties.getAuthn().getThrottle().getFailure();
        val range = AbstractThrottledSubmissionsStore.getFailureRange(casProperties);
        val failed = current != null && current.getFailures() > 0
            && ThrottledSubmissionsStore.getWindowEnd(current, range).isAfter(attempt.getValue().toInstant());
        val cap = failed || authenticatedAddresses.getIfPresent(attempt.getKey()) == null
            ? failure.getThreshold()
            : AbstractThrottledSubmissionsStore.getConcurrencyCap(failure.getThreshold(), failure.getAddressConcurrencyFactor());
        if (store.reserve(attempt, cap)) {
            request.setAttribute(REQUEST_ATTRIBUTE_RESERVED + keyPrefix, attempt);
            return Optional.empty();
        }
        val now = Instant.now(Clock.systemUTC());
        val windowEnd = Optional.ofNullable(store.get(attempt.getKey()))
            .filter(record -> ThrottledSubmissionsStore.isThrottling(record, failure.getThreshold(), range))
            .map(record -> ThrottledSubmissionsStore.getWindowEnd(record, range));
        AuthenticationThrottlingMetrics.increment(meterRegistry, AuthenticationThrottlingMetrics.REFUSED, 1,
            "cause", windowEnd.isPresent() ? "failures" : "in_progress");
        return Optional.of(toRetryAfter(now, windowEnd.orElseGet(() -> now.plusSeconds(1))));
    }

    /**
     * Count a failed authentication of the client address of the request, when failed authentications are throttled at
     * all, under the prefix of its key in the metrics of authentication throttling, settling the attempt the request
     * counted when it started under the key it was counted with. The username the authentication was attempted for is
     * shown with the record, but is not the record's username. The address no longer counts as one that authenticated on
     * this node, so that its attempts are held back at the threshold until one of them authenticates again.
     *
     * @param request  the request
     * @param username the username the authentication was attempted for, if any, which the record shows
     */
    public void recordFailure(final HttpServletRequest request, final @Nullable String username) {
        val reserved = takeReservation(request);
        authenticatedAddresses.invalidate(reserved.map(ThrottledSubmission::getKey).orElseGet(() -> newAttempt(request).getKey()));
        if (isEnabled()) {
            val failure = reserved
                .map(attempt -> attempt.withId(UUID.randomUUID().toString()).withValue(ZonedDateTime.now(Clock.systemUTC())))
                .orElseGet(() -> newAttempt(request));
            getThrottledSubmissionsStore().recordFailure(failure.withAttemptedUsername(toAttemptedUsername(username)), reserved.isPresent());
            AuthenticationThrottlingMetrics.increment(meterRegistry, AuthenticationThrottlingMetrics.FAILURES, 1,
                "kind", StringUtils.removeEnd(keyPrefix, ";"));
        } else {
            reserved.ifPresent(getThrottledSubmissionsStore()::giveBack);
        }
    }

    /**
     * Give back the count of the attempt the request counted when it started, since it did not fail, without telling
     * whether its credentials were valid; nothing when the request counted none.
     *
     * @param request the request
     */
    public void giveBack(final HttpServletRequest request) {
        giveBack(request, false);
    }

    /**
     * Give back the count of the attempt the request counted when it started, since it did not fail; nothing when the
     * request counted none. When the caller tells that the request authenticated, the client address counts as one that
     * authenticated on this node, so that its attempts in progress are held back at the threshold times the address
     * concurrency factor rather than the threshold, until one fails. A request that counted no attempt, as when
     * throttling is off or the request carried no credentials, never does, whatever the caller tells.
     *
     * @param request       the request
     * @param authenticated whether the credentials of the request were valid
     */
    public void giveBack(final HttpServletRequest request, final boolean authenticated) {
        takeReservation(request).ifPresent(attempt -> {
            getThrottledSubmissionsStore().giveBack(attempt);
            if (authenticated) {
                authenticatedAddresses.put(attempt.getKey(), Boolean.TRUE);
            }
        });
    }

    /**
     * How long the client address must wait, by its throttle record: while its lock is open, or while the
     * window of its failures counts as many as the threshold, in which case the address is locked for the lock window,
     * which grows with every earlier lock, unless its record carries a lock already: a lock that closed while the window
     * is still open, with no failure recorded after it, is not renewed, and the failures keep the address waiting until
     * their window closes. The wait lasts until the lock and the window have closed, in whole seconds, rounded up, and at
     * least one. A wait is counted as a refused request.
     *
     * @param record the throttle record of the client address, if any
     * @return how long to wait, if the address is throttled
     */
    private Optional<Duration> throttledFor(final @Nullable ThrottledSubmission record) {
        val store = getThrottledSubmissionsStore();
        val range = AbstractThrottledSubmissionsStore.getFailureRange(casProperties);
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
            .filter(unlocked -> unlocked.getExpiration() == null)
            .map(unlocked -> store.lock(unlocked, ZonedDateTime.now(Clock.systemUTC()).plus(window)));
        newlyLocked.ifPresent(lock -> {
            LOGGER.warn("Locked [{}] until [{}] after [{}] failed authentications", lock.getKey(), lock.getExpiration(), lock.getFailures());
            AuthenticationThrottlingMetrics.increment(meterRegistry, AuthenticationThrottlingMetrics.LOCKS, 1);
        });
        val locked = newlyLocked.orElse(record);
        val lockEnd = locked.isStillInExpirationWindow()
            ? Optional.of(locked.getExpiration().toInstant())
            : Optional.of(window).filter(lockWindow -> locked.getExpiration() == null && lockWindow.isPositive()).map(now::plus);
        val windowEnd = Optional.of(record).filter(_ -> counted).map(throttled -> ThrottledSubmissionsStore.getWindowEnd(throttled, range));
        val wait = Stream.of(lockEnd, windowEnd)
            .flatMap(Optional::stream)
            .max(Comparator.naturalOrder())
            .map(until -> toRetryAfter(now, until));
        wait.ifPresent(_ -> AuthenticationThrottlingMetrics.increment(meterRegistry, AuthenticationThrottlingMetrics.REFUSED, 1,
            "cause", record.isStillInExpirationWindow() ? "locked" : "failures"));
        return wait;
    }

    private static Duration toRetryAfter(final Instant now, final Instant until) {
        return Duration.ofSeconds(Math.max(1L, Math.ceilDiv(Duration.between(now, until).toMillis(), TimeUnit.SECONDS.toMillis(1))));
    }

    private Optional<ThrottledSubmission> takeReservation(final HttpServletRequest request) {
        val attribute = REQUEST_ATTRIBUTE_RESERVED + keyPrefix;
        val reserved = request.getAttribute(attribute) instanceof final ThrottledSubmission attempt ? attempt : null;
        request.removeAttribute(attribute);
        return Optional.ofNullable(reserved);
    }

    private static @Nullable String toAttemptedUsername(final @Nullable String username) {
        val attempted = StringUtils.left(StringUtils.normalizeSpace(username), MAX_ADDRESS_LENGTH);
        return StringUtils.isBlank(attempted) || Strings.CS.equals(attempted, PrincipalResolver.UNKNOWN_USER) ? null : attempted;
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
