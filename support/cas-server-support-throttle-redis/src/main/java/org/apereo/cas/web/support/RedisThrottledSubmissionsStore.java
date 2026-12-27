package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.redis.core.CasRedisTemplate;
import org.apereo.cas.throttle.AbstractThrottledSubmissionsStore;
import org.apereo.cas.throttle.ThrottledRequestFilter;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * This is {@link RedisThrottledSubmissionsStore}, which keeps throttled submissions in Redis, so that every CAS node
 * sees the same failures and locks. Each submission is a hash of plain text fields under its own key, every field
 * written at once so that a newer submission replaces an older one as a whole, and the key expires once the submission
 * can no longer throttle anyone. Failures and locks are recorded by scripts that read and write the hash in one step,
 * so that neither undoes the other when two nodes write the same key at once. Records that failed or were locked are
 * indexed by username and by client address in sorted sets scored by when the record can no longer live, so that an
 * index drops what expired whenever it is written, and records are dropped from the indexes when they are removed. The
 * username a failure of a client address alone named is kept with its record to be shown, and never indexed.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
public class RedisThrottledSubmissionsStore extends AbstractThrottledSubmissionsStore<ThrottledSubmission> {
    /**
     * Redis key prefix for throttled submissions.
     */
    public static final String KEY_PREFIX = "CasThrottleRecord:";

    /**
     * Redis key prefix of the sorted sets that index throttled submissions by username and by client address.
     */
    static final String INDEX_PREFIX = "CasThrottleRecordIndex:";

    /**
     * Redis key prefix of the sorted sets that index throttled submissions by username.
     */
    static final String USERNAME_INDEX_PREFIX = INDEX_PREFIX + "username:";

    /**
     * Redis key prefix of the sorted sets that index throttled submissions by client address.
     */
    static final String ADDRESS_INDEX_PREFIX = INDEX_PREFIX + "address:";

    private static final String FIELD_KEY = "key";

    private static final String FIELD_SUBMISSION_ID = "submissionId";

    private static final String FIELD_USERNAME = "username";

    private static final String FIELD_CLIENT_IP_ADDRESS = "clientIpAddress";

    private static final String FIELD_VALUE = "value";

    private static final String FIELD_EXPIRATION = "expiration";

    private static final String FIELD_TENANT = "tenant";

    private static final String FIELD_USERNAME_KEY = "usernameKey";

    private static final String FIELD_FAILURES = "failures";

    private static final String FIELD_FIRST_FAILURE = "firstFailure";

    private static final String FIELD_LOCKS = "locks";

    private static final String FIELD_ENDPOINT = "endpoint";

    private static final String FIELD_NODE = "node";

    private static final String FIELD_PENDING = "pending";

    private static final String FIELD_ATTEMPTED_USERNAME = "attemptedUsername";

    private static final String FIELD_PREVIOUS_PENDING = "previousPending";

    private static final String FIELD_RESERVATION_BUCKET = "reservationBucket";

    private static final long GIVEN_BACK_AND_REMOVED = 2;

    /**
     * Functions of the scripts that count attempts in progress in buckets of the reservation timeout, as
     * {@link ThrottledSubmissionsStore#getPending(ThrottledSubmission, Instant, Duration)} does: {@code rolled} reads the
     * record's attempts in progress, the part of them counted in the bucket before and the start of the current bucket,
     * moved on to the bucket of the given time; {@code settled} takes a settled attempt from the bucket it was reserved
     * in; {@code live} tells how many still count at the given time; {@code pendingEnd} when they stop counting; and
     * {@code stamp} writes a time in milliseconds, or nothing.
     */
    private static final String PENDING_FUNCTIONS = """
        local function bucketOf(at, timeout)
            return math.floor(at / timeout)
        end
        local function stamp(value)
            if value then
                return string.format('%%.0f', value)
            end
            return ''
        end
        local function rolled(key, at, timeout)
            local pending = tonumber(redis.call('HGET', key, '%1$s')) or 0
            local previous = tonumber(redis.call('HGET', key, '%2$s')) or 0
            local bucket = tonumber(redis.call('HGET', key, '%3$s'))
            if not bucket then
                return 0, 0, nil
            end
            local current = bucketOf(at, timeout)
            local elapsed = current - bucketOf(bucket, timeout)
            if elapsed <= 0 then
                return pending, previous, bucket
            end
            local carried = 0
            if elapsed == 1 then
                carried = math.max(0, pending - previous)
            end
            return carried, carried, current * timeout
        end
        local function settled(pending, previous, bucket, reservedAt, timeout)
            if not reservedAt or not bucket then
                return pending, previous
            end
            local elapsed = bucketOf(bucket, timeout) - bucketOf(reservedAt, timeout)
            if elapsed <= 0 and pending > previous then
                return pending - 1, previous
            end
            if elapsed == 1 and previous > 0 then
                return pending - 1, previous - 1
            end
            return pending, previous
        end
        local function live(pending, previous, bucket, at, timeout)
            if not bucket then
                return 0
            end
            local elapsed = bucketOf(at, timeout) - bucketOf(bucket, timeout)
            if elapsed <= 0 then
                return math.max(0, pending)
            end
            if elapsed == 1 then
                return math.max(0, pending - previous)
            end
            return 0
        end
        local function pendingEnd(pending, bucket, timeout)
            if pending > 0 and bucket then
                return (bucketOf(bucket, timeout) + 2) * timeout
            end
            return nil
        end
        """.formatted(FIELD_PENDING, FIELD_PREVIOUS_PENDING, FIELD_RESERVATION_BUCKET);

