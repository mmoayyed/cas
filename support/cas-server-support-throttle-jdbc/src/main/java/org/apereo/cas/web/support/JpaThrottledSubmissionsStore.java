package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.throttle.AbstractThrottledSubmissionsStore;
import org.apereo.cas.util.DigestUtils;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionOperations;
import jakarta.persistence.EntityManager;

/**
 * This is {@link JpaThrottledSubmissionsStore}, which keeps throttled submissions in a relational database,
 * so that every CAS node sees the same failures and locks.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
public class JpaThrottledSubmissionsStore extends AbstractThrottledSubmissionsStore<ThrottledSubmission> {
    private static final String ENTITY_NAME = JpaThrottledSubmission.class.getSimpleName();

    private static final int MAX_COLUMN_LENGTH = 512;

    private static final double MILLISECONDS_PER_SECOND = 1000.0;

    private final EntityManager entityManager;

    private final TransactionOperations transactionTemplate;

    public JpaThrottledSubmissionsStore(final CasConfigurationProperties casProperties,
                                        final EntityManager entityManager,
                                        final TransactionOperations transactionTemplate) {
        super(casProperties);
        this.entityManager = entityManager;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public void removeIf(final Predicate<ThrottledSubmission> condition) {
        entries().filter(condition).map(ThrottledSubmission::getKey).forEach(this::remove);
    }

    @Override
    public void remove(final String key) {
        transactionTemplate.executeWithoutResult(_ -> entityManager
            .createQuery("DELETE FROM " + ENTITY_NAME + " r WHERE r.id = :id")
            .setParameter("id", digest(key))
            .executeUpdate());
    }

    @Override
    public void put(final ThrottledSubmission submission) {
        val entity = new JpaThrottledSubmission()
            .setId(digest(submission.getKey()))
            .setSubmissionKey(submission.getKey())
            .setSubmissionId(submission.getId())
            .setUsername(StringUtils.abbreviate(submission.getUsername(), MAX_COLUMN_LENGTH))
            .setClientIpAddress(StringUtils.abbreviate(submission.getClientIpAddress(), MAX_COLUMN_LENGTH))
            .setSubmissionDate(submission.getValue().toInstant())
            .setExpirationDate(Optional.ofNullable(submission.getExpiration()).map(ZonedDateTime::toInstant).orElse(null));
        try {
            transactionTemplate.executeWithoutResult(_ -> entityManager.merge(entity));
        } catch (final DataIntegrityViolationException e) {
            LOGGER.debug("Throttled submission [{}] was stored concurrently; storing it again", submission.getKey(), e);
            transactionTemplate.executeWithoutResult(_ -> entityManager.merge(entity));
        }
        LOGGER.debug("Stored throttled submission [{}]", submission.getKey());
    }

    /**
     * Release the records that no longer throttle anyone with a single statement, so that a failure or a lock that
     * another node writes in the meantime is judged on its new values rather than removed on the strength of old ones.
     * A record is released once its lock window, if any, has closed and its last failure is older than one failure per
     * the threshold rate allows; with a threshold rate that is not positive, every record outside a lock window is.
     *
     * @param thresholdRate the threshold rate
     */
    @Override
    public void release(final double thresholdRate) {
        val now = Instant.now(Clock.systemUTC());
        val cutOff = thresholdRate > 0 ? now.minusMillis((long) Math.ceil(MILLISECONDS_PER_SECOND / thresholdRate)) : now;
        val removed = transactionTemplate.execute(_ -> entityManager
            .createQuery("DELETE FROM " + ENTITY_NAME + " r WHERE (r.expirationDate IS NULL OR r.expirationDate < :now) "
                + "AND r.submissionDate < :cutOff")
            .setParameter("now", now)
            .setParameter("cutOff", cutOff)
            .executeUpdate());
        LOGGER.debug("Released [{}] throttled submission(s)", removed);
    }

    @Override
    public boolean contains(final String key) {
        return get(key) != null;
    }

    @Override
    public @Nullable ThrottledSubmission get(final String key) {
        return transactionTemplate.execute(_ -> Optional.ofNullable(entityManager.find(JpaThrottledSubmission.class, digest(key)))
            .map(JpaThrottledSubmissionsStore::toThrottledSubmission)
            .orElse(null));
    }

    @Override
    public Stream<ThrottledSubmission> entries() {
        val records = transactionTemplate.execute(_ -> entityManager
            .createQuery("SELECT r FROM " + ENTITY_NAME + " r", JpaThrottledSubmission.class)
            .getResultList());
        return Objects.requireNonNull(records).stream().map(JpaThrottledSubmissionsStore::toThrottledSubmission);
    }

    @Override
    public void clear() {
        transactionTemplate.executeWithoutResult(_ -> entityManager.createQuery("DELETE FROM " + ENTITY_NAME + " r").executeUpdate());
    }

    private static String digest(final String key) {
        return DigestUtils.sha256(key);
    }

    private static ThrottledSubmission toThrottledSubmission(final JpaThrottledSubmission entity) {
        return ThrottledSubmission.builder()
            .id(entity.getSubmissionId())
            .key(entity.getSubmissionKey())
            .username(entity.getUsername())
            .clientIpAddress(entity.getClientIpAddress())
            .value(entity.getSubmissionDate().atZone(ZoneOffset.UTC))
            .expiration(Optional.ofNullable(entity.getExpirationDate()).map(date -> date.atZone(ZoneOffset.UTC)).orElse(null))
            .build();
    }
}
