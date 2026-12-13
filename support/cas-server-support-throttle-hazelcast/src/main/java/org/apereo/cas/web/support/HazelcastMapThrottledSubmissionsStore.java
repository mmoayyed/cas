package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.throttle.BaseMappableThrottledSubmissionsStore;
import com.hazelcast.map.IMap;
import lombok.val;

/**
 * This is {@link HazelcastMapThrottledSubmissionsStore}.
 *
 * @author Misagh Moayyed
 * @since 6.5.0
 */
public class HazelcastMapThrottledSubmissionsStore<T extends ThrottledSubmission> extends BaseMappableThrottledSubmissionsStore<T> {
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
}