    private static final RedisScript<Long> RECORD_FAILURE_SCRIPT = RedisScript.of(PENDING_FUNCTIONS + """
        local expiration = redis.call('HGET', KEYS[1], '%6$s')
        if not expiration or expiration == '' or tonumber(expiration) < tonumber(ARGV[1]) then
            expiration = ''
        end
        local first = redis.call('HGET', KEYS[1], '%10$s')
        if not first or first == '' then
            first = redis.call('HGET', KEYS[1], '%2$s')
        end
        local failures = 1
        if first and first ~= '' and tonumber(first) + tonumber(ARGV[12]) > tonumber(ARGV[3]) then
            failures = (tonumber(redis.call('HGET', KEYS[1], '%9$s')) or 0) + 1
        else
            first = ARGV[3]
        end
        local timeout = tonumber(ARGV[16])
        local pending, previous, bucket = rolled(KEYS[1], tonumber(ARGV[3]), timeout)
        pending, previous = settled(pending, previous, bucket, tonumber(ARGV[17]), timeout)
        redis.call('HSET', KEYS[1], '%1$s', ARGV[2], '%2$s', ARGV[3], '%3$s', ARGV[4],
            '%4$s', ARGV[5], '%5$s', ARGV[6], '%6$s', expiration, '%7$s', ARGV[8],
            '%8$s', ARGV[9], '%9$s', failures, '%10$s', first, '%12$s', ARGV[10], '%13$s', ARGV[11], '%14$s', pending, '%15$s', ARGV[15],
            '%16$s', previous, '%17$s', stamp(bucket))
        redis.call('HSETNX', KEYS[1], '%11$s', 0)
        local expireAt = tonumber(ARGV[7])
        if expiration ~= '' and tonumber(expiration) > expireAt then
            expireAt = tonumber(expiration)
        end
        local remembered = tonumber(ARGV[3]) + tonumber(ARGV[13])
        if expiration ~= '' and tonumber(expiration) + tonumber(ARGV[13]) > remembered then
            remembered = tonumber(expiration) + tonumber(ARGV[13])
        end
        if (tonumber(redis.call('HGET', KEYS[1], '%11$s')) or 0) > 0 and remembered > expireAt then
            expireAt = remembered
        end
        local counting = pendingEnd(pending, bucket, timeout)
        if counting and counting > expireAt then
            expireAt = counting
        end
        redis.call('PEXPIREAT', KEYS[1], string.format('%%.0f', expireAt))
        return 1
        """.formatted(FIELD_KEY, FIELD_VALUE, FIELD_SUBMISSION_ID, FIELD_USERNAME, FIELD_CLIENT_IP_ADDRESS, FIELD_EXPIRATION, FIELD_TENANT,
            FIELD_USERNAME_KEY, FIELD_FAILURES, FIELD_FIRST_FAILURE, FIELD_LOCKS, FIELD_ENDPOINT, FIELD_NODE, FIELD_PENDING,
            FIELD_ATTEMPTED_USERNAME, FIELD_PREVIOUS_PENDING, FIELD_RESERVATION_BUCKET), Long.class);

