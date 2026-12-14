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
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

/**
 * This is {@link MongoDbThrottledSubmissionsStore}, which keeps throttled submissions in a MongoDb collection, so that
 * every CAS node sees the same failures and locks. Each record carries the time after which it can no longer throttle
 * anyone, which MongoDb uses to remove it on its own.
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
        val document = new Document(FIELD_ID, DigestUtils.sha256(submission.getKey()))
            .append(FIELD_KEY, submission.getKey())
            .append(FIELD_SUBMISSION_ID, submission.getId())
            .append(FIELD_USERNAME, submission.getUsername())
            .append(FIELD_CLIENT_IP_ADDRESS, submission.getClientIpAddress())
            .append(FIELD_VALUE, Date.from(submission.getValue().toInstant()))
            .append(FIELD_EXPIRATION, Optional.ofNullable(submission.getExpiration()).map(ZonedDateTime::toInstant).map(Date::from).orElse(null))
            .append(FIELD_EXPIRE_AT, Date.from(getExpirationInstant(submission)));
        mongoTemplate.save(document, collectionName);
        LOGGER.debug("Stored throttled submission [{}]", submission.getKey());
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


    private static ThrottledSubmission toThrottledSubmission(final Document document) {
        return ThrottledSubmission.builder()
            .id(document.getString(FIELD_SUBMISSION_ID))
            .key(document.getString(FIELD_KEY))
            .username(document.getString(FIELD_USERNAME))
            .clientIpAddress(document.getString(FIELD_CLIENT_IP_ADDRESS))
            .value(document.getDate(FIELD_VALUE).toInstant().atZone(ZoneOffset.UTC))
            .expiration(Optional.ofNullable(document.getDate(FIELD_EXPIRATION)).map(date -> date.toInstant().atZone(ZoneOffset.UTC)).orElse(null))
            .build();
    }
}
