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
     * has passed opens a new one, counted from one. The record's attempts in progress are kept, moved on to the bucket
     * of the failure's time (see {@link #getPending(ThrottledSubmission, Instant, Duration)}), and the failure of an
     * attempt that was reserved before it was made is no longer in progress: it counts as a failure instead, taken from
     * the bucket its reservation was counted in, if that bucket still counts.
     *
     * @param <T>        the submission type
     * @param submission the failure
     * @param existing   the key's current record, if any
     * @param range      the failure range, how long a window lasts
     * @param reservedAt when the attempt was reserved, or null when it was not
     * @param timeout    the reservation timeout, how long a bucket of attempts in progress lasts
     * @return the record to store
     */
    @SuppressWarnings("unchecked")
    static <T extends ThrottledSubmission> T mergedFailure(final T submission, final @Nullable T existing, final Duration range,
                                                           final @Nullable ZonedDateTime reservedAt, final Duration timeout) {
        if (existing == null) {
            return (T) submission.withFailures(1).withFirstFailure(submission.getValue()).withLocks(0)
                .withPending(0).withPreviousPending(0).withReservationBucket(null);
        }
        val windowOpen = getWindowEnd(existing, range).isAfter(submission.getValue().toInstant());
        val inProgress = settled(rolled(existing, submission.getValue().toInstant(), timeout), reservedAt, timeout);
        return (T) submission
            .withExpiration(existing.isStillInExpirationWindow() ? existing.getExpiration() : null)
            .withPending(inProgress.getPending())
            .withPreviousPending(inProgress.getPreviousPending())
            .withReservationBucket(inProgress.getReservationBucket())
            .withFailures(windowOpen ? existing.getFailures() + 1 : 1)
            .withFirstFailure(windowOpen ? getWindowStart(existing) : submission.getValue())
            .withLocks(existing.getLocks());
    }

    /**
     * The bucket of attempts in progress that a time falls in: how many reservation timeouts have passed since the
     * epoch. Buckets are the same on every node and in every store, so that a store can tell them apart by arithmetic.
     *
     * @param at      the time
     * @param timeout the reservation timeout, how long a bucket lasts, at least a millisecond
     * @return the bucket
     */
    static long getReservationBucket(final Instant at, final Duration timeout) {
        return Math.floorDiv(at.toEpochMilli(), Math.max(1L, timeout.toMillis()));
    }

    /**
     * When a bucket of attempts in progress starts.
     *
     * @param bucket  the bucket
     * @param timeout the reservation timeout, how long a bucket lasts, at least a millisecond
     * @return the start of the bucket
     */
    static ZonedDateTime getReservationBucketStart(final long bucket, final Duration timeout) {
        return Instant.ofEpochMilli(bucket * Math.max(1L, timeout.toMillis())).atZone(ZoneOffset.UTC);
    }

    /**
     * How many attempts of the submission's key are still in progress at the given time. Attempts in progress are
     * counted in buckets of the reservation timeout: those of the record's current bucket count until the end of the
     * bucket after it, and those of the bucket before until the end of the current one, so that an attempt counts for
     * at least the reservation timeout after it was reserved and at most twice as long. A request that started that
     * long ago has settled or never will, as one that crashed or whose node was lost, so that attempts which were never
     * settled stop holding the key back within twice the reservation timeout, however many attempts keep being counted
     * for the key in the meantime. A record that does not tell when its current bucket started counts none.
     *
     * @param submission the submission
     * @param at         when the attempts are counted
     * @param timeout    the reservation timeout, how long a bucket of attempts in progress lasts
     * @return the attempts in progress
     */
    static int getPending(final ThrottledSubmission submission, final Instant at, final Duration timeout) {
        val bucket = submission.getReservationBucket();
        if (bucket == null) {
            return 0;
        }
        val elapsed = getReservationBucket(at, timeout) - getReservationBucket(bucket.toInstant(), timeout);
        if (elapsed <= 0) {
            return Math.max(0, submission.getPending());
        }
        return elapsed == 1 ? Math.max(0, submission.getPending() - submission.getPreviousPending()) : 0;
    }

    /**
     * Until when the record must be kept for its attempts in progress: the end of the bucket after its current one, if
     * it counts any attempt in progress.
     *
     * @param submission the submission
     * @param timeout    the reservation timeout, how long a bucket of attempts in progress lasts
     * @return the time its attempts in progress stop counting, if it counts any
     */
    static Optional<Instant> getPendingEnd(final ThrottledSubmission submission, final Duration timeout) {
        return Optional.ofNullable(submission.getReservationBucket())
            .filter(_ -> submission.getPending() > 0)
            .map(bucket -> getReservationBucketStart(getReservationBucket(bucket.toInstant(), timeout) + 2, timeout).toInstant());
    }

    /**
     * The record with its buckets of attempts in progress moved on to the bucket of the given time: when that is the
     * bucket after the record's current one, the attempts of the current bucket are those of the bucket before and the
     * bucket before is dropped; when it is later still, both are dropped. A record already in that bucket, or in a later
     * one, is kept as it is.
     */
    @SuppressWarnings("unchecked")
    private static <T extends ThrottledSubmission> T rolled(final T submission, final Instant at, final Duration timeout) {
        val bucket = submission.getReservationBucket();
        if (bucket == null) {
            return (T) submission.withPending(0).withPreviousPending(0);
        }
        val current = getReservationBucket(at, timeout);
        val elapsed = current - getReservationBucket(bucket.toInstant(), timeout);
        if (elapsed <= 0) {
            return submission;
        }
        val carried = elapsed == 1 ? Math.max(0, submission.getPending() - submission.getPreviousPending()) : 0;
        return (T) submission.withPending(carried).withPreviousPending(carried)
            .withReservationBucket(getReservationBucketStart(current, timeout));
    }

    /**
     * The record counting one attempt in progress fewer, taken from the bucket the attempt was reserved in: the current
     * bucket, or the bucket before; nothing when that bucket no longer counts, or the bucket has no attempt to take.
     */
    @SuppressWarnings("unchecked")
    private static <T extends ThrottledSubmission> T settled(final T submission, final @Nullable ZonedDateTime reservedAt,
                                                            final Duration timeout) {
        val bucket = submission.getReservationBucket();
        if (reservedAt == null || bucket == null) {
            return submission;
        }
        val elapsed = getReservationBucket(bucket.toInstant(), timeout) - getReservationBucket(reservedAt.toInstant(), timeout);
        if (elapsed <= 0 && submission.getPending() > submission.getPreviousPending()) {
            return (T) submission.withPending(submission.getPending() - 1);
        }
        if (elapsed == 1 && submission.getPreviousPending() > 0) {
            return (T) submission.withPending(submission.getPending() - 1).withPreviousPending(submission.getPreviousPending() - 1);
        }
        return submission;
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
     * Get at most the given number of entries. Stores that read from a database override it to limit the read itself,
     * so that a listing never loads the whole store.
     *
     * @param limit the most entries to return
     * @return the stream
     */
    default Stream<T> entries(final long limit) {
        return limit <= 0 ? Stream.empty() : entries().limit(limit);
    }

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
     *
     * @return how many records were released; none for a store whose records expire on their own
     */
    long release();

    /**
     * How many records the store keeps. The default reads every record; a store that can count its records without
     * reading them counts them itself.
     *
     * @return the number of records
     */
    default long count() {
        return entries().count();
    }

    /**
     * How many records are locked now, their lock window still open. The default reads every record; a store that can
     * count them without reading every record counts them itself.
     *
     * @return the number of locked records
     */
    default long countLocked() {
        return entries().filter(ThrottledSubmission::isStillInExpirationWindow).count();
    }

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
     * {@link #mergedFailure(ThrottledSubmission, ThrottledSubmission, Duration, ZonedDateTime, Duration)}): the failure
     * replaces the key's record, except that a lock still open for the key is kept, so that a request that started
     * before the key was locked does not lift the lock when it fails. Stores that other requests or nodes change at the
     * same time read and write the record as one, so that a lock set or a failure counted in between is never lost.
     *
     * @param submission the failure, without a lock
     */
    default void recordFailure(final T submission) {
        recordFailure(submission, null);
    }

    /**
     * Record a failure as {@link #recordFailure(ThrottledSubmission)} does, for an attempt that may have been reserved
     * before it was made (see {@link #reserve(ThrottledSubmission, int)}), which then counts one pending attempt fewer,
     * taken from the bucket its reservation was counted in.
     *
     * @param submission the failure, without a lock
     * @param reservedAt when the attempt was reserved, the time of the attempt that was reserved, or null when it was not
     */
    void recordFailure(T submission, @Nullable ZonedDateTime reservedAt);

    /**
     * Count an attempt as pending before it is made, in one operation, unless the key's failures in its open window and
     * its pending attempts together already reach the threshold: attempts made at the same time then cannot all pass
     * before the first of them fails. Pending attempts never throttle or lock the key by themselves. An attempt that
     * fails is settled as a failure (see {@link #recordFailure(ThrottledSubmission, ZonedDateTime)}), and one that does
     * not gives its count back (see {@link #giveBack(ThrottledSubmission)}), both by the time of the attempt, which tells
     * the bucket it was counted in. Attempts that are never settled, as those of a request that crashed or of a node
     * that was lost, stop counting within twice the reservation timeout, however many attempts are counted for the key
     * in the meantime (see {@link #getPending(ThrottledSubmission, Instant, Duration)}), so that they cannot hold the
     * key back for good.
     *
     * @param submission the attempt
     * @param threshold  the most attempts a window may count
     * @return true if the attempt was counted, false if the window counts as many as the threshold
     */
    boolean reserve(T submission, int threshold);

    /**
     * Give back the count of a reserved attempt that did not fail, in one operation: the key counts one pending attempt
     * fewer, taken from the bucket the attempt was counted in, which the time of the attempt tells, and a record left
     * with no failures and no attempts in progress that still count (see
     * {@link #getPending(ThrottledSubmission, Instant, Duration)}), never locked and not locked now is removed.
     *
     * @param submission the attempt, as it was reserved
     */
    void giveBack(T submission);

    /**
     * The record to store when an attempt is reserved: the key's record counting one more pending attempt, starting afresh
     * when its window of failures has closed, or the attempt itself as the only pending one when the key has no record;
     * nothing when the failures of the open window and the pending attempts already reach the threshold. The record's
     * buckets of attempts in progress first move on to the bucket of the attempt's time, dropping the attempts that no
     * longer count then (see {@link #getPending(ThrottledSubmission, Instant, Duration)}), and the attempt is counted in
     * the current bucket, or in the bucket before when it was made before the current bucket started, as on a node whose
     * clock is behind.
     *
     * @param <T>        the submission type
     * @param submission the attempt
     * @param existing   the key's current record, if any
     * @param threshold  the most attempts a window may count
     * @param range      the failure range, how long a window lasts
     * @param timeout    the reservation timeout, how long a bucket of attempts in progress lasts
     * @return the record to store, or null when the attempt cannot be counted
     */
    @SuppressWarnings("unchecked")
    static <T extends ThrottledSubmission> @Nullable T reserved(final T submission, final @Nullable T existing,
                                                               final int threshold, final Duration range, final Duration timeout) {
        val at = submission.getValue();
        val bucket = getReservationBucket(at.toInstant(), timeout);
        if (existing == null) {
            return (T) submission.withFailures(0).withFirstFailure(null).withLocks(0)
                .withPending(1).withPreviousPending(0).withReservationBucket(getReservationBucketStart(bucket, timeout));
        }
        val windowOpen = getWindowEnd(existing, range).isAfter(at.toInstant());
        val rolled = rolled(existing, at.toInstant(), timeout);
        if ((windowOpen ? existing.getFailures() : 0) + rolled.getPending() >= threshold) {
            return null;
        }
        val current = rolled.getReservationBucket();
        val counted = current == null
            ? (T) rolled.withPending(1).withPreviousPending(0).withReservationBucket(getReservationBucketStart(bucket, timeout))
            : (T) rolled.withPending(rolled.getPending() + 1).withPreviousPending(getReservationBucket(current.toInstant(), timeout) > bucket
                ? rolled.getPreviousPending() + 1
                : rolled.getPreviousPending());
        return windowOpen ? counted : (T) counted.withFailures(0).withFirstFailure(null).withValue(at);
    }

    /**
     * The record to store when a reserved attempt gives its count back: the key's record counting one pending attempt
     * fewer, taken from the bucket the attempt was reserved in, if that bucket still counts, or nothing when the record
     * is left with no failures and no attempts in progress that still count now (see
     * {@link #getPending(ThrottledSubmission, Instant, Duration)}), was never locked and is not locked now, so that it
     * is removed.
     *
     * @param <T>        the submission type
     * @param existing   the key's current record
     * @param reservedAt when the attempt was reserved
     * @param timeout    the reservation timeout, how long a bucket of attempts in progress lasts
     * @return the record to store, or null to remove it
     */
    static <T extends ThrottledSubmission> @Nullable T givenBack(final T existing, final ZonedDateTime reservedAt, final Duration timeout) {
        val remaining = settled(existing, reservedAt, timeout);
        if (getPending(remaining, Instant.now(Clock.systemUTC()), timeout) == 0 && remaining.getFailures() == 0
            && remaining.getLocks() == 0 && !remaining.isStillInExpirationWindow()) {
            return null;
        }
        return remaining;
    }

    /**
     * Find the records of a username, of a client address, or of both, by the username as throttling compares
     * usernames, regardless of case, accents and spacing, and the address as recorded. A criterion that is not given
     * matches every record. Stores that index either look the records up rather than reading every record. Records of a
     * client address alone carry no username, only the username an attempt named for display (see
     * {@link ThrottledSubmission#getAttemptedUsername()}), so a username never matches them.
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
     *     closed one was only renewed; the throttle never asks to lock a record that carries a lock, open or closed, so
     *     that a closed lock is renewed only when a failure was recorded after it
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