    private static final RedisScript<Long> RESERVE_SCRIPT = RedisScript.of(PENDING_FUNCTIONS + """
        local value = redis.call('HGET', KEYS[1], '%2$s')
        local first = redis.call('HGET', KEYS[1], '%10$s')
        if not first or first == '' then
            first = value
        end
        local failures = tonumber(redis.call('HGET', KEYS[1], '%9$s')) or 0
        local at = tonumber(ARGV[3])
        local timeout = tonumber(ARGV[16])
        local pending, previous, bucket = rolled(KEYS[1], at, timeout)
        local open = value and value ~= '' and first and first ~= '' and tonumber(first) + tonumber(ARGV[12]) > tonumber(ARGV[3])
        if not open then
            failures = 0
        end
        if failures + pending >= tonumber(ARGV[14]) then
            return 0
        end
        if not value or value == '' then
            redis.call('HSET', KEYS[1], '%1$s', ARGV[2], '%2$s', ARGV[3], '%3$s', ARGV[4], '%4$s', ARGV[5], '%5$s', ARGV[6],
                '%6$s', '', '%7$s', ARGV[8], '%8$s', ARGV[9], '%9$s', 0, '%10$s', '', '%11$s', 0, '%12$s', ARGV[10], '%13$s', ARGV[11])
        elseif not open then
            redis.call('HSET', KEYS[1], '%2$s', ARGV[3], '%9$s', 0, '%10$s', '')
        end
        if not bucket then
            bucket = bucketOf(at, timeout) * timeout
            pending = 1
            previous = 0
        else
            pending = pending + 1
            if bucketOf(bucket, timeout) > bucketOf(at, timeout) then
                previous = previous + 1
            end
        end
        redis.call('HSET', KEYS[1], '%14$s', pending, '%15$s', previous, '%16$s', stamp(bucket))
        if not open then
            local expireAt = tonumber(ARGV[7])
            local expiration = redis.call('HGET', KEYS[1], '%6$s')
            if expiration and expiration ~= '' and tonumber(expiration) > expireAt then
                expireAt = tonumber(expiration)
            end
            if (tonumber(redis.call('HGET', KEYS[1], '%11$s')) or 0) > 0 then
                local remembered = tonumber(ARGV[3]) + tonumber(ARGV[13])
                if expiration and expiration ~= '' and tonumber(expiration) + tonumber(ARGV[13]) > remembered then
                    remembered = tonumber(expiration) + tonumber(ARGV[13])
                end
                if remembered > expireAt then
                    expireAt = remembered
                end
            end
            redis.call('PEXPIREAT', KEYS[1], string.format('%%.0f', expireAt))
        end
        local counting = pendingEnd(pending, bucket, timeout)
        local ttl = redis.call('PTTL', KEYS[1])
        if ttl >= 0 and tonumber(ARGV[1]) + ttl < counting then
            redis.call('PEXPIREAT', KEYS[1], string.format('%%.0f', counting))
        end
        return 1
        """.formatted(FIELD_KEY, FIELD_VALUE, FIELD_SUBMISSION_ID, FIELD_USERNAME, FIELD_CLIENT_IP_ADDRESS, FIELD_EXPIRATION, FIELD_TENANT,
            FIELD_USERNAME_KEY, FIELD_FAILURES, FIELD_FIRST_FAILURE, FIELD_LOCKS, FIELD_ENDPOINT, FIELD_NODE, FIELD_PENDING,
            FIELD_PREVIOUS_PENDING, FIELD_RESERVATION_BUCKET), Long.class);

    private static final RedisScript<Long> GIVE_BACK_SCRIPT = RedisScript.of(PENDING_FUNCTIONS + """
        local pending = tonumber(redis.call('HGET', KEYS[1], '%4$s'))
        if not pending then
            return 0
        end
        local timeout = tonumber(ARGV[2])
        local previous = tonumber(redis.call('HGET', KEYS[1], '%5$s')) or 0
        local bucket = tonumber(redis.call('HGET', KEYS[1], '%6$s'))
        pending, previous = settled(pending, previous, bucket, tonumber(ARGV[3]), timeout)
        local expiration = redis.call('HGET', KEYS[1], '%2$s')
        local locked = expiration and expiration ~= '' and tonumber(expiration) >= tonumber(ARGV[1])
        if live(pending, previous, bucket, tonumber(ARGV[1]), timeout) == 0 and (tonumber(redis.call('HGET', KEYS[1], '%1$s')) or 0) == 0
            and (tonumber(redis.call('HGET', KEYS[1], '%3$s')) or 0) == 0 and not locked then
            redis.call('DEL', KEYS[1])
            return 2
        end
        redis.call('HSET', KEYS[1], '%4$s', pending, '%5$s', previous)
        return 1
        """.formatted(FIELD_FAILURES, FIELD_EXPIRATION, FIELD_LOCKS, FIELD_PENDING, FIELD_PREVIOUS_PENDING, FIELD_RESERVATION_BUCKET), Long.class);

