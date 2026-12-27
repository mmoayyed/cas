package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.mongo.MongoDbConnectionFactory;
import org.apereo.cas.throttle.AbstractThrottledSubmissionsStore;
import org.apereo.cas.throttle.ThrottledRequestFilter;
import org.apereo.cas.util.DigestUtils;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.aggregation.AggregationOperation;
import org.springframework.data.mongodb.core.aggregation.AggregationUpdate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

/**
 * This is {@link MongoDbThrottledSubmissionsStore}, which keeps throttled submissions in a MongoDb collection, so that
 * every CAS node sees the same failures and locks. Each record carries the time after which it can no longer throttle
 * anyone, which MongoDb uses to remove it on its own. Failures and locks are recorded with single-document updates that
 * read and write the record in one step, so that neither undoes the other when two nodes write the same key at once.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
public class MongoDbThrottledSubmissionsStore extends AbstractThrottledSubmissionsStore<ThrottledSubmission> {
    private static final String FIELD_ID = "_id";

    private static final String FIELD_KEY = "key";

    private static final String FIELD_SUBMISSION_ID = "submissionId";

    private static final String FIELD_USERNAME = "username";

    private static final String FIELD_CLIENT_IP_ADDRESS = "clientIpAddress";

    private static final String FIELD_VALUE = "value";

    private static final String FIELD_EXPIRATION = "expiration";

    private static final String FIELD_EXPIRE_AT = "expireAt";

    private static final String FIELD_TENANT = "tenant";

    private static final String FIELD_USERNAME_KEY = "usernameKey";

    private static final String FIELD_ATTEMPTED_USERNAME = "attemptedUsername";

    private static final String FIELD_FAILURES = "failures";

    private static final String FIELD_FIRST_FAILURE = "firstFailure";

    private static final String FIELD_LOCKS = "locks";

    private static final String FIELD_ENDPOINT = "endpoint";

    private static final String FIELD_NODE = "node";

    private static final String FIELD_PENDING = "pending";

    private static final String FIELD_PREVIOUS_PENDING = "previousPending";

    private static final String FIELD_RESERVATION_BUCKET = "reservationBucket";

    private final MongoOperations mongoTemplate;

    private final String collectionName;

    public MongoDbThrottledSubmissionsStore(final CasConfigurationProperties casProperties,
                                            final MongoOperations mongoTemplate,
                                            final String collectionName) {
        super(casProperties);
        this.mongoTemplate = mongoTemplate;
        this.collectionName = collectionName;
    }

    /**
     * Create the collection, dropping it first if asked to, and the index on the time after which a record can no
     * longer throttle anyone, which MongoDb uses to remove the record. Dropping destroys every failure and lock,
     * so this runs once per application context, never when the store is rebuilt on a configuration refresh.
     *
     * @param mongoTemplate  the mongo template
     * @param collectionName the collection name
     * @param dropCollection whether to drop the collection first
     */
    public static void createCollection(final MongoOperations mongoTemplate, final String collectionName,
                                        final boolean dropCollection) {
        MongoDbConnectionFactory.createCollection(mongoTemplate, collectionName, dropCollection);
        val expireAtIndex = new Index().on(FIELD_EXPIRE_AT, Sort.Direction.ASC).expire(0);
        val usernameIndex = new Index().on(FIELD_USERNAME_KEY, Sort.Direction.ASC);
        val addressIndex = new Index().on(FIELD_CLIENT_IP_ADDRESS, Sort.Direction.ASC);
        MongoDbConnectionFactory.createOrUpdateIndexes(mongoTemplate, mongoTemplate.getCollection(collectionName),
            List.of(expireAtIndex, usernameIndex, addressIndex));
    }

    @Override
    public void removeIf(final Predicate<ThrottledSubmission> condition) {
        entries().filter(condition).map(ThrottledSubmission::getKey).forEach(this::remove);
    }

    @Override
    public void remove(final String key) {
        mongoTemplate.remove(Query.query(Criteria.where(FIELD_ID).is(DigestUtils.sha256(key))), collectionName);
    }

    @Override
    public void put(final ThrottledSubmission submission) {
        mongoTemplate.save(toDocument(submission), collectionName);
        LOGGER.debug("Stored throttled submission [{}]", submission.getKey());
    }

    /**
     * Record the failure with one update of the key's record, inserting it when the key has none, which counts it with
     * the failures of the record's window, or opens a new window once the record's has passed, keeps a lock still open
     * for the key and expires the record at the later of the lock and the failure range, or, for a key that was locked,
     * once its locks are no longer remembered, and not before its attempts in progress stop counting. The attempts in
     * progress move on to the bucket of the failure's time, and the failure of a reserved attempt counts one pending
     * attempt fewer, taken from the bucket it was reserved in.
     *
     * @param submission the failure, without a lock
     * @param reservedAt when the attempt was reserved, or null when it was not
     */
    @Override
    public void recordFailure(final ThrottledSubmission submission, final @Nullable ZonedDateTime reservedAt) {
        val now = Date.from(Instant.now(Clock.systemUTC()));
        val failedAt = Date.from(submission.getValue().toInstant());
        val openLock = new Document("$cond", Arrays.asList(
            new Document("$gte", List.of('$' + FIELD_EXPIRATION, now)), '$' + FIELD_EXPIRATION, null));
        val windowStart = windowStart();
        val windowOpen = windowOpen(submission, failedAt);
        val atBucket = bucketOf(failedAt.toInstant());
        val reservedBucket = Optional.ofNullable(reservedAt).map(reserved -> bucketOf(reserved.toInstant())).orElse(null);
        val pending = settled(rolledPending(atBucket), rolledPrevious(atBucket), rolledBucketIndex(atBucket), reservedBucket, false);
        val previous = settled(rolledPending(atBucket), rolledPrevious(atBucket), rolledBucketIndex(atBucket), reservedBucket, true);
        val bucket = rolledBucket(atBucket);
        val fields = new Document(FIELD_KEY, literal(submission.getKey()))
            .append(FIELD_SUBMISSION_ID, literal(submission.getId()))
            .append(FIELD_USERNAME, literal(submission.getUsername()))
            .append(FIELD_CLIENT_IP_ADDRESS, literal(submission.getClientIpAddress()))
            .append(FIELD_TENANT, literal(submission.getTenant()))
            .append(FIELD_USERNAME_KEY, literal(ThrottledRequestFilter.usernameKey(submission.getUsername())))
            .append(FIELD_ATTEMPTED_USERNAME, literal(submission.getAttemptedUsername()))
            .append(FIELD_ENDPOINT, literal(submission.getEndpoint()))
            .append(FIELD_NODE, literal(submission.getNode()))
            .append(FIELD_FAILURES, new Document("$cond", Arrays.asList(windowOpen,
                new Document("$add", List.of(new Document("$ifNull", Arrays.asList('$' + FIELD_FAILURES, 0)), 1)), 1)))
            .append(FIELD_PENDING, pending)
            .append(FIELD_PREVIOUS_PENDING, previous)
            .append(FIELD_RESERVATION_BUCKET, bucket)
            .append(FIELD_FIRST_FAILURE, new Document("$cond", Arrays.asList(windowOpen, windowStart, failedAt)))
            .append(FIELD_LOCKS, new Document("$ifNull", Arrays.asList('$' + FIELD_LOCKS, 0)))
            .append(FIELD_VALUE, failedAt)
            .append(FIELD_EXPIRATION, openLock)
            .append(FIELD_EXPIRE_AT, new Document("$max", Arrays.asList(expireAt(submission, openLock), pendingEnd(pending, bucket))));
        mongoTemplate.upsert(byKey(submission.getKey()), pipeline(fields), collectionName);
        LOGGER.debug("Recorded throttled submission failure [{}]", submission.getKey());
    }

    /**
     * Reserve the attempt with one update of the key's record, which counts one more pending attempt, starting afresh when
     * its window of failures has closed, only while the failures of its open window and its pending attempts together do
     * not already reach the threshold, and otherwise leaves the record as it was; a key without a record gets one.
     * The attempts in progress move on to the bucket of the attempt's time first, which drops those that no longer count,
     * and the record is kept at least as long as they count. Since
     * an upsert cannot be conditioned on the record's own fields, the condition is part of the update, and the record as
     * it was before the update tells whether the attempt was counted. A record inserted by another node at the same time
     * makes the insert fail, so the update is tried once more.
     *
     * @param submission the attempt
     * @param threshold  the most attempts a window may count
     * @return true if the attempt was counted
     */
    @Override
    public boolean reserve(final ThrottledSubmission submission, final int threshold) {
        val reservedAt = Date.from(submission.getValue().toInstant());
        val windowOpen = windowOpen(submission, reservedAt);
        val atBucket = bucketOf(reservedAt.toInstant());
        val pending = rolledPending(atBucket);
        val newPending = new Document("$cond", Arrays.asList(hasBucket(), new Document("$add", List.of(pending, 1)), 1));
        val newPrevious = new Document("$cond", Arrays.asList(new Document("$and", List.of(hasBucket(),
                new Document("$lt", List.of(elapsed(atBucket), 0)))),
            new Document("$add", List.of(rolledPrevious(atBucket), 1)), rolledPrevious(atBucket)));
        val newBucket = new Document("$cond", Arrays.asList(hasBucket(), rolledBucket(atBucket), bucketStart(atBucket)));
        val counted = new Document("$add", List.of(
            new Document("$cond", Arrays.asList(windowOpen, new Document("$ifNull", Arrays.asList('$' + FIELD_FAILURES, 0)), 0)), pending));
        val full = new Document("$and", List.of(
            new Document("$gt", Arrays.asList('$' + FIELD_KEY, null)),
            new Document("$gte", List.of(counted, threshold))));
        val openLock = new Document("$cond", Arrays.asList(
            new Document("$gte", List.of('$' + FIELD_EXPIRATION, Date.from(Instant.now(Clock.systemUTC())))), '$' + FIELD_EXPIRATION, null));
        val reserved = new Document(FIELD_KEY, kept(FIELD_KEY, submission.getKey()))
            .append(FIELD_SUBMISSION_ID, kept(FIELD_SUBMISSION_ID, submission.getId()))
            .append(FIELD_USERNAME, kept(FIELD_USERNAME, submission.getUsername()))
            .append(FIELD_CLIENT_IP_ADDRESS, kept(FIELD_CLIENT_IP_ADDRESS, submission.getClientIpAddress()))
            .append(FIELD_TENANT, kept(FIELD_TENANT, submission.getTenant()))
            .append(FIELD_USERNAME_KEY, kept(FIELD_USERNAME_KEY, ThrottledRequestFilter.usernameKey(submission.getUsername())))
            .append(FIELD_ENDPOINT, kept(FIELD_ENDPOINT, submission.getEndpoint()))
            .append(FIELD_NODE, kept(FIELD_NODE, submission.getNode()))
            .append(FIELD_FAILURES, new Document("$cond", Arrays.asList(windowOpen, new Document("$ifNull", Arrays.asList('$' + FIELD_FAILURES, 0)), 0)))
            .append(FIELD_FIRST_FAILURE, new Document("$cond", Arrays.asList(windowOpen, '$' + FIELD_FIRST_FAILURE, null)))
            .append(FIELD_PENDING, newPending)
            .append(FIELD_PREVIOUS_PENDING, newPrevious)
            .append(FIELD_RESERVATION_BUCKET, newBucket)
            .append(FIELD_LOCKS, new Document("$ifNull", Arrays.asList('$' + FIELD_LOCKS, 0)))
            .append(FIELD_VALUE, new Document("$cond", Arrays.asList(windowOpen, '$' + FIELD_VALUE, reservedAt)))
            .append(FIELD_EXPIRE_AT, new Document("$max", Arrays.asList(
                new Document("$cond", Arrays.asList(windowOpen, '$' + FIELD_EXPIRE_AT, expireAt(submission, openLock))),
                pendingEnd(newPending, newBucket))));
        val fields = new Document();
        reserved.forEach((field, value) -> fields.append(field, new Document("$cond", Arrays.asList(full, '$' + field, value))));
        for (var attempt = 0; attempt < 2; attempt++) {
            try {
                val previous = mongoTemplate.findAndModify(byKey(submission.getKey()), pipeline(fields),
                    FindAndModifyOptions.options().upsert(true).returnNew(false), Document.class, collectionName);
                return previous == null || !isFull(previous, submission, reservedAt, threshold);
            } catch (final DuplicateKeyException e) {
                LOGGER.debug("Throttled submission [{}] was stored concurrently", submission.getKey(), e);
            }
        }
        return false;
    }

    /**
     * Whether the record, as it was before a reservation, already counted as many attempts as the threshold, as the
     * update of the reservation decided it: the failures of its window, if that window was still open when the attempt
     * was made, and its attempts in progress that still count then.
     *
     * @param record     the record before the reservation
     * @param submission the attempt
     * @param at         when the attempt was made
     * @param threshold  the most attempts a window may count
     * @return true if the attempt was not counted
     */
    private boolean isFull(final Document record, final ThrottledSubmission submission, final Date at, final int threshold) {
        val windowStart = Optional.ofNullable(record.getDate(FIELD_FIRST_FAILURE)).orElseGet(() -> record.getDate(FIELD_VALUE));
        val windowOpen = windowStart != null && windowStart.getTime() + getFailureRange(submission).toMillis() > at.getTime();
        val failures = windowOpen ? Optional.ofNullable(record.get(FIELD_FAILURES, Number.class)).map(Number::longValue).orElse(0L) : 0L;
        val inProgress = ThrottledSubmission.builder()
            .pending(intOf(record, FIELD_PENDING))
            .previousPending(intOf(record, FIELD_PREVIOUS_PENDING))
            .reservationBucket(toDateTime(record.getDate(FIELD_RESERVATION_BUCKET)))
            .build();
        val pending = ThrottledSubmissionsStore.getPending(inProgress, at.toInstant(), getReservationTimeout());
        return record.containsKey(FIELD_KEY) && failures + pending >= threshold;
    }

    /**
     * Give the attempt's count back with one update, which takes it from the bucket it was reserved in, if that bucket
     * still counts, and remove the record when the update left it with no failures and no attempts in progress that still
     * count, never locked and not locked now, with a delete that matches only while the record holds what the update
     * left, so that an attempt another node reserved or failed in between is never removed.
     *
     * @param submission the attempt
     */
    @Override
    public void giveBack(final ThrottledSubmission submission) {
        val id = DigestUtils.sha256(submission.getKey());
        val reservedBucket = bucketOf(submission.getValue().toInstant());
        val storedBucket = new Document("$cond", Arrays.asList(hasBucket(), bucketIndex('$' + FIELD_RESERVATION_BUCKET), null));
        val fields = new Document(FIELD_PENDING, settled(pendingField(), previousField(), storedBucket, reservedBucket, false))
            .append(FIELD_PREVIOUS_PENDING, settled(pendingField(), previousField(), storedBucket, reservedBucket, true));
        val updated = mongoTemplate.findAndModify(Query.query(Criteria.where(FIELD_ID).is(id)), pipeline(fields),
            FindAndModifyOptions.options().returnNew(true), Document.class, collectionName);
        if (updated == null) {
            return;
        }
        val remaining = toThrottledSubmission(updated);
        val now = Instant.now(Clock.systemUTC());
        if (ThrottledSubmissionsStore.getPending(remaining, now, getReservationTimeout()) == 0 && remaining.getFailures() == 0
            && remaining.getLocks() == 0 && !remaining.isStillInExpirationWindow()) {
            mongoTemplate.remove(Query.query(new Criteria().andOperator(
                Criteria.where(FIELD_ID).is(id),
                Criteria.where(FIELD_PENDING).is(updated.get(FIELD_PENDING)),
                Criteria.where(FIELD_PREVIOUS_PENDING).is(updated.get(FIELD_PREVIOUS_PENDING)),
                Criteria.where(FIELD_RESERVATION_BUCKET).is(updated.get(FIELD_RESERVATION_BUCKET)),
                new Criteria().orOperator(Criteria.where(FIELD_FAILURES).lte(0), Criteria.where(FIELD_FAILURES).is(null)),
                Criteria.where(FIELD_LOCKS).in(0, null),
                new Criteria().orOperator(Criteria.where(FIELD_EXPIRATION).is(null),
                    Criteria.where(FIELD_EXPIRATION).lt(Date.from(now))))), collectionName);
        }
    }

    /**
     * The bucket of attempts in progress that a time falls in.
     */
    private long bucketOf(final Instant at) {
        return ThrottledSubmissionsStore.getReservationBucket(at, getReservationTimeout());
    }

    /**
     * When a bucket of attempts in progress starts.
     */
    private Date bucketStart(final long bucket) {
        return Date.from(ThrottledSubmissionsStore.getReservationBucketStart(bucket, getReservationTimeout()).toInstant());
    }

    /**
     * The bucket of attempts in progress that a time of the record falls in, as an expression of the update.
     */
    private Document bucketIndex(final Object date) {
        return new Document("$floor", new Document("$divide", List.of(new Document("$toLong", date), getReservationTimeout().toMillis())));
    }

    /**
     * Whether the record tells when its current bucket of attempts in progress started.
     */
    private static Document hasBucket() {
        return new Document("$ne", Arrays.asList(new Document("$ifNull", Arrays.asList('$' + FIELD_RESERVATION_BUCKET, null)), null));
    }

    private static Document pendingField() {
        return new Document("$ifNull", Arrays.asList('$' + FIELD_PENDING, 0));
    }

    private static Document previousField() {
        return new Document("$ifNull", Arrays.asList('$' + FIELD_PREVIOUS_PENDING, 0));
    }

    /**
     * How many buckets passed from the record's current bucket to the given one.
     */
    private Document elapsed(final long atBucket) {
        return new Document("$subtract", List.of(atBucket, bucketIndex('$' + FIELD_RESERVATION_BUCKET)));
    }

    /**
     * The record's attempts in progress, or the part of them counted in the bucket before, moved on to the given
     * bucket, as {@link ThrottledSubmissionsStore#reserved} moves them: kept in the record's current bucket or a later
     * one, those of the current bucket counted in the bucket before when the given bucket follows it, and none later
     * still or when the record tells no bucket.
     */
    private Document rolled(final long atBucket, final Document field) {
        val carried = new Document("$max", List.of(0, new Document("$subtract", List.of(pendingField(), previousField()))));
        return new Document("$cond", Arrays.asList(hasBucket(),
            new Document("$cond", Arrays.asList(new Document("$lte", List.of(elapsed(atBucket), 0)), field,
                new Document("$cond", Arrays.asList(new Document("$eq", List.of(elapsed(atBucket), 1)), carried, 0)))), 0));
    }

    private Document rolledPending(final long atBucket) {
        return rolled(atBucket, pendingField());
    }

    private Document rolledPrevious(final long atBucket) {
        return rolled(atBucket, previousField());
    }

    /**
     * The start of the record's current bucket of attempts in progress, moved on to the given bucket, or nothing when
     * the record tells none.
     */
    private Document rolledBucket(final long atBucket) {
        return new Document("$cond", Arrays.asList(hasBucket(),
            new Document("$cond", Arrays.asList(new Document("$lte", List.of(elapsed(atBucket), 0)),
                '$' + FIELD_RESERVATION_BUCKET, bucketStart(atBucket))), null));
    }

    /**
     * The index of the record's current bucket of attempts in progress, moved on to the given bucket, or nothing when the
     * record tells none.
     */
    private Document rolledBucketIndex(final long atBucket) {
        return new Document("$cond", Arrays.asList(hasBucket(),
            new Document("$cond", Arrays.asList(new Document("$lte", List.of(elapsed(atBucket), 0)),
                bucketIndex('$' + FIELD_RESERVATION_BUCKET), atBucket)), null));
    }

    /**
     * The attempts in progress, or the part of them counted in the bucket before, once a settled attempt is taken from
     * the bucket it was reserved in, as {@link ThrottledSubmissionsStore#givenBack} takes it: from the current bucket
     * while that counts more attempts than the bucket before, from the bucket before while it counts any, and from
     * neither when the attempt was not reserved or its bucket no longer counts.
     */
    private static Object settled(final Document pending, final Document previous, final Document bucket,
                                  final @Nullable Long reservedBucket, final boolean previousPart) {
        if (reservedBucket == null) {
            return previousPart ? previous : pending;
        }
        val since = new Document("$subtract", Arrays.asList(bucket, reservedBucket));
        val takeCurrent = new Document("$and", List.of(new Document("$ne", Arrays.asList(bucket, null)),
            new Document("$lte", List.of(since, 0)), new Document("$gt", List.of(pending, previous))));
        val takePrevious = new Document("$and", List.of(new Document("$ne", Arrays.asList(bucket, null)),
            new Document("$eq", List.of(since, 1)), new Document("$gt", List.of(previous, 0))));
        if (previousPart) {
            return new Document("$cond", Arrays.asList(takePrevious, new Document("$subtract", List.of(previous, 1)), previous));
        }
        return new Document("$cond", Arrays.asList(new Document("$or", List.of(takeCurrent, takePrevious)),
            new Document("$subtract", List.of(pending, 1)), pending));
    }

    /**
     * Until when the record must be kept for its attempts in progress, as an expression of the update: the end of the
     * bucket after its current one while it counts any attempt in progress, and nothing otherwise.
     */
    private Document pendingEnd(final Object pending, final Object bucket) {
        return new Document("$cond", Arrays.asList(new Document("$gt", List.of(pending, 0)),
            new Document("$add", Arrays.asList(bucket, getReservationTimeout().multipliedBy(2).toMillis())), null));
    }

    private static int intOf(final Document document, final String field) {
        return Optional.ofNullable(document.get(field, Number.class)).map(Number::intValue).orElse(0);
    }

    private static @Nullable ZonedDateTime toDateTime(final @Nullable Date date) {
        return date == null ? null : date.toInstant().atZone(ZoneOffset.UTC);
    }

    private static Document windowStart() {
        return new Document("$ifNull", Arrays.asList('$' + FIELD_FIRST_FAILURE, '$' + FIELD_VALUE));
    }

    private Document windowOpen(final ThrottledSubmission submission, final Date at) {
        return new Document("$gt", Arrays.asList(
            new Document("$add", List.of(windowStart(), getFailureRange(submission).toMillis())), at));
    }

    private Document expireAt(final ThrottledSubmission submission, final Document openLock) {
        return new Document("$max", Arrays.asList(Date.from(getExpirationInstant(submission)), openLock,
            new Document("$cond", Arrays.asList(new Document("$gt", List.of(new Document("$ifNull", Arrays.asList('$' + FIELD_LOCKS, 0)), 0)),
                new Document("$max", Arrays.asList(Date.from(submission.getValue().toInstant().plus(getLockHistoryRetention())),
                    new Document("$add", Arrays.asList(openLock, getLockHistoryRetention().toMillis())))), null))));
    }

    private static Document kept(final String field, final @Nullable Object value) {
        return new Document("$ifNull", Arrays.asList('$' + field, literal(value)));
    }

    /**
     * Lock the key with one conditional update of its record, unless a lock is still open for it, and expire the record
     * at the latest of the end of the time its locks are remembered after the lock, the failure range after its last
     * failure and the end of the time its attempts in progress count. A key with no record gets the given submission,
     * locked.
     *
     * @param submission the submission whose key to lock
     * @param expiration the end of the lock
     * @return the locked record when this call turned the key's failures into a throttle, or null otherwise
     */
    @Override
    public @Nullable ThrottledSubmission lock(final ThrottledSubmission submission, final ZonedDateTime expiration) {
        val unlocked = lockUnlockedRecord(submission.getKey(), expiration);
        if (unlocked != null) {
            return firstLock(submission, unlocked, expiration);
        }
        val lockedSubmission = ThrottledSubmissionsStore.lockedUntil(submission, null, expiration);
        if (lockedSubmission == null) {
            return null;
        }
        try {
            mongoTemplate.insert(toDocument(lockedSubmission), collectionName);
            return firstLock(submission, null, expiration);
        } catch (final DuplicateKeyException e) {
            LOGGER.debug("Throttled submission [{}] is stored already; locking it if it is not locked", submission.getKey(), e);
            return Optional.ofNullable(lockUnlockedRecord(submission.getKey(), expiration))
                .map(record -> firstLock(submission, record, expiration))
                .orElse(null);
        }
    }

    private static @Nullable ThrottledSubmission firstLock(final ThrottledSubmission submission,
                                                           final @Nullable ThrottledSubmission previous,
                                                           final ZonedDateTime expiration) {
        val locked = ThrottledSubmissionsStore.lockedUntil(submission, previous, expiration);
        return locked != null && ThrottledSubmissionsStore.isFirstLock(submission, previous) ? locked : null;
    }

    @Override
    public boolean contains(final String key) {
        return get(key) != null;
    }

    @Override
    public @Nullable ThrottledSubmission get(final String key) {
        return Optional.ofNullable(mongoTemplate.findById(DigestUtils.sha256(key), Document.class, collectionName))
            .map(MongoDbThrottledSubmissionsStore::toThrottledSubmission)
            .orElse(null);
    }

    @Override
    public Stream<ThrottledSubmission> entries() {
        return mongoTemplate.findAll(Document.class, collectionName)
            .stream()
            .map(MongoDbThrottledSubmissionsStore::toThrottledSubmission);
    }

    @Override
    public Stream<ThrottledSubmission> entries(final long limit) {
        if (limit <= 0) {
            return Stream.empty();
        }
        return mongoTemplate.find(new Query().limit((int) Math.min(limit, Integer.MAX_VALUE)), Document.class, collectionName)
            .stream()
            .map(MongoDbThrottledSubmissionsStore::toThrottledSubmission);
    }

    /**
     * Release the records that no longer throttle anyone with a single delete, so that a failure or a lock that another
     * node writes in the meantime is judged on its new values rather than removed on the strength of old ones.
     * A record is released once its lock window, if any, has closed and its last failure is older than the failure
     * range, so that the window of its failures has closed too, and, for a key that was locked, once its lock and its
     * last failure are older than the time its locks are remembered, and, for a key with attempts in progress, once its
     * current bucket of them started at least twice the reservation timeout ago. Records that count a username from every client
     * address, whose keys start with the account prefix, are told apart by comparing keys rather than by a pattern: their
     * keys sort from the prefix up to, but not including, the prefix with its last character raised by one.
     */
    @Override
    public long release() {
        val now = Instant.now(Clock.systemUTC());
        val cutOff = now.minus(getFailureRange());
        val accountCutOff = now.minus(getFailureRange(ThrottledSubmission.builder().key(ThrottledSubmission.ACCOUNT_KEY_PREFIX).build()));
        val prefix = ThrottledSubmission.ACCOUNT_KEY_PREFIX;
        val pastPrefix = prefix.substring(0, prefix.length() - 1) + (char) (prefix.charAt(prefix.length() - 1) + 1);
        val forgotten = Date.from(now.minus(getLockHistoryRetention()));
        val settled = Date.from(now.minus(getReservationTimeout().multipliedBy(2)));
        val criteria = new Criteria().andOperator(
            new Criteria().orOperator(Criteria.where(FIELD_PENDING).lte(0), Criteria.where(FIELD_PENDING).is(null),
                Criteria.where(FIELD_RESERVATION_BUCKET).is(null), Criteria.where(FIELD_RESERVATION_BUCKET).lte(settled)),
            new Criteria().orOperator(Criteria.where(FIELD_EXPIRATION).is(null), Criteria.where(FIELD_EXPIRATION).lt(Date.from(now))),
            new Criteria().orOperator(
                new Criteria().andOperator(
                    new Criteria().orOperator(Criteria.where(FIELD_KEY).lt(prefix), Criteria.where(FIELD_KEY).gte(pastPrefix)),
                    Criteria.where(FIELD_VALUE).lt(Date.from(cutOff))),
                new Criteria().andOperator(Criteria.where(FIELD_KEY).gte(prefix).lt(pastPrefix), Criteria.where(FIELD_VALUE).lt(Date.from(accountCutOff)))),
            new Criteria().orOperator(
                Criteria.where(FIELD_LOCKS).in(0, null),
                new Criteria().andOperator(Criteria.where(FIELD_VALUE).lt(forgotten),
                    new Criteria().orOperator(Criteria.where(FIELD_EXPIRATION).is(null), Criteria.where(FIELD_EXPIRATION).lt(forgotten)))));
        val result = mongoTemplate.remove(Query.query(criteria), collectionName);
        LOGGER.debug("Released [{}] throttled submission(s)", result.getDeletedCount());
        return result.getDeletedCount();
    }

    @Override
    public long count() {
        return mongoTemplate.count(new Query(), collectionName);
    }

    @Override
    public long countLocked() {
        return mongoTemplate.count(Query.query(Criteria.where(FIELD_EXPIRATION).gt(Date.from(Instant.now(Clock.systemUTC())))), collectionName);
    }

    @Override
    public void clear() {
        mongoTemplate.remove(new Query(), collectionName);
    }

    /**
     * Find the records of a username, of a client address, or of both with a query that the indexes on those fields
     * answer, rather than by reading every record.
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
        return mongoTemplate.find(byCriteria(usernameKey, clientIpAddress), Document.class, collectionName)
            .stream()
            .map(MongoDbThrottledSubmissionsStore::toThrottledSubmission);
    }

    /**
     * Remove the records of a username, of a client address, or of both with a single delete.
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
        return mongoTemplate.remove(byCriteria(usernameKey, clientIpAddress), collectionName).getDeletedCount();
    }

    private static Query byCriteria(final @Nullable String usernameKey, final @Nullable String clientIpAddress) {
        val criteria = new ArrayList<Criteria>();
        if (usernameKey != null) {
            criteria.add(Criteria.where(FIELD_USERNAME_KEY).is(usernameKey));
        }
        if (clientIpAddress != null) {
            criteria.add(Criteria.where(FIELD_CLIENT_IP_ADDRESS).is(clientIpAddress));
        }
        return Query.query(new Criteria().andOperator(criteria));
    }


    /**
     * Lock the key's record unless a lock is still open for it, and return the record as it was before.
     */
    private @Nullable ThrottledSubmission lockUnlockedRecord(final String key, final ZonedDateTime expiration) {
        val until = Date.from(expiration.toInstant());
        val unlocked = new Criteria().orOperator(
            Criteria.where(FIELD_EXPIRATION).is(null),
            Criteria.where(FIELD_EXPIRATION).lt(Date.from(Instant.now(Clock.systemUTC()))));
        val query = Query.query(new Criteria().andOperator(Criteria.where(FIELD_ID).is(DigestUtils.sha256(key)), unlocked));
        val firstLock = new Document("$cond", Arrays.asList(
            new Document("$eq", Arrays.asList(new Document("$ifNull", Arrays.asList('$' + FIELD_EXPIRATION, null)), null)), 1, 0));
        val fields = new Document(FIELD_EXPIRATION, until)
            .append(FIELD_LOCKS, new Document("$add", List.of(new Document("$ifNull", Arrays.asList('$' + FIELD_LOCKS, 0)), firstLock)))
            .append(FIELD_EXPIRE_AT, new Document("$max", List.of(Date.from(expiration.toInstant().plus(getLockHistoryRetention())),
                new Document("$add", List.of('$' + FIELD_VALUE, getFailureRange(ThrottledSubmission.builder().key(key).build()).toMillis())),
                pendingEnd(pendingField(), '$' + FIELD_RESERVATION_BUCKET))));
        val previous = mongoTemplate.findAndModify(query, pipeline(fields),
            FindAndModifyOptions.options().returnNew(false), Document.class, collectionName);
        return Optional.ofNullable(previous).map(MongoDbThrottledSubmissionsStore::toThrottledSubmission).orElse(null);
    }

    private Document toDocument(final ThrottledSubmission submission) {
        return new Document(FIELD_ID, DigestUtils.sha256(submission.getKey()))
            .append(FIELD_KEY, submission.getKey())
            .append(FIELD_SUBMISSION_ID, submission.getId())
            .append(FIELD_USERNAME, submission.getUsername())
            .append(FIELD_CLIENT_IP_ADDRESS, submission.getClientIpAddress())
            .append(FIELD_TENANT, submission.getTenant())
            .append(FIELD_USERNAME_KEY, ThrottledRequestFilter.usernameKey(submission.getUsername()))
            .append(FIELD_ATTEMPTED_USERNAME, submission.getAttemptedUsername())
            .append(FIELD_FAILURES, submission.getFailures())
            .append(FIELD_FIRST_FAILURE, Optional.ofNullable(submission.getFirstFailure()).map(ZonedDateTime::toInstant).map(Date::from).orElse(null))
            .append(FIELD_LOCKS, submission.getLocks())
            .append(FIELD_PENDING, submission.getPending())
            .append(FIELD_PREVIOUS_PENDING, submission.getPreviousPending())
            .append(FIELD_RESERVATION_BUCKET, Optional.ofNullable(submission.getReservationBucket())
                .map(ZonedDateTime::toInstant).map(Date::from).orElse(null))
            .append(FIELD_ENDPOINT, submission.getEndpoint())
            .append(FIELD_NODE, submission.getNode())
            .append(FIELD_VALUE, Date.from(submission.getValue().toInstant()))
            .append(FIELD_EXPIRATION, Optional.ofNullable(submission.getExpiration()).map(ZonedDateTime::toInstant).map(Date::from).orElse(null))
            .append(FIELD_EXPIRE_AT, Date.from(getExpirationInstant(submission)));
    }

    private static Query byKey(final String key) {
        return Query.query(Criteria.where(FIELD_ID).is(DigestUtils.sha256(key)));
    }

    private static AggregationUpdate pipeline(final Document fields) {
        return AggregationUpdate.from(List.<AggregationOperation>of(_ -> new Document("$set", fields)));
    }

    private static Document literal(final @Nullable Object value) {
        return new Document("$literal", value);
    }

    private static ThrottledSubmission toThrottledSubmission(final Document document) {
        return ThrottledSubmission.builder()
            .id(document.getString(FIELD_SUBMISSION_ID))
            .key(document.getString(FIELD_KEY))
            .username(document.getString(FIELD_USERNAME))
            .clientIpAddress(document.getString(FIELD_CLIENT_IP_ADDRESS))
            .tenant(document.getString(FIELD_TENANT))
            .usernameKey(document.getString(FIELD_USERNAME_KEY))
            .attemptedUsername(document.getString(FIELD_ATTEMPTED_USERNAME))
            .failures(document.getInteger(FIELD_FAILURES, 0))
            .firstFailure(Optional.ofNullable(document.getDate(FIELD_FIRST_FAILURE)).map(date -> date.toInstant().atZone(ZoneOffset.UTC)).orElse(null))
            .locks(document.getInteger(FIELD_LOCKS, 0))
            .pending(intOf(document, FIELD_PENDING))
            .previousPending(intOf(document, FIELD_PREVIOUS_PENDING))
            .reservationBucket(toDateTime(document.getDate(FIELD_RESERVATION_BUCKET)))
            .endpoint(document.getString(FIELD_ENDPOINT))
            .node(document.getString(FIELD_NODE))
            .value(document.getDate(FIELD_VALUE).toInstant().atZone(ZoneOffset.UTC))
            .expiration(Optional.ofNullable(document.getDate(FIELD_EXPIRATION)).map(date -> date.toInstant().atZone(ZoneOffset.UTC)).orElse(null))
            .build();
    }

    @Override
    public boolean isExpiringOnItsOwn() {
        return true;
    }
}
