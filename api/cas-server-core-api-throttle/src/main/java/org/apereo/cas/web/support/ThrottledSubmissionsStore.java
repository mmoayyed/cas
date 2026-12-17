package org.apereo.cas.web.support;

import module java.base;
import lombok.val;
import org.jspecify.annotations.Nullable;

/**
 * This is {@link ThrottledSubmissionsStore}.
 *
 * @author Misagh Moayyed
 * @since 6.5.0
 */
public interface ThrottledSubmissionsStore<T extends ThrottledSubmission> {
    /**
     * Default bean name.
     */
    String BEAN_NAME = "throttleSubmissionStore";

    /**
     * The failure to store in place of the key's current record: the failure itself, keeping the record's lock while
     * the lock is still open and how many times the key was locked, counted with the failures of the record's window.
     * A window opens with the first failure of the key and lasts for the failure range; a failure made once the window
     * has passed opens a new one, counted from one.
     *
     * @param <T>        the submission type
     * @param submission the failure
     * @param existing   the key's current record, if any
     * @param range      the failure range, how long a window lasts
     * @return the record to store
     */
    @SuppressWarnings("unchecked")
    static <T extends ThrottledSubmission> T mergedFailure(final T submission, final @Nullable T existing, final Duration range) {
        if (existing == null) {
            return (T) submission.withFailures(1).withFirstFailure(submission.getValue()).withLocks(0);
        }
        val windowOpen = getWindowEnd(existing, range).isAfter(submission.getValue().toInstant());
        return (T) submission
            .withExpiration(existing.isStillInExpirationWindow() ? existing.getExpiration() : null)
            .withFailures(windowOpen ? existing.getFailures() + 1 : 1)
            .withFirstFailure(windowOpen ? getWindowStart(existing) : submission.getValue())
            .withLocks(existing.getLocks());
    }

    /**
     * When the submission's window of failures opened: its first failure, or its last failure for records that do not
     * carry the first.
     *
     * @param submission the submission
     * @return the start of the window
     */
    static ZonedDateTime getWindowStart(final ThrottledSubmission submission) {
        return Objects.requireNonNullElse(submission.getFirstFailure(), submission.getValue());
    }

    /**
     * When the submission's window of failures closes: the failure range after the window opened.
     *
     * @param submission the submission
     * @param range      the failure range
     * @return the end of the window
     */
    static Instant getWindowEnd(final ThrottledSubmission submission, final Duration range) {
        return getWindowStart(submission).toInstant().plus(range);
    }

    /**
     * Whether the submission's failures throttle the next attempt of its key: whether its window, still open, counts at
     * least as many failures as the threshold. A lock window is decided separately.
     *
     * @param submission the submission
     * @param threshold  the most failures a window may count before attempts are throttled
     * @param range      the failure range, how long a window lasts
     * @return true if the next attempt is throttled
     */
    static boolean isThrottling(final ThrottledSubmission submission, final int threshold, final Duration range) {
        return threshold > 0 && submission.getFailures() >= threshold
            && getWindowEnd(submission, range).isAfter(Instant.now(Clock.systemUTC()));
    }

    /**
     * The record to store to lock a key until the given time: the key's current record, or the given submission when
     * the key has none, locked until then, counting the lock when it turns failures into a throttle; nothing when the
     * record's lock is still open.
     *
     * @param <T>        the submission type
     * @param submission the submission to lock when the key has no record
     * @param existing   the key's current record, if any
     * @param expiration the end of the lock
     * @return the locked record, or null when the record's lock is still open
     */
    @SuppressWarnings("unchecked")
    static <T extends ThrottledSubmission> @Nullable T lockedUntil(final T submission, final @Nullable T existing,
                                                                  final ZonedDateTime expiration) {
        val current = existing != null ? existing : submission;
        if (current.isStillInExpirationWindow()) {
            return null;
        }
        val locks = isFirstLock(submission, existing) ? current.getLocks() + 1 : current.getLocks();
        return (T) current.withExpiration(expiration).withLocks(locks);
    }

    /**
     * Whether locking the key turns its failures into a throttle, which is when the key's current record, or the given
     * submission when the key has none, carries no lock yet: a lock that closed since, with no failure recorded after
     * it, is only renewed.
     *
     * @param <T>        the submission type
     * @param submission the submission to lock when the key has no record
     * @param existing   the key's current record, if any
     * @return true if the lock is the first since the key's last failure
     */
    static <T extends ThrottledSubmission> boolean isFirstLock(final T submission, final @Nullable T existing) {
        return (existing != null ? existing : submission).getExpiration() == null;
    }