    private static final long LOCK_FIRST = 2;

    private static final int ENTRIES_BATCH_SIZE = 500;

    private static final RedisScript<Long> LOCK_SCRIPT = RedisScript.of(PENDING_FUNCTIONS + """
        local expiration = redis.call('HGET', KEYS[1], '%6$s')
        if expiration and expiration ~= '' and tonumber(expiration) >= tonumber(ARGV[1]) then
            return 0
        end
        local first = 1
        if not expiration or expiration == '' then
            first = 2
        end
        local value = redis.call('HGET', KEYS[1], '%2$s')
        if not value or value == '' then
            value = ARGV[4]
            redis.call('HSET', KEYS[1], '%1$s', ARGV[3], '%2$s', value, '%3$s', ARGV[5],
                '%4$s', ARGV[6], '%5$s', ARGV[7], '%7$s', ARGV[9], '%8$s', ARGV[10],
                '%9$s', ARGV[11], '%10$s', ARGV[12], '%12$s', ARGV[13], '%13$s', ARGV[14])
        end
        redis.call('HSET', KEYS[1], '%6$s', ARGV[2])
        if first == 2 then
            redis.call('HINCRBY', KEYS[1], '%11$s', 1)
        end
        local expireAt = tonumber(value) + tonumber(ARGV[8])
        local remembered = tonumber(ARGV[2]) + tonumber(ARGV[15])
        if remembered > expireAt then
            expireAt = remembered
        end
        local counting = pendingEnd(tonumber(redis.call('HGET', KEYS[1], '%14$s')) or 0,
            tonumber(redis.call('HGET', KEYS[1], '%15$s')), tonumber(ARGV[16]))
        if counting and counting > expireAt then
            expireAt = counting
        end
        redis.call('PEXPIREAT', KEYS[1], string.format('%%.0f', expireAt))
        return first
        """.formatted(FIELD_KEY, FIELD_VALUE, FIELD_SUBMISSION_ID, FIELD_USERNAME, FIELD_CLIENT_IP_ADDRESS, FIELD_EXPIRATION, FIELD_TENANT,
            FIELD_USERNAME_KEY, FIELD_FAILURES, FIELD_FIRST_FAILURE, FIELD_LOCKS, FIELD_ENDPOINT, FIELD_NODE, FIELD_PENDING,
            FIELD_RESERVATION_BUCKET), Long.class);

    private final CasRedisTemplate<String, String> redisTemplate;

    public RedisThrottledSubmissionsStore(final CasConfigurationProperties casProperties,
                                          final CasRedisTemplate<String, String> redisTemplate) {
        super(casProperties);
        this.redisTemplate = redisTemplate;
    }

    @Override
    public void removeIf(final Predicate<ThrottledSubmission> condition) {
        entries().filter(condition).map(ThrottledSubmission::getKey).forEach(this::remove);
    }

    /**
     * Remove the record and drop it from the indexes of its username and its client address.
     *
     * @param key the key
     */
    @Override
    public void remove(final String key) {
        val redisKey = KEY_PREFIX + key;
        val indexed = redisTemplate.<String, String>opsForHash().multiGet(redisKey, List.of(FIELD_USERNAME_KEY, FIELD_CLIENT_IP_ADDRESS));
        redisTemplate.delete(redisKey);
        unindex(key, indexed.getFirst(), indexed.getLast());
    }

