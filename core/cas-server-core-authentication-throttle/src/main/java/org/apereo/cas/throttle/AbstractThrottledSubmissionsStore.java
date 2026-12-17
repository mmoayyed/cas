package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.support.Beans;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

/**
 * This is {@link AbstractThrottledSubmissionsStore}, which decides whether a submission throttles and which records
 * can be released, on top of the storage operations that each store implements.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@RequiredArgsConstructor
@Slf4j
public abstract class AbstractThrottledSubmissionsStore<T extends ThrottledSubmission> implements ThrottledSubmissionsStore<T> {

    /**
     * CAS configuration properties.
     */
    protected final CasConfigurationProperties casProperties;

    @Override
    public boolean exceedsThreshold(final String key) {
        val submission = get(key);
        LOGGER.debug("Last throttled submission for key [{}] is [{}]", key, submission);
        return submission != null && ThrottledSubmissionsStore.isThrottling(submission, getThreshold(), getFailureRange());
    }

    /**
     * Record the failure by reading the key's record and then writing it, counted with the failures of its window.
     * Stores that other requests or nodes change at the same time do both as one.
     *
     * @param submission the failure, without a lock
     */
    @Override
    public void recordFailure(final T submission) {
        put(ThrottledSubmissionsStore.mergedFailure(submission, get(submission.getKey()), getFailureRange()));
    }

    /**
     * Release the records that no longer throttle anyone: those whose lock window, if any, has closed and whose last
     * failure is older than the failure range, so that the window of its failures has closed too.
     */
    @Override
    public void release() {
        val now = Instant.now(Clock.systemUTC());
        LOGGER.debug("Attempting to release throttled records for now [{}]", now);
        removeIf(entry -> !entry.isStillInExpirationWindow() && !getExpirationInstant(entry).isAfter(now));
    }

    /**
     * The most failures a window may count before attempts are throttled.
     *
     * @return the threshold
     */
    protected int getThreshold() {
        return casProperties.getAuthn().getThrottle().getFailure().getThreshold();
    }

    /**
     * The submission with its username key, the username as throttling compares usernames, which stores keep with the
     * record so that a username's records can be looked up by it.
     *
     * @param submission the submission
     * @return the submission with its username key
     */
    @SuppressWarnings("unchecked")
    protected T keyed(final T submission) {
        return (T) submission.withUsernameKey(ThrottledRequestFilter.usernameKey(submission.getUsername()));
    }

    /**
     * How long a record written now can live at most: the longer of the failure range and the lock window.
     *
     * @return the longest lifetime of a record
     */
    protected Duration getRecordLifetime() {
        val window = Beans.newDuration(casProperties.getAuthn().getThrottle().getFailure().getThrottleWindowSeconds());
        val range = getFailureRange();
        return window.compareTo(range) > 0 ? window : range;
    }

    /**
     * How long a failure can throttle anyone after it is recorded: the failure range, and at least a second.
     *
     * @return the failure range
     */
    protected Duration getFailureRange() {
        return getFailureRange(casProperties);
    }

    /**
     * How long a failure can throttle anyone after it is recorded, under the given properties: the failure range, and
     * at least a second.
     *
     * @param casProperties the CAS properties
     * @return the failure range
     */
    protected static Duration getFailureRange(final CasConfigurationProperties casProperties) {
        return Duration.ofSeconds(Math.max(1, casProperties.getAuthn().getThrottle().getFailure().getRangeSeconds()));
    }

    /**
     * The time after which the submission can no longer throttle anyone: the end of its lock window, or the end of
     * the failure range after its last failure, whichever comes later. Stores that expire records on their own use it.
     *
     * @param submission the submission
     * @return the time the submission can be dropped
     */
    protected Instant getExpirationInstant(final T submission) {
        return getExpirationInstant(submission, getFailureRange());
    }

    /**
     * The time after which the submission can no longer throttle anyone, given the failure range: the end of its lock
     * window, or the end of the failure range after its last failure, whichever comes later.
     *
     * @param submission the submission
     * @param range      the failure range
     * @return the time the submission can be dropped
     */
    protected static Instant getExpirationInstant(final ThrottledSubmission submission, final Duration range) {
        val lastFailureExpires = submission.getValue().toInstant().plus(range);
        return Optional.ofNullable(submission.getExpiration())
            .map(ZonedDateTime::toInstant)
            .filter(expiration -> expiration.isAfter(lastFailureExpires))
            .orElse(lastFailureExpires);
    }
}
