package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.support.Beans;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.BooleanUtils;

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

    private static final double SUBMISSION_RATE_DIVIDEND = 1000.0;

    /**
     * CAS configuration properties.
     */
    protected final CasConfigurationProperties casProperties;

    /**
     * Computes the instantaneous rate in between two given dates corresponding to two submissions.
     * A submission recorded later than now, as when another node's clock runs ahead, counts as one made just now,
     * so its rate is the highest rather than negative.
     *
     * @param now First date.
     * @param entry Second date.
     * @return Instantaneous submission rate in submissions/sec, e.g. {@code a - b}.
     */
    private static double submissionRate(final ZonedDateTime now, final ZonedDateTime entry) {
        val elapsed = Math.max(0, now.toInstant().toEpochMilli() - entry.toInstant().toEpochMilli());
        val rate = SUBMISSION_RATE_DIVIDEND / elapsed;
        LOGGER.debug("Submission rate between [{}] and [{}] is [{}]", now, entry, rate);
        return rate;
    }

    @Override
    public boolean exceedsThreshold(final String key, final double thresholdRate) {
        val submissionEntry = get(key);
        LOGGER.debug("Last throttled submission for key [{}] is [{}]", key, submissionEntry);
        return submissionEntry != null && exceedsThresholdRate(submissionEntry, thresholdRate);
    }

    /**
     * Whether the next attempt for the submission's key would be throttled by its last failure: whether the rate of one
     * failure per the time since the submission's last failure exceeds the threshold rate. Callers that already hold the
     * submission, such as listings, decide this without reading the store again.
     *
     * @param submission    the submission
     * @param thresholdRate the threshold rate
     * @return true if the rate exceeds the threshold rate
     */
    public static boolean exceedsThresholdRate(final ThrottledSubmission submission, final double thresholdRate) {
        val now = ZonedDateTime.now(ZoneOffset.UTC);
        val submissionRate = submissionRate(now, submission.getValue());
        val result = submissionRate > thresholdRate;
        LOGGER.debug("Current time is [{}] and submission date is [{}]. Submission rate between these dates is [{}] and your threshold rate [{}]. "
                + "The submission rate is [{}] than the threshold rate, so the request [{}] be throttled.",
            now, submission.getValue(), submissionRate, thresholdRate,
            BooleanUtils.toString(result, "greater", "less"),
            BooleanUtils.toString(result, "may", "may not"));
        return result;
    }

    /**
     * Release the records that no longer throttle anyone. A record whose lock window is still open is kept until
     * the window closes. Any other record, with or without a lock window behind it, is kept while its submission rate
     * (one failure per the time since its last failure) still reaches the threshold rate, the comparison
     * {@link #exceedsThreshold(String, double)} makes for the next attempt, and is removed once the rate falls below
     * it. A threshold rate that is not positive cannot be compared against, so every record outside a lock window is
     * removed then.
     *
     * @param thresholdRate the threshold rate
     */
    @Override
    public void release(final double thresholdRate) {
        val now = ZonedDateTime.now(ZoneOffset.UTC);
        LOGGER.debug("Attempting to release throttled records for now [{}]", now);
        removeIf(entry -> {
            if (entry.isStillInExpirationWindow()) {
                LOGGER.debug("Throttled submission [{}] has not expired and can only be released at [{}]",
                    entry.getKey(), entry.getExpiration());
                return false;
            }
            if (thresholdRate <= 0) {
                LOGGER.debug("Throttled submission [{}] will be removed since the threshold rate [{}] is not positive",
                    entry.getKey(), thresholdRate);
                return true;
            }
            val submissionRate = submissionRate(now, entry.getValue());
            val result = submissionRate < thresholdRate;
            LOGGER.trace("Your threshold rate is [{}]. Submission rate between now [{}] and throttled entry [{}] @ [{}] is [{}]. "
                    + "This is [{}] than the threshold rate so the submission [{}] be released and removed from the store.",
                thresholdRate, now, entry.getId(), entry.getValue(), submissionRate,
                BooleanUtils.toString(result, "less", "greater"),
                BooleanUtils.toString(result, "may", "may not"));
            return result;
        });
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
