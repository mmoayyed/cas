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
     * How long a record written now can live at most: the longer of the failure range and the longest lock window, and
     * then as long as its locks are remembered.
     *
     * @return the longest lifetime of a record
     */
    protected Duration getRecordLifetime() {
        val window = getLockWindow(casProperties, Integer.MAX_VALUE);
        val range = getFailureRange();
        return (window.compareTo(range) > 0 ? window : range).plus(getLockHistoryRetention());
    }

    /**
     * How long a key is locked when it was locked the given number of times before, while those locks are remembered:
     * the lock window multiplied by the configured factor once for every earlier lock, up to the maximum lock window,
     * and never shorter than the lock window.
     *
     * @param casProperties the CAS properties
     * @param earlierLocks  how many times the key was locked before
     * @return the lock window
     */
    public static Duration getLockWindow(final CasConfigurationProperties casProperties, final int earlierLocks) {
        val failure = casProperties.getAuthn().getThrottle().getFailure();
        val window = Beans.newDuration(failure.getThrottleWindowSeconds());
        if (!isLockGrowing(casProperties)) {
            return window;
        }
        val maximum = Beans.newDuration(failure.getMaxThrottleWindowSeconds());
        val grown = window.toMillis() * Math.pow(failure.getThrottleWindowMultiplier(), Math.max(0, earlierLocks));
        return grown >= maximum.toMillis() ? maximum : Duration.ofMillis((long) grown);
    }

    /**
     * How long the locks of a key are remembered after its last lock, or its last failure, whichever is later.
     *
     * @return the time locks are remembered
     */
    protected Duration getLockHistoryRetention() {
        return getLockHistoryRetention(casProperties);
    }

    /**
     * How long the locks of a key are remembered after its last lock, or its last failure, whichever is later, so that
     * a lock soon after them grows further: the maximum lock window when locks grow, and nothing otherwise.
     *
     * @param casProperties the CAS properties
     * @return the time locks are remembered
     */
    public static Duration getLockHistoryRetention(final CasConfigurationProperties casProperties) {
        return isLockGrowing(casProperties)
            ? Beans.newDuration(casProperties.getAuthn().getThrottle().getFailure().getMaxThrottleWindowSeconds())
            : Duration.ZERO;
    }

    /**
     * Whether locks grow as they repeat: there is a lock window, a factor above one and a maximum beyond the lock
     * window.
     *
     * @param casProperties the CAS properties
     * @return true if locks grow
     */
    public static boolean isLockGrowing(final CasConfigurationProperties casProperties) {
        val failure = casProperties.getAuthn().getThrottle().getFailure();
        val window = Beans.newDuration(failure.getThrottleWindowSeconds());
        return window.isPositive() && failure.getThrottleWindowMultiplier() > 1
            && Beans.newDuration(failure.getMaxThrottleWindowSeconds()).compareTo(window) > 0;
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
     * The time after which the submission can no longer throttle anyone, nor make a later lock grow: the end of its lock
     * window, the end of the failure range after its last failure, or, for a key that was locked, the end of the time
     * its locks are remembered, whichever comes later. Stores that expire records on their own use it.
     *
     * @param submission the submission
     * @return the time the submission can be dropped
     */
    protected Instant getExpirationInstant(final T submission) {
        return getExpirationInstant(submission, getFailureRange(), getLockHistoryRetention());
    }

    /**
     * The time after which the submission can no longer throttle anyone, nor make a later lock grow, given the failure
     * range and how long locks are remembered: the end of its lock window, the end of the failure range after its last
     * failure, or, for a key that was locked, the end of the time its locks are remembered after the later of its lock
     * and its last failure; whichever comes latest.
     *
     * @param submission the submission
     * @param range      the failure range
     * @param history    how long locks are remembered
     * @return the time the submission can be dropped
     */
    protected static Instant getExpirationInstant(final ThrottledSubmission submission, final Duration range, final Duration history) {
        val lastFailure = submission.getValue().toInstant();
        val lockEnd = Optional.ofNullable(submission.getExpiration()).map(ZonedDateTime::toInstant);
        val historyEnd = Optional.of(history)
            .filter(retention -> retention.isPositive() && submission.getLocks() > 0)
            .map(retention -> lockEnd.filter(end -> end.isAfter(lastFailure)).orElse(lastFailure).plus(retention));
        return Stream.of(lockEnd, Optional.of(lastFailure.plus(range)), historyEnd)
            .flatMap(Optional::stream)
            .max(Comparator.naturalOrder())
            .orElseThrow();
    }
}
