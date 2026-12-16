package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.mongo.MongoDbConnectionFactory;
import org.apereo.cas.throttle.AbstractThrottledSubmissionsStore;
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

    private static final double MILLISECONDS_PER_SECOND = 1000.0;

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
        MongoDbConnectionFactory.createOrUpdateIndexes(mongoTemplate, mongoTemplate.getCollection(collectionName), List.of(expireAtIndex));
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
     * Record the failure with one update of the key's record, inserting it when the key has none, which keeps a lock
     * still open for the key and expires the record at the later of the lock and the failure range.
     *
     * @param submission the failure, without a lock
     */
    @Override
    public void recordFailure(final ThrottledSubmission submission) {
        val now = Date.from(Instant.now(Clock.systemUTC()));
        val openLock = new Document("$cond", Arrays.asList(
            new Document("$gte", List.of('$' + FIELD_EXPIRATION, now)), '$' + FIELD_EXPIRATION, null));
        val fields = new Document(FIELD_KEY, literal(submission.getKey()))
            .append(FIELD_SUBMISSION_ID, literal(submission.getId()))
            .append(FIELD_USERNAME, literal(submission.getUsername()))
            .append(FIELD_CLIENT_IP_ADDRESS, literal(submission.getClientIpAddress()))
            .append(FIELD_TENANT, literal(submission.getTenant()))
            .append(FIELD_VALUE, Date.from(submission.getValue().toInstant()))
            .append(FIELD_EXPIRATION, openLock)
            .append(FIELD_EXPIRE_AT, new Document("$max", Arrays.asList(Date.from(getExpirationInstant(submission)), openLock)));
        mongoTemplate.upsert(byKey(submission.getKey()), pipeline(fields), collectionName);
        LOGGER.debug("Recorded throttled submission failure [{}]", submission.getKey());
    }

    /**
     * Lock the key with one conditional update of its record, unless a lock is still open for it, and expire the record
     * at the later of the lock and the failure range after its last failure. A key with no record gets the given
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
        val locked = Objects.requireNonNullElse(previous, submission).withExpiration(expiration);
        return ThrottledSubmissionsStore.isFirstLock(submission, previous) ? locked : null;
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
     * A record is released once its lock window, if any, has closed and its last failure is older than one failure per
     * the threshold rate allows; with a threshold rate that is not positive, every record outside a lock window is.
     *
     * @param thresholdRate the threshold rate
     */
    @Override
    public void release(final double thresholdRate) {
        val now = Instant.now(Clock.systemUTC());
        val cutOff = thresholdRate > 0 ? now.minusMillis((long) Math.ceil(MILLISECONDS_PER_SECOND / thresholdRate)) : now;
        val criteria = new Criteria().andOperator(
            new Criteria().orOperator(Criteria.where(FIELD_EXPIRATION).is(null), Criteria.where(FIELD_EXPIRATION).lt(Date.from(now))),
            Criteria.where(FIELD_VALUE).lt(Date.from(cutOff)));
        val result = mongoTemplate.remove(Query.query(criteria), collectionName);
        LOGGER.debug("Released [{}] throttled submission(s)", result.getDeletedCount());
    }

    @Override
    public void clear() {
        mongoTemplate.remove(new Query(), collectionName);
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
        val fields = new Document(FIELD_EXPIRATION, until)
            .append(FIELD_EXPIRE_AT, new Document("$max", List.of(until,
                new Document("$add", List.of('$' + FIELD_VALUE, getFailureRange().toMillis())))));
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
            .value(document.getDate(FIELD_VALUE).toInstant().atZone(ZoneOffset.UTC))
            .expiration(Optional.ofNullable(document.getDate(FIELD_EXPIRATION)).map(date -> date.toInstant().atZone(ZoneOffset.UTC)).orElse(null))
            .build();
    }
}