    @Override
    public void put(final ThrottledSubmission submission) {
        val fields = new LinkedHashMap<String, String>();
        fields.put(FIELD_KEY, submission.getKey());
        fields.put(FIELD_VALUE, toEpochMillis(submission.getValue()));
        fields.put(FIELD_SUBMISSION_ID, StringUtils.defaultString(submission.getId()));
        fields.put(FIELD_USERNAME, StringUtils.defaultString(submission.getUsername()));
        fields.put(FIELD_CLIENT_IP_ADDRESS, StringUtils.defaultString(submission.getClientIpAddress()));
        fields.put(FIELD_TENANT, StringUtils.defaultString(submission.getTenant()));
        fields.put(FIELD_USERNAME_KEY, StringUtils.defaultString(ThrottledRequestFilter.usernameKey(submission.getUsername())));
        fields.put(FIELD_ATTEMPTED_USERNAME, StringUtils.defaultString(submission.getAttemptedUsername()));
        fields.put(FIELD_FAILURES, String.valueOf(submission.getFailures()));
        fields.put(FIELD_FIRST_FAILURE, Optional.ofNullable(submission.getFirstFailure())
            .map(RedisThrottledSubmissionsStore::toEpochMillis)
            .orElse(StringUtils.EMPTY));
        fields.put(FIELD_LOCKS, String.valueOf(submission.getLocks()));
        fields.put(FIELD_PENDING, String.valueOf(submission.getPending()));
        fields.put(FIELD_PREVIOUS_PENDING, String.valueOf(submission.getPreviousPending()));
        fields.put(FIELD_RESERVATION_BUCKET, Optional.ofNullable(submission.getReservationBucket())
            .map(RedisThrottledSubmissionsStore::toEpochMillis)
            .orElse(StringUtils.EMPTY));
        fields.put(FIELD_ENDPOINT, StringUtils.defaultString(submission.getEndpoint()));
        fields.put(FIELD_NODE, StringUtils.defaultString(submission.getNode()));
        fields.put(FIELD_EXPIRATION, Optional.ofNullable(submission.getExpiration())
            .map(RedisThrottledSubmissionsStore::toEpochMillis)
            .orElse(StringUtils.EMPTY));
        val redisKey = KEY_PREFIX + submission.getKey();
        redisTemplate.opsForHash().putAll(redisKey, fields);
        redisTemplate.expireAt(redisKey, getExpirationInstant(submission));
        index(submission);
        LOGGER.debug("Stored throttled submission [{}]", submission.getKey());
    }

    /**
     * Record the failure with one script, which counts it with the failures of the record's window, or opens a new
     * window once the record's has passed, keeps a lock still open for the key and extends the key's expiry to the
     * later of the lock and the failure range, or, for a key that was locked, to the end of the time its locks are
     * remembered, and as long as its attempts in progress count. The attempts in progress move on to the bucket of the
     * failure's time, and a reserved attempt is no longer counted in progress, taken from the bucket it was reserved in.
     *
     * @param submission the failure, without a lock
     * @param reservedAt when the attempt was reserved, or null when it was not
     */
    @Override
    public void recordFailure(final ThrottledSubmission submission, final @Nullable ZonedDateTime reservedAt) {
        redisTemplate.execute(RECORD_FAILURE_SCRIPT, List.of(KEY_PREFIX + submission.getKey()),
            scriptArguments(submission, StringUtils.EMPTY, reservedAt));
        index(submission);
        LOGGER.debug("Recorded throttled submission failure [{}]", submission.getKey());
    }

    /**
     * Reserve the attempt with one script, which counts it in the record's window unless the window already counts as
     * many as the threshold, or opens a new window counting it, keeping the key's expiry as recording a failure does, and
     * at least as long as its attempts in progress count. The attempts in progress move on to the bucket of the attempt's
     * time first, which drops those that no longer count. The record is not indexed, since most attempts succeed and give their count back; it is indexed once it fails.
     *
     * @param submission the attempt
     * @param threshold  the most attempts a window may count
     * @return true if the attempt was counted
     */
    @Override
    public boolean reserve(final ThrottledSubmission submission, final int threshold) {
        val result = redisTemplate.execute(RESERVE_SCRIPT, List.of(KEY_PREFIX + submission.getKey()),
            scriptArguments(submission, String.valueOf(threshold), null));
        return Objects.equals(result, 1L);
    }

    /**
     * Give the attempt's count back with one script, which takes it from the bucket it was reserved in, if that bucket
     * still counts, and removes a record left with no failures and no attempts in progress that still count, never locked
     * and not locked now; a removed record is dropped from the indexes too. Reserving an attempt does not index its record, but a failure of an earlier window
     * may have.
     *
     * @param submission the attempt
     */
    @Override
    public void giveBack(final ThrottledSubmission submission) {
        val result = redisTemplate.execute(GIVE_BACK_SCRIPT, List.of(KEY_PREFIX + submission.getKey()),
            String.valueOf(Instant.now(Clock.systemUTC()).toEpochMilli()),
            String.valueOf(getReservationTimeout().toMillis()),
            toEpochMillis(submission.getValue()));
        if (Objects.equals(result, GIVEN_BACK_AND_REMOVED)) {
            unindex(submission.getKey(), ThrottledRequestFilter.usernameKey(submission.getUsername()), submission.getClientIpAddress());
        }
    }