    /**
     * Remove element passing the given condition.
     *
     * @param condition the condition
     */
    void removeIf(Predicate<T> condition);

    /**
     * Remove.
     *
     * @param key the key
     */
    void remove(String key);

    /**
     * Put.
     *
     * @param submission the submission
     */
    void put(T submission);

    /**
     * Determines whether the store contains the key.
     *
     * @param key the key
     * @return true/false
     */
    boolean contains(String key);

    /**
     * Get zoned date time.
     *
     * @param key the key
     * @return the zoned date time
     */
    @Nullable T get(String key);

    /**
     * Get entries.
     *
     * @return the stream
     */
    Stream<T> entries();

    /**
     * Whether the failures recorded for the key throttle its next attempt (see
     * {@link #isThrottling(ThrottledSubmission, int, Duration)}), under the threshold and failure range the store is
     * configured with.
     *
     * @param key the key
     * @return true/false
     */
    boolean exceedsThreshold(String key);

    /**
     * Release the records that can no longer throttle anyone.
     */
    void release();

    /**
     * Clear all store records.
     */
    void clear();

    /**
     * Whether the store removes a record on its own once it can no longer throttle anyone, rather than only when the
     * scheduled cleanup releases it.
     *
     * @return true if records expire on their own
     */
    default boolean isExpiringOnItsOwn() {
        return false;
    }

    /**
     * Record a failure as the key's last failure, in one operation, counted with the failures of the key's window (see
     * {@link #mergedFailure(ThrottledSubmission, ThrottledSubmission, Duration)}): the failure replaces the key's
     * record, except that a lock still open for the key is kept, so that a request that started before the key was
     * locked does not lift the lock when it fails. Stores that other requests or nodes change at the same time read and
     * write the record as one, so that a lock set or a failure counted in between is never lost.
     *
     * @param submission the failure, without a lock
     */
    void recordFailure(T submission);

    /**
     * Find the records of a username, of a client address, or of both, by the username as throttling compares
     * usernames, regardless of case, accents and spacing, and the address as recorded. A criterion that is not given
     * matches every record. Stores that index either look the records up rather than reading every record.
     *
     * @param usernameKey     the username as throttling compares usernames, or null for any
     * @param clientIpAddress the client address, or null for any
     * @return the matching records
     */
    default Stream<T> find(final @Nullable String usernameKey, final @Nullable String clientIpAddress) {
        return entries().filter(submission -> (usernameKey == null || usernameKey.equals(submission.getUsernameKey()))
            && (clientIpAddress == null || clientIpAddress.equals(submission.getClientIpAddress())));
    }

    /**
     * Remove the records of a username, of a client address, or of both, matched the way {@link #find(String, String)}
     * matches them. Nothing is removed unless at least one criterion is given.
     *
     * @param usernameKey     the username as throttling compares usernames, or null for any
     * @param clientIpAddress the client address, or null for any
     * @return how many records were removed
     */
    default long removeAll(final @Nullable String usernameKey, final @Nullable String clientIpAddress) {
        if (usernameKey == null && clientIpAddress == null) {
            return 0;
        }
        val keys = find(usernameKey, clientIpAddress).map(ThrottledSubmission::getKey).toList();
        keys.forEach(this::remove);
        return keys.size();
    }

    /**
     * Lock the submission's key until the given time, in one operation, unless a lock is still open for the key. The
     * lock is set on the key's current record, which may hold a failure newer than the given submission, or on the
     * given submission when the key has no record. The default reads the record and then writes it; stores that other
     * requests or nodes change at the same time do both as one, so that a failure recorded in between is never lost.
     *
     * @param submission the submission whose key to lock
     * @param expiration the end of the lock
     * @return the locked record when this call turned the key's failures into a throttle (see
     *     {@link #isFirstLock(ThrottledSubmission, ThrottledSubmission)}), or null when a lock was still open or a
     *     closed one was only renewed
     */
    default @Nullable T lock(final T submission, final ZonedDateTime expiration) {
        val existing = get(submission.getKey());
        val locked = lockedUntil(submission, existing, expiration);
        if (locked == null) {
            return null;
        }
        put(locked);
        return isFirstLock(submission, existing) ? locked : null;
    }
}
