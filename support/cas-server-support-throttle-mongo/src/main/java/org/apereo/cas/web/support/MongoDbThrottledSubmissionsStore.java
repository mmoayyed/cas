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
import org.springframework.data.mongodb.core.query.BasicQuery;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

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

    private static final String FIELD_FAILURES = "failures";

    private static final String FIELD_FIRST_FAILURE = "firstFailure";

    private static final String FIELD_LOCKS = "locks";

    private static final String FIELD_ENDPOINT = "endpoint";

    private static final String FIELD_NODE = "node";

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
     * once its locks are no longer remembered. A reserved attempt that the window already counts is not counted again.
     *
     * @param submission the failure, without a lock
     * @param reserved   whether the attempt was counted when it was reserved
     */
    @Override
    public void recordFailure(final ThrottledSubmission submission, final boolean reserved) {
        val now = Date.from(Instant.now(Clock.systemUTC()));
        val failedAt = Date.from(submission.getValue().toInstant());
        val openLock = new Document("$cond", Arrays.asList(
            new Document("$gte", List.of('$' + FIELD_EXPIRATION, now)), '$' + FIELD_EXPIRATION, null));
        val windowStart = windowStart();
        val windowOpen = windowOpen(submission, failedAt);
        val current = new Document("$ifNull", Arrays.asList('$' + FIELD_FAILURES, 0));
        val counted = reserved
            ? new Document("$cond", Arrays.asList(new Document("$gt", List.of(current, 0)), current, new Document("$add", List.of(current, 1))))
            : new Document("$add", List.of(current, 1));
        val fields = new Document(FIELD_KEY, literal(submission.getKey()))
            .append(FIELD_SUBMISSION_ID, literal(submission.getId()))
            .append(FIELD_USERNAME, literal(submission.getUsername()))
            .append(FIELD_CLIENT_IP_ADDRESS, literal(submission.getClientIpAddress()))
            .append(FIELD_TENANT, literal(submission.getTenant()))
            .append(FIELD_USERNAME_KEY, literal(ThrottledRequestFilter.usernameKey(submission.getUsername())))
            .append(FIELD_ENDPOINT, literal(submission.getEndpoint()))
            .append(FIELD_NODE, literal(submission.getNode()))
            .append(FIELD_FAILURES, new Document("$cond", Arrays.asList(windowOpen, counted, 1)))
            .append(FIELD_FIRST_FAILURE, new Document("$cond", Arrays.asList(windowOpen, windowStart, failedAt)))
            .append(FIELD_LOCKS, new Document("$ifNull", Arrays.asList('$' + FIELD_LOCKS, 0)))
            .append(FIELD_VALUE, failedAt)
            .append(FIELD_EXPIRATION, openLock)
            .append(FIELD_EXPIRE_AT, expireAt(submission, openLock));
        mongoTemplate.upsert(byKey(submission.getKey()), pipeline(fields), collectionName);
        LOGGER.debug("Recorded throttled submission failure [{}]", submission.getKey());
    }

    /**
     * Reserve the attempt with one update of the key's record that matches only while its window does not already count
     * as many as the threshold: the record counts one more attempt in its open window, or opens a new window counting the
     * attempt; a key without a record gets one. When the window is full, the update matches nothing and inserting the
     * record fails on its existing id, so the attempt is not counted. A record inserted by another node at the same time
     * makes the insert fail too, so the update is tried once more.
     *
     * @param submission the attempt
     * @param threshold  the most attempts a window may count
     * @return true if the attempt was counted
     */
    @Override
    public boolean reserve(final ThrottledSubmission submission, final int threshold) {
        val reservedAt = Date.from(submission.getValue().toInstant());
        val full = new Document("$and", List.of(
            new Document("$gte", List.of(new Document("$ifNull", Arrays.asList('$' + FIELD_FAILURES, 0)), threshold)),
            windowOpen(submission, reservedAt)));
        val query = new BasicQuery(new Document(FIELD_ID, DigestUtils.sha256(submission.getKey()))
            .append("$expr", new Document("$not", List.of(full))));
        val windowOpen = windowOpen(submission, reservedAt);
        val openLock = new Document("$cond", Arrays.asList(
            new Document("$gte", List.of('$' + FIELD_EXPIRATION, Date.from(Instant.now(Clock.systemUTC())))), '$' + FIELD_EXPIRATION, null));
        val fields = new Document(FIELD_KEY, kept(FIELD_KEY, submission.getKey()))
            .append(FIELD_SUBMISSION_ID, kept(FIELD_SUBMISSION_ID, submission.getId()))
            .append(FIELD_USERNAME, kept(FIELD_USERNAME, submission.getUsername()))
            .append(FIELD_CLIENT_IP_ADDRESS, kept(FIELD_CLIENT_IP_ADDRESS, submission.getClientIpAddress()))
            .append(FIELD_TENANT, kept(FIELD_TENANT, submission.getTenant()))
            .append(FIELD_USERNAME_KEY, kept(FIELD_USERNAME_KEY, ThrottledRequestFilter.usernameKey(submission.getUsername())))
            .append(FIELD_ENDPOINT, kept(FIELD_ENDPOINT, submission.getEndpoint()))
            .append(FIELD_NODE, kept(FIELD_NODE, submission.getNode()))
            .append(FIELD_FAILURES, new Document("$cond", Arrays.asList(windowOpen,
                new Document("$add", List.of(new Document("$ifNull", Arrays.asList('$' + FIELD_FAILURES, 0)), 1)), 1)))
            .append(FIELD_FIRST_FAILURE, new Document("$cond", Arrays.asList(windowOpen, windowStart(), reservedAt)))
            .append(FIELD_LOCKS, new Document("$ifNull", Arrays.asList('$' + FIELD_LOCKS, 0)))
            .append(FIELD_VALUE, new Document("$cond", Arrays.asList(windowOpen, '$' + FIELD_VALUE, reservedAt)))
            .append(FIELD_EXPIRE_AT, new Document("$cond", Arrays.asList(windowOpen, '$' + FIELD_EXPIRE_AT, expireAt(submission, openLock))));
        for (var attempt = 0; attempt < 2; attempt++) {
            try {
                mongoTemplate.upsert(query, pipeline(fields), collectionName);
                return true;
            } catch (final DuplicateKeyException e) {
                LOGGER.debug("Throttled submission [{}] counts as many attempts as the threshold, or was stored concurrently",
                    submission.getKey(), e);
            }
        }
        return false;
    }

    /**
     * Give the attempt's count back with one update, and remove the record with a delete that matches only while it
     * counts nothing, was never locked and is not locked now.
     *
     * @param submission the attempt
     */
    @Override
    public void giveBack(final ThrottledSubmission submission) {
        val id = DigestUtils.sha256(submission.getKey());
        mongoTemplate.updateFirst(Query.query(new Criteria().andOperator(Criteria.where(FIELD_ID).is(id), Criteria.where(FIELD_FAILURES).gt(0))),
            new Update().inc(FIELD_FAILURES, -1), collectionName);
        mongoTemplate.remove(Query.query(new Criteria().andOperator(
            Criteria.where(FIELD_ID).is(id),
            new Criteria().orOperator(Criteria.where(FIELD_FAILURES).lte(0), Criteria.where(FIELD_FAILURES).is(null)),
            Criteria.where(FIELD_LOCKS).in(0, null),
            new Criteria().orOperator(Criteria.where(FIELD_EXPIRATION).is(null),
                Criteria.where(FIELD_EXPIRATION).lt(Date.from(Instant.now(Clock.systemUTC())))))), collectionName);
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
     * at the later of the end of the time its locks are remembered after the lock and the failure range after its last
     * failure. A key with no record gets the given
     * submission, locked.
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

    /**
     * Release the records that no longer throttle anyone with a single delete, so that a failure or a lock that another
     * node writes in the meantime is judged on its new values rather than removed on the strength of old ones.
     * A record is released once its lock window, if any, has closed and its last failure is older than the failure
     * range, so that the window of its failures has closed too, and, for a key that was locked, once its lock and its
     * last failure are older than the time its locks are remembered.
     */
    @Override
    public void release() {
        val now = Instant.now(Clock.systemUTC());
        val cutOff = now.minus(getFailureRange());
        val accountCutOff = now.minus(getFailureRange(ThrottledSubmission.builder().key(ThrottledSubmission.ACCOUNT_KEY_PREFIX).build()));
        val accounts = Pattern.compile('^' + Pattern.quote(ThrottledSubmission.ACCOUNT_KEY_PREFIX));
        val forgotten = Date.from(now.minus(getLockHistoryRetention()));
        val criteria = new Criteria().andOperator(
            new Criteria().orOperator(Criteria.where(FIELD_EXPIRATION).is(null), Criteria.where(FIELD_EXPIRATION).lt(Date.from(now))),
            new Criteria().orOperator(
                new Criteria().andOperator(Criteria.where(FIELD_KEY).not().regex(accounts), Criteria.where(FIELD_VALUE).lt(Date.from(cutOff))),
                new Criteria().andOperator(Criteria.where(FIELD_KEY).regex(accounts), Criteria.where(FIELD_VALUE).lt(Date.from(accountCutOff)))),
            new Criteria().orOperator(
                Criteria.where(FIELD_LOCKS).in(0, null),
                new Criteria().andOperator(Criteria.where(FIELD_VALUE).lt(forgotten),
                    new Criteria().orOperator(Criteria.where(FIELD_EXPIRATION).is(null), Criteria.where(FIELD_EXPIRATION).lt(forgotten)))));
        val result = mongoTemplate.remove(Query.query(criteria), collectionName);
        LOGGER.debug("Released [{}] throttled submission(s)", result.getDeletedCount());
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
                new Document("$add", List.of('$' + FIELD_VALUE, getFailureRange(ThrottledSubmission.builder().key(key).build()).toMillis())))));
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
            .append(FIELD_FAILURES, submission.getFailures())
            .append(FIELD_FIRST_FAILURE, Optional.ofNullable(submission.getFirstFailure()).map(ZonedDateTime::toInstant).map(Date::from).orElse(null))
            .append(FIELD_LOCKS, submission.getLocks())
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
            .failures(document.getInteger(FIELD_FAILURES, 0))
            .firstFailure(Optional.ofNullable(document.getDate(FIELD_FIRST_FAILURE)).map(date -> date.toInstant().atZone(ZoneOffset.UTC)).orElse(null))
            .locks(document.getInteger(FIELD_LOCKS, 0))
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