    private Object[] scriptArguments(final ThrottledSubmission submission, final String last, final @Nullable ZonedDateTime reservedAt) {
        return new Object[]{
            String.valueOf(Instant.now(Clock.systemUTC()).toEpochMilli()),
            submission.getKey(),
            toEpochMillis(submission.getValue()),
            StringUtils.defaultString(submission.getId()),
            StringUtils.defaultString(submission.getUsername()),
            StringUtils.defaultString(submission.getClientIpAddress()),
            String.valueOf(getExpirationInstant(submission).toEpochMilli()),
            StringUtils.defaultString(submission.getTenant()),
            StringUtils.defaultString(ThrottledRequestFilter.usernameKey(submission.getUsername())),
            StringUtils.defaultString(submission.getEndpoint()),
            StringUtils.defaultString(submission.getNode()),
            String.valueOf(getFailureRange(submission).toMillis()),
            String.valueOf(getLockHistoryRetention().toMillis()),
            last,
            StringUtils.defaultString(submission.getAttemptedUsername()),
            String.valueOf(getReservationTimeout().toMillis()),
            Optional.ofNullable(reservedAt).map(RedisThrottledSubmissionsStore::toEpochMillis).orElse(StringUtils.EMPTY)
        };
    }

    /**
     * Lock the key with one script, unless a lock is still open for it. The lock is set on the key's current record,
     * or on the given submission when the key has none, and the key's expiry is set to the latest of the end of the time
     * its locks are remembered after the lock, the failure range after the record's last failure and the end of the time
     * its attempts in progress count. The script answers 0 when a lock is still open, {@value #LOCK_FIRST} when the record carried no lock before, and 1 when a closed lock is renewed.
     *
     * @param submission the submission whose key to lock
     * @param expiration the end of the lock
     * @return the locked record when this call turned the key's failures into a throttle, or null otherwise
     */
    @Override
    public @Nullable ThrottledSubmission lock(final ThrottledSubmission submission, final ZonedDateTime expiration) {
        val result = redisTemplate.execute(LOCK_SCRIPT, List.of(KEY_PREFIX + submission.getKey()),
            String.valueOf(Instant.now(Clock.systemUTC()).toEpochMilli()),
            toEpochMillis(expiration),
            submission.getKey(),
            toEpochMillis(submission.getValue()),
            StringUtils.defaultString(submission.getId()),
            StringUtils.defaultString(submission.getUsername()),
            StringUtils.defaultString(submission.getClientIpAddress()),
            String.valueOf(getFailureRange(submission).toMillis()),
            StringUtils.defaultString(submission.getTenant()),
            StringUtils.defaultString(ThrottledRequestFilter.usernameKey(submission.getUsername())),
            String.valueOf(submission.getFailures()),
            Optional.ofNullable(submission.getFirstFailure()).map(RedisThrottledSubmissionsStore::toEpochMillis).orElse(StringUtils.EMPTY),
            StringUtils.defaultString(submission.getEndpoint()),
            StringUtils.defaultString(submission.getNode()),
            String.valueOf(getLockHistoryRetention().toMillis()),
            String.valueOf(getReservationTimeout().toMillis()));
        if (!Objects.equals(result, 0L)) {
            index(submission);
        }
        if (!Objects.equals(result, LOCK_FIRST)) {
            LOGGER.debug("Throttled submission [{}] is locked already, or its closed lock was renewed", submission.getKey());
            return null;
        }
        LOGGER.debug("Locked throttled submission [{}] until [{}]", submission.getKey(), expiration);
        return Optional.ofNullable(get(submission.getKey())).orElseGet(() -> submission.withExpiration(expiration));
    }

    /**
     * Records expire in Redis on their own once they can no longer throttle anyone, so nothing is released here,
     * and a record another node rewrites is never removed on the strength of its old values.
     */
    @Override
    public long release() {
        LOGGER.trace("Throttled submissions in Redis expire on their own");
        return 0;
    }

    @Override
    public boolean contains(final String key) {
        return get(key) != null;
    }

    @Override
    public @Nullable ThrottledSubmission get(final String key) {
        return toThrottledSubmission(redisTemplate.<String, String>opsForHash().entries(KEY_PREFIX + key));
    }

    /**
     * How many records the store keeps, by listing their keys without reading the records.
     *
     * @return the number of records
     */
    @Override
    public long count() {
        return redisTemplate.count(KEY_PREFIX + '*');
    }

