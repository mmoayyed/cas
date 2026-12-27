package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.support.Beans;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;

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
        return submission != null
            && ThrottledSubmissionsStore.isThrottling(submission, getThreshold(submission), getFailureRange(submission));
    }

    /**
     * Record the failure by reading the key's record and then writing it, counted with the failures of its window.
     * Stores that other requests or nodes change at the same time do both as one.
     *
     * @param submission the failure, without a lock
     * @param reservedAt when the attempt was reserved, or null when it was not
     */
    @Override
    public void recordFailure(final T submission, final @Nullable ZonedDateTime reservedAt) {
        put(ThrottledSubmissionsStore.mergedFailure(submission, get(submission.getKey()), getFailureRange(submission),
            reservedAt, getReservationTimeout()));
    }

    /**
     * Reserve the attempt by reading the key's record and then writing it. Stores that other requests or nodes change at
     * the same time do both as one.
     *
     * @param submission the attempt
     * @param threshold  the most attempts a window may count
     * @return true if the attempt was counted
     */
    @Override
    public boolean reserve(final T submission, final int threshold) {
        val reserved = ThrottledSubmissionsStore.reserved(submission, get(submission.getKey()), threshold,
            getFailureRange(submission), getReservationTimeout());
        if (reserved == null) {
            return false;
        }
        put(reserved);
        return true;
    }

    /**
     * Give the attempt's count back by reading the key's record and then writing or removing it. Stores that other
     * requests or nodes change at the same time do both as one.
     *
     * @param submission the attempt
     */
    @Override
    public void giveBack(final T submission) {
        Optional.ofNullable(get(submission.getKey())).ifPresent(existing ->
            Optional.ofNullable(ThrottledSubmissionsStore.givenBack(existing, submission.getValue(), getReservationTimeout()))
                .ifPresentOrElse(this::put, () -> remove(submission.getKey())));
    }

    /**
     * Release the records that no longer throttle anyone: those whose lock window, if any, has closed and whose last
     * failure is older than the failure range, so that the window of its failures has closed too.
     *
     * @return how many records were released
     */
    @Override
    public long release() {
        val now = Instant.now(Clock.systemUTC());
        LOGGER.debug("Attempting to release throttled records for now [{}]", now);
        val released = new AtomicLong();
        removeIf(entry -> {
            val expired = !entry.isStillInExpirationWindow() && !getExpirationInstant(entry).isAfter(now);
            if (expired) {
                released.incrementAndGet();
            }
            return expired;
        });
        return released.get();
    }

    /**
     * The most failures the submission's window may count before attempts are throttled: the account threshold for
     * a key that counts a username from every client address, the failure threshold otherwise.
     *
     * @param submission the submission
     * @return the threshold
     */
    protected int getThreshold(final ThrottledSubmission submission) {
        val failure = casProperties.getAuthn().getThrottle().getFailure();
        return isAccountKey(submission) ? failure.getAccountThreshold() : failure.getThreshold();
    }

    /**
     * Whether the submission's key counts a username from every client address.
     *
     * @param submission the submission
     * @return true if it does
     */
    public static boolean isAccountKey(final ThrottledSubmission submission) {
        return Strings.CS.startsWith(submission.getKey(), ThrottledSubmission.ACCOUNT_KEY_PREFIX);
    }

    /**
     * How many attempts of a client address alone may be in progress at once, failed ones in the window included: the
     * threshold times the address concurrency factor, a factor below one counting as one, and at most the largest
     * integer. Everyone behind the address shares its attempts, so they are not held back at the threshold itself.
     *
     * @param threshold the failure threshold
     * @param factor    the address concurrency factor
     * @return the cap
     */
    public static int getConcurrencyCap(final int threshold, final int factor) {
        return (int) Math.min(Integer.MAX_VALUE, (long) threshold * Math.max(1, factor));
    }

    /**
     * How many attempts of a client address alone may be in progress at once, failed ones in the window included, for
     * an address that authenticated on this node not long ago, or not: the threshold times the address concurrency
     * factor (see {@link #getConcurrencyCap(int, int)}) once the address authenticated and as long as the open window of
     * its key counts no failure, and the threshold otherwise. A first burst of guesses from an address that never
     * authenticated thus gets no more attempts through than the threshold, while everyone behind an address that
     * proved valid credentials may make attempts at once. The key's record is read only for an address that
     * authenticated.
     *
     * @param casProperties the CAS properties
     * @param authenticated whether the address showed valid credentials on this node not long ago (see {@link AuthenticatedClientAddresses})
     * @param record        reads the current record of the key of the address alone, if any
     * @param at            when the attempt is made
     * @return the cap
     */
    public static int getAddressConcurrencyCap(final CasConfigurationProperties casProperties, final boolean authenticated,
                                               final Supplier<@Nullable ThrottledSubmission> record, final Instant at) {
        val failure = casProperties.getAuthn().getThrottle().getFailure();
        if (!authenticated) {
            return failure.getThreshold();
        }
        val current = record.get();
        val failed = current != null && current.getFailures() > 0
            && ThrottledSubmissionsStore.getWindowEnd(current, getFailureRange(casProperties, current)).isAfter(at);
        return failed ? failure.getThreshold() : getConcurrencyCap(failure.getThreshold(), failure.getAddressConcurrencyFactor());
    }

    /**
     * How long a bucket of attempts in progress lasts (see {@link ThrottledSubmissionsStore#getPending(ThrottledSubmission,
     * Instant, Duration)}): the reservation timeout, and at least a second.
     *
     * @return the reservation timeout
     */
    protected Duration getReservationTimeout() {
        return getReservationTimeout(casProperties);
    }

    /**
     * How long a bucket of attempts in progress lasts under the given properties: the reservation timeout, and at least a
     * second. An attempt in progress counts for at least that long after it was reserved, and at most twice as long.
     *
     * @param casProperties the CAS properties
     * @return the reservation timeout
     */
    public static Duration getReservationTimeout(final CasConfigurationProperties casProperties) {
        val timeout = Beans.newDuration(casProperties.getAuthn().getThrottle().getFailure().getReservationTimeout());
        return timeout.compareTo(Duration.ofSeconds(1)) < 0 ? Duration.ofSeconds(1) : timeout;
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
     * How long a record written now can live at most: the longest of the failure range, the longest lock window and twice
     * the reservation timeout, and then as long as its locks are remembered.
     *
     * @return the longest lifetime of a record
     */
    protected Duration getRecordLifetime() {
        val account = Duration.ofSeconds(Math.max(1, casProperties.getAuthn().getThrottle().getFailure().getAccountRangeSeconds()));
        return Stream.of(getLockWindow(casProperties, Integer.MAX_VALUE), getFailureRange(), account, getReservationTimeout().multipliedBy(2))
            .max(Comparator.naturalOrder())
            .orElseThrow()
            .plus(getLockHistoryRetention());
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
     * How long the submission's window of failures lasts: the account range for a key that counts a username from every
     * client address, the failure range otherwise.
     *
     * @param submission the submission
     * @return the range
     */
    protected Duration getFailureRange(final ThrottledSubmission submission) {
        return getFailureRange(casProperties, submission);
    }

    /**
     * How long the submission's window of failures lasts under the given properties: the account range for a key that
     * counts a username from every client address, the failure range otherwise, and at least a second.
     *
     * @param casProperties the CAS properties
     * @param submission    the submission
     * @return the range
     */
    public static Duration getFailureRange(final CasConfigurationProperties casProperties, final ThrottledSubmission submission) {
        return isAccountKey(submission)
            ? Duration.ofSeconds(Math.max(1, casProperties.getAuthn().getThrottle().getFailure().getAccountRangeSeconds()))
            : getFailureRange(casProperties);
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
    public static Duration getFailureRange(final CasConfigurationProperties casProperties) {
        return Duration.ofSeconds(Math.max(1, casProperties.getAuthn().getThrottle().getFailure().getRangeSeconds()));
    }

    /**
     * The time after which the submission can no longer throttle anyone, nor make a later lock grow, nor hold back
     * attempts while others are in progress: the end of its lock window, the end of the failure range after its last
     * failure, for a key that was locked, the end of the time its locks are remembered, or, for a key with attempts in
     * progress, the end of the time they count, whichever comes later. Stores that expire records on their own use it.
     *
     * @param submission the submission
     * @return the time the submission can be dropped
     */
    protected Instant getExpirationInstant(final T submission) {
        return getExpirationInstant(submission, getFailureRange(submission), getLockHistoryRetention(), getReservationTimeout());
    }

    /**
     * The time after which the submission can no longer throttle anyone, nor make a later lock grow, nor hold back
     * attempts while others are in progress, given the failure range, how long locks are remembered and the reservation
     * timeout: the end of its lock window, the end of the failure range after its last failure, for a key that was
     * locked, the end of the time its locks are remembered after the later of its lock and its last failure, or, for a
     * key with attempts in progress, the end of the time they count; whichever comes latest.
     *
     * @param submission the submission
     * @param range      the failure range
     * @param history    how long locks are remembered
     * @param timeout    the reservation timeout
     * @return the time the submission can be dropped
     */
    protected static Instant getExpirationInstant(final ThrottledSubmission submission, final Duration range,
                                                  final Duration history, final Duration timeout) {
        val lastFailure = submission.getValue().toInstant();
        val lockEnd = Optional.ofNullable(submission.getExpiration()).map(ZonedDateTime::toInstant);
        val historyEnd = Optional.of(history)
            .filter(retention -> retention.isPositive() && submission.getLocks() > 0)
            .map(retention -> lockEnd.filter(end -> end.isAfter(lastFailure)).orElse(lastFailure).plus(retention));
        return Stream.of(lockEnd, Optional.of(lastFailure.plus(range)), historyEnd, ThrottledSubmissionsStore.getPendingEnd(submission, timeout))
            .flatMap(Optional::stream)
            .max(Comparator.naturalOrder())
            .orElseThrow();
    }
}
