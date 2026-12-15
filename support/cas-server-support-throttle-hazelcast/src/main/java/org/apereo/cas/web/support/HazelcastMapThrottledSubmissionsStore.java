package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.throttle.BaseMappableThrottledSubmissionsStore;
import com.hazelcast.map.IMap;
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
     *
     * @param thresholdRate the threshold rate
     */
    @Override
    public void release(final double thresholdRate) {
        LOGGER.trace("Throttled submissions in Hazelcast expire on their own");
    }

    /**
     * Record the failure while holding the cluster-wide lock on its key, keeping a lock still open for the key. The
     * lock is taken rather than an atomic map update, since an update sent to the members would need this code on
     * their classpath and would drop the entry's own time to live.
     *
     * @param submission the failure, without a lock
     */
    @Override
    public void recordFailure(final T submission) {
        withKeyLocked(submission.getKey(), () -> {
            put(ThrottledSubmissionsStore.failureKeepingOpenLock(submission, get(submission.getKey())));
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
            val locked = ThrottledSubmissionsStore.lockedUntil(submission, existing, expiration);
            if (locked == null) {
                return null;
            }
            put(locked);
            return ThrottledSubmissionsStore.isFirstLock(submission, existing) ? locked : null;
        });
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
        ((IMap<String, T>) backingMap).set(submission.getKey(), submission, ttl, TimeUnit.MILLISECONDS, 0, TimeUnit.MILLISECONDS);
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
}
