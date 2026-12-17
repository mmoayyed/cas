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
     * the lock is still open, counted with the failures of the record, which also gives the time of the first of them
     * and how many times the key was locked.
     *
     * @param <T>        the submission type
     * @param submission the failure
     * @param existing   the key's current record, if any
     * @return the record to store
     */
    @SuppressWarnings("unchecked")
    static <T extends ThrottledSubmission> T mergedFailure(final T submission, final @Nullable T existing) {
        if (existing == null) {
            return (T) submission.withFailures(1).withFirstFailure(submission.getValue()).withLocks(0);
        }
        return (T) submission
            .withExpiration(existing.isStillInExpirationWindow() ? existing.getExpiration() : null)
            .withFailures(existing.getFailures() + 1)
            .withFirstFailure(Objects.requireNonNullElse(existing.getFirstFailure(), existing.getValue()))
            .withLocks(existing.getLocks());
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
     * Determines whether the submission exceeds the threshold.
     *
     * @param key           the key
     * @param thresholdRate the threshold rate
     * @return true/false
     */
    boolean exceedsThreshold(String key, double thresholdRate);

    /**
     * Release.
     *
     * @param thresholdRate the threshold rate
     */
    void release(double thresholdRate);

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
     * Record a failure as the key's last failure, in one operation: the failure replaces the key's record, except that
     * a lock still open for the key is kept, so that a request that started before the key was locked does not lift
     * the lock when it fails. The default reads the record and then writes it; stores that other requests or nodes
     * change at the same time do both as one, so that a lock set in between is never lost.
     *
     * @param submission the failure, without a lock
     */
    default void recordFailure(final T submission) {
        put(mergedFailure(submission, get(submission.getKey())));
    }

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
