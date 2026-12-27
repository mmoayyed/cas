package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.throttle.BaseMappableThrottledSubmissionsStore;
import com.hazelcast.aggregation.Aggregators;
import com.hazelcast.map.IMap;
import com.hazelcast.query.Predicates;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.Nullable;

/**
 * This is {@link HazelcastMapThrottledSubmissionsStore}.
 *
 * @author Misagh Moayyed
 * @since 6.5.0
 */
@Slf4j
public class HazelcastMapThrottledSubmissionsStore<T extends ThrottledSubmission> extends BaseMappableThrottledSubmissionsStore<T> {
    /**
     * The field of a record that holds the username as throttling compares usernames, which the map indexes.
     */
    public static final String FIELD_USERNAME_KEY = "usernameKey";

    /**
     * The field of a record that holds the client address, which the map indexes.
     */
    public static final String FIELD_CLIENT_IP_ADDRESS = "clientIpAddress";

    /**
     * The field of a record that holds the end of its lock, which locked records are counted by.
     */
    public static final String FIELD_EXPIRATION = "expiration";

    private static final long KEY_LOCK_LEASE_SECONDS = 10;

    public HazelcastMapThrottledSubmissionsStore(final Map<String, T> backingMap,
                                                 final CasConfigurationProperties casProperties) {
        super(backingMap, casProperties);
    }

    /**
     * Removes the submissions that match the condition. The condition is evaluated here rather than sent to the
     * members that own the entries, since it is a plain Java predicate that cannot be serialized to them. An entry is
     * removed only if it still holds the value the condition was evaluated on, so that a failure or a lock that another
     * node writes in the meantime is not removed on the strength of the old value.
     *
     * @param condition the condition
     */
    @Override
    public void removeIf(final Predicate<T> condition) {
        val hzMap = (IMap<String, T>) backingMap;
        hzMap.entrySet()
            .stream()
            .filter(entry -> condition.test(entry.getValue()))
            .forEach(entry -> hzMap.remove(entry.getKey(), entry.getValue()));
    }

    /**
     * Entries expire in the map on their own once they can no longer throttle anyone, since each is stored with a
     * time to live of its own, so nothing is released here: releasing would pull every entry of the cluster to each
     * node on every cleanup run.
     */
    @Override
    public long release() {
        LOGGER.trace("Throttled submissions in Hazelcast expire on their own");
        return 0;
    }

    /**
     * Count the locked entries in the cluster with a query, rather than by pulling every entry to this node.
     *
     * @return the number of locked entries
     */
    @Override
    public long countLocked() {
        return ((IMap<String, T>) backingMap).aggregate(Aggregators.count(),
            Predicates.greaterThan(FIELD_EXPIRATION, ZonedDateTime.now(Clock.systemUTC())));
    }

    /**
     * Record the failure while holding the cluster-wide lock on its key, counted with the failures of its window and
     * keeping a lock still open for the key. The
     * lock is taken rather than an atomic map update, since an update sent to the members would need this code on
     * their classpath and would drop the entry's own time to live.
     *
     * @param submission the failure, without a lock
     * @param reservedAt when the attempt was reserved, or null when it was not
     */
    @Override
    public void recordFailure(final T submission, final @Nullable ZonedDateTime reservedAt) {
        withKeyLocked(submission.getKey(), () -> {
            put(ThrottledSubmissionsStore.mergedFailure(submission, get(submission.getKey()), getFailureRange(submission),
                reservedAt, getReservationTimeout()));
            return null;
        });
    }

    /**
     * Reserve the attempt while holding the cluster-wide lock on its key.
     *
     * @param submission the attempt
     * @param threshold  the most attempts a window may count
     * @return true if the attempt was counted
     */
    @Override
    public boolean reserve(final T submission, final int threshold) {
        return Boolean.TRUE.equals(withKeyLocked(submission.getKey(), () -> {
            val reserved = ThrottledSubmissionsStore.reserved(submission, get(submission.getKey()), threshold,
                getFailureRange(submission), getReservationTimeout());
            if (reserved != null) {
                put(reserved);
            }
            return reserved != null;
        }));
    }

    /**
     * Give the attempt's count back while holding the cluster-wide lock on its key.
     *
     * @param submission the attempt
     */
    @Override
    public void giveBack(final T submission) {
        withKeyLocked(submission.getKey(), () -> {
            Optional.ofNullable(get(submission.getKey())).ifPresent(existing ->
                Optional.ofNullable(ThrottledSubmissionsStore.givenBack(existing, submission.getValue(), getReservationTimeout()))
                    .ifPresentOrElse(this::put, () -> remove(submission.getKey())));
            return null;
        });
    }

    /**
     * Lock the key while holding the cluster-wide lock on it, unless a lock is still open for it.
     *
     * @param submission the submission whose key to lock
     * @param expiration the end of the lock
     * @return the locked record when this call turned the key's failures into a throttle, or null otherwise
     */
    @Override
    public @Nullable T lock(final T submission, final ZonedDateTime expiration) {
        return withKeyLocked(submission.getKey(), () -> {
            val existing = get(submission.getKey());
            val locked = Optional.ofNullable(ThrottledSubmissionsStore.lockedUntil(submission, existing, expiration))
                .map(this::keyed)
                .orElse(null);
            if (locked == null) {
                return null;
            }
            put(locked);
            return ThrottledSubmissionsStore.isFirstLock(submission, existing) ? locked : null;
        });
    }

    /**
     * Find the records of a username, of a client address, or of both with a query the members of the cluster answer
     * from the map's indexes on those fields, rather than by pulling every entry to this node.
     *
     * @param usernameKey     the username as throttling compares usernames, or null for any
     * @param clientIpAddress the client address, or null for any
     * @return the matching records
     */
    @Override
    public Stream<T> find(final @Nullable String usernameKey, final @Nullable String clientIpAddress) {
        if (usernameKey == null && clientIpAddress == null) {
            return entries();
        }
        val byUsername = usernameKey != null ? Predicates.<String, T>equal(FIELD_USERNAME_KEY, usernameKey) : Predicates.<String, T>alwaysTrue();
        val byAddress = clientIpAddress != null
            ? Predicates.<String, T>equal(FIELD_CLIENT_IP_ADDRESS, clientIpAddress)
            : Predicates.<String, T>alwaysTrue();
        return ((IMap<String, T>) backingMap).values(Predicates.and(byUsername, byAddress)).stream();
    }

    /**
     * Store the submission with a time to live of its own and no idle limit, so that the entry lasts as long as it can
     * throttle anyone, through its whole lock window, even where the map was configured with an idle limit before.
     *
     * @param submission the submission
     */
    @Override
    public void put(final T submission) {
        val ttl = Math.max(1, Duration.between(Instant.now(Clock.systemUTC()), getExpirationInstant(submission)).toMillis());
        ((IMap<String, T>) backingMap).set(submission.getKey(), keyed(submission), ttl, TimeUnit.MILLISECONDS, 0, TimeUnit.MILLISECONDS);
    }

    private <R> @Nullable R withKeyLocked(final String key, final Supplier<@Nullable R> action) {
        val hzMap = (IMap<String, T>) backingMap;
        hzMap.lock(key, KEY_LOCK_LEASE_SECONDS, TimeUnit.SECONDS);
        try {
            return action.get();
        } finally {
            try {
                hzMap.unlock(key);
            } catch (final IllegalMonitorStateException e) {
                LOGGER.debug("Lock on throttled submission [{}] expired before it was released", key, e);
            }
        }
    }

    @Override
    public boolean isExpiringOnItsOwn() {
        return true;
    }
}
