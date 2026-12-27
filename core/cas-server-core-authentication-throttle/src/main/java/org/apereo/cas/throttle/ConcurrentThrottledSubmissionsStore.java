package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.web.support.ThrottledSubmission;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import lombok.val;

/**
 * This is {@link ConcurrentThrottledSubmissionsStore}, which keeps throttled submissions in memory. Each submission
 * expires on its own once it can no longer throttle anyone, at the end of its lock window or of the failure range after
 * its last failure, whichever comes later, once its locks are no longer remembered and once its attempts in progress no
 * longer count, so that the store stays bounded by the rate of failures and attempts even when the scheduled cleanup is
 * turned off. No submission is dropped before then, however many there are, so that a flood of
 * failures cannot push a lock out.
 *
 * @author Misagh Moayyed
 * @since 6.5.0
 */
public class ConcurrentThrottledSubmissionsStore extends BaseMappableThrottledSubmissionsStore<ThrottledSubmission> {
    public ConcurrentThrottledSubmissionsStore(final CasConfigurationProperties casProperties) {
        super(newBackingMap(casProperties), casProperties);
    }

    private static Map<String, ThrottledSubmission> newBackingMap(final CasConfigurationProperties casProperties) {
        val history = getLockHistoryRetention(casProperties);
        val timeout = getReservationTimeout(casProperties);
        val expiry = Expiry.<String, ThrottledSubmission>writing((_, submission) -> {
            val remaining = Duration.between(Instant.now(Clock.systemUTC()),
                getExpirationInstant(submission, getFailureRange(casProperties, submission), history, timeout));
            return remaining.isNegative() ? Duration.ZERO : remaining;
        });
        return Caffeine.newBuilder()
            .expireAfter(expiry)
            .<String, ThrottledSubmission>build()
            .asMap();
    }

    @Override
    public boolean isExpiringOnItsOwn() {
        return true;
    }

    /**
     * How many records the store keeps, leaving out those that expired but were not yet evicted, which the size of
     * the backing map still counts.
     *
     * @return the number of records
     */
    @Override
    public long count() {
        return entries().count();
    }
}