    @Override
    public Stream<ThrottledSubmission> entries() {
        try (val keys = redisTemplate.scan(KEY_PREFIX + '*')) {
            return keys.toList()
                .stream()
                .gather(Gatherers.windowFixed(ENTRIES_BATCH_SIZE))
                .flatMap(batch -> readRecords(batch).stream())
                .map(RedisThrottledSubmissionsStore::toThrottledSubmission)
                .filter(Objects::nonNull);
        }
    }

    /**
     * Read the records under the given keys in one pipelined round trip rather than one round trip each. A key that
     * expired since it was listed reads as an empty record.
     *
     * @param redisKeys the keys
     * @return the fields of each record
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, String>> readRecords(final List<String> redisKeys) {
        val callback = (RedisCallback<Object>) connection -> {
            redisKeys.forEach(redisKey -> connection.hashCommands().hGetAll(redisKey.getBytes(StandardCharsets.UTF_8)));
            return null;
        };
        return redisTemplate.executePipelined(callback)
            .stream()
            .map(fields -> fields instanceof final Map<?, ?> map ? (Map<String, String>) map : Map.<String, String>of())
            .toList();
    }

    @Override
    public void clear() {
        for (val prefix : List.of(KEY_PREFIX, INDEX_PREFIX)) {
            try (val keys = redisTemplate.scan(prefix + '*')) {
                keys.forEach(redisTemplate::delete);
            }
        }
    }

    /**
     * Find the records of a username, or of a client address, through the sorted set that indexes the records of each,
     * rather than by reading every record. The index may still name records that expired since; those are dropped from
     * the index, and records that do not match the other criterion are passed over.
     *
     * @param usernameKey     the username as throttling compares usernames, or null for any
     * @param clientIpAddress the client address, or null for any
     * @return the matching records
     */
    @Override
    public Stream<ThrottledSubmission> find(final @Nullable String usernameKey, final @Nullable String clientIpAddress) {
        if (usernameKey == null && clientIpAddress == null) {
            return entries();
        }
        val indexKey = usernameKey != null ? USERNAME_INDEX_PREFIX + usernameKey : ADDRESS_INDEX_PREFIX + clientIpAddress;
        val members = List.copyOf(Objects.requireNonNullElse(redisTemplate.opsForZSet().rangeByScore(indexKey,
            (double) Instant.now(Clock.systemUTC()).toEpochMilli(), Double.POSITIVE_INFINITY), Set.<String>of()));
        val found = new ArrayList<ThrottledSubmission>();
        val stale = new ArrayList<String>();
        members.stream()
            .gather(Gatherers.windowFixed(ENTRIES_BATCH_SIZE))
            .forEach(batch -> {
                val records = readRecords(batch.stream().map(member -> KEY_PREFIX + member).toList());
                IntStream.range(0, batch.size()).forEach(index -> Optional.ofNullable(toThrottledSubmission(records.get(index)))
                    .ifPresentOrElse(found::add, () -> stale.add(batch.get(index))));
            });
        if (!stale.isEmpty()) {
            redisTemplate.opsForZSet().remove(indexKey, stale.toArray());
        }
        return found.stream()
            .filter(submission -> (usernameKey == null || usernameKey.equals(submission.getUsernameKey()))
                && (clientIpAddress == null || clientIpAddress.equals(submission.getClientIpAddress())));
    }

    /**
     * Remove the records of a username, of a client address, or of both, found through the indexes, and drop them from
     * the indexes.
     *
     * @param usernameKey     the username as throttling compares usernames, or null for any
     * @param clientIpAddress the client address, or null for any
     * @return how many records were removed
     */
    @Override
    public long removeAll(final @Nullable String usernameKey, final @Nullable String clientIpAddress) {
        if (usernameKey == null && clientIpAddress == null) {
            return 0;
        }
        val removed = find(usernameKey, clientIpAddress).toList();
        removed.forEach(submission -> {
            redisTemplate.delete(KEY_PREFIX + submission.getKey());
            unindex(submission.getKey(), submission.getUsernameKey(), submission.getClientIpAddress());
        });
        return removed.size();
    }

    /**
     * Add the submission's key to the sorted sets that index records by username and by client address, scored by the
     * end of the longest time a record written now can live, the longer of the failure range and the lock window and then
     * as long as locks are remembered, drop the members whose records can no longer live, and keep each set for as long,
     * so that a set outlives every record it names and never holds a record that expired however rarely it is read. Plain
     * commands are used rather than a pipeline, which would take a connection of its own on every recorded failure, and
     * rather than the record's script, since the sets live in other cluster slots than the record.
     *
     * @param submission the submission
     */
    private void index(final ThrottledSubmission submission) {
        val lifetime = getRecordLifetime();
        val now = Instant.now(Clock.systemUTC());
        indexKeys(ThrottledRequestFilter.usernameKey(submission.getUsername()), submission.getClientIpAddress())
            .forEach(indexKey -> {
                redisTemplate.opsForZSet().add(indexKey, submission.getKey(), (double) now.plus(lifetime).toEpochMilli());
                redisTemplate.opsForZSet().removeRangeByScore(indexKey, Double.NEGATIVE_INFINITY, (double) (now.toEpochMilli() - 1));
                redisTemplate.expire(indexKey, lifetime);
            });
    }

    /**
     * Drop the record's key from the sorted sets that index records by username and by client address.
     *
     * @param key             the record's key
     * @param usernameKey     the username as throttling compares usernames, if any
     * @param clientIpAddress the client address, if any
     */
    private void unindex(final String key, final @Nullable String usernameKey, final @Nullable String clientIpAddress) {
        indexKeys(usernameKey, clientIpAddress).forEach(indexKey -> redisTemplate.opsForZSet().remove(indexKey, key));
    }

    private static Stream<String> indexKeys(final @Nullable String usernameKey, final @Nullable String clientIpAddress) {
        return Stream.of(
                Optional.ofNullable(StringUtils.trimToNull(usernameKey)).map(key -> USERNAME_INDEX_PREFIX + key),
                Optional.ofNullable(StringUtils.trimToNull(clientIpAddress)).map(address -> ADDRESS_INDEX_PREFIX + address))
            .flatMap(Optional::stream);
    }


    private static @Nullable ThrottledSubmission toThrottledSubmission(final Map<String, String> fields) {
        if (fields.isEmpty() || StringUtils.isBlank(fields.get(FIELD_VALUE))) {
            return null;
        }
        return ThrottledSubmission.builder()
            .id(StringUtils.defaultIfEmpty(fields.get(FIELD_SUBMISSION_ID), null))
            .key(fields.get(FIELD_KEY))
            .username(StringUtils.defaultIfEmpty(fields.get(FIELD_USERNAME), null))
            .clientIpAddress(StringUtils.defaultIfEmpty(fields.get(FIELD_CLIENT_IP_ADDRESS), null))
            .tenant(StringUtils.defaultIfEmpty(fields.get(FIELD_TENANT), null))
            .usernameKey(StringUtils.defaultIfEmpty(fields.get(FIELD_USERNAME_KEY), null))
            .attemptedUsername(StringUtils.defaultIfEmpty(fields.get(FIELD_ATTEMPTED_USERNAME), null))
            .failures(NumberUtils.toInt(fields.get(FIELD_FAILURES)))
            .firstFailure(StringUtils.isNotBlank(fields.get(FIELD_FIRST_FAILURE)) ? toDateTime(fields.get(FIELD_FIRST_FAILURE)) : null)
            .locks(NumberUtils.toInt(fields.get(FIELD_LOCKS)))
            .pending(NumberUtils.toInt(fields.get(FIELD_PENDING)))
            .previousPending(NumberUtils.toInt(fields.get(FIELD_PREVIOUS_PENDING)))
            .reservationBucket(StringUtils.isNotBlank(fields.get(FIELD_RESERVATION_BUCKET)) ? toDateTime(fields.get(FIELD_RESERVATION_BUCKET)) : null)
            .endpoint(StringUtils.defaultIfEmpty(fields.get(FIELD_ENDPOINT), null))
            .node(StringUtils.defaultIfEmpty(fields.get(FIELD_NODE), null))
            .value(toDateTime(fields.get(FIELD_VALUE)))
            .expiration(StringUtils.isNotBlank(fields.get(FIELD_EXPIRATION)) ? toDateTime(fields.get(FIELD_EXPIRATION)) : null)
            .build();
    }

    private static String toEpochMillis(final ZonedDateTime dateTime) {
        return String.valueOf(dateTime.toInstant().toEpochMilli());
    }

    private static ZonedDateTime toDateTime(final String epochMillis) {
        return Instant.ofEpochMilli(Long.parseLong(epochMillis)).atZone(ZoneOffset.UTC);
    }

    @Override
    public boolean isExpiringOnItsOwn() {
        return true;
    }
}
