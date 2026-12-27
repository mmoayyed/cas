package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.throttle.AbstractThrottledSubmissionsStore;
import org.apereo.cas.throttle.ThrottledRequestFilter;
import org.apereo.cas.util.DigestUtils;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionOperations;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.PessimisticLockException;
import jakarta.persistence.Query;

/**
 * This is {@link JpaThrottledSubmissionsStore}, which keeps throttled submissions in a relational database,
 * so that every CAS node sees the same failures and locks. Failures and locks are recorded while holding a row lock
 * on the key's record, so that neither undoes the other when two nodes write the same key at once.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
public class JpaThrottledSubmissionsStore extends AbstractThrottledSubmissionsStore<ThrottledSubmission> {
    private static final String ENTITY_NAME = JpaThrottledSubmission.class.getSimpleName();

    private static final int MAX_COLUMN_LENGTH = 512;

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
        val entity = newEntity(submission);
        inTransaction(submission.getKey(), () -> entityManager.merge(entity));
        LOGGER.debug("Stored throttled submission [{}]", submission.getKey());
    }

    /**
     * Record the failure while holding a row lock on the key's record, counted with the failures of its window and
     * keeping a lock still open for the key.
     *
     * @param submission the failure, without a lock
     * @param reservedAt when the attempt was reserved, or null when it was not
     */
    @Override
    public void recordFailure(final ThrottledSubmission submission, final @Nullable ZonedDateTime reservedAt) {
        inTransaction(submission.getKey(), () -> {
            val existing = findForUpdate(submission.getKey());
            val failure = ThrottledSubmissionsStore.mergedFailure(submission,
                Optional.ofNullable(existing).map(JpaThrottledSubmissionsStore::toThrottledSubmission).orElse(null),
                getFailureRange(submission), reservedAt, getReservationTimeout());
            return store(existing, failure);
        });
        LOGGER.debug("Recorded throttled submission failure [{}]", submission.getKey());
    }

    /**
     * Reserve the attempt while holding a row lock on the key's record.
     *
     * @param submission the attempt
     * @param threshold  the most attempts a window may count
     * @return true if the attempt was counted
     */
    @Override
    public boolean reserve(final ThrottledSubmission submission, final int threshold) {
        return Boolean.TRUE.equals(inTransaction(submission.getKey(), () -> {
            val entity = findForUpdate(submission.getKey());
            val reserved = ThrottledSubmissionsStore.reserved(submission,
                Optional.ofNullable(entity).map(JpaThrottledSubmissionsStore::toThrottledSubmission).orElse(null),
                threshold, getFailureRange(submission), getReservationTimeout());
            if (reserved != null) {
                store(entity, reserved);
            }
            return reserved != null;
        }));
    }

    /**
     * Give the attempt's count back while holding a row lock on the key's record, removing a record left counting
     * nothing.
     *
     * @param submission the attempt
     */
    @Override
    public void giveBack(final ThrottledSubmission submission) {
        inTransaction(submission.getKey(), () -> {
            val entity = findForUpdate(submission.getKey());
            if (entity != null) {
                Optional.ofNullable(ThrottledSubmissionsStore.givenBack(toThrottledSubmission(entity), submission.getValue(), getReservationTimeout()))
                    .ifPresentOrElse(remaining -> write(entity, remaining), () -> entityManager.remove(entity));
            }
            return null;
        });
    }

    /**
     * Lock the key while holding a row lock on its record, unless a lock is still open for it.
     *
     * @param submission the submission whose key to lock
     * @param expiration the end of the lock
     * @return the locked record when this call turned the key's failures into a throttle, or null otherwise
     */
    @Override
    public @Nullable ThrottledSubmission lock(final ThrottledSubmission submission, final ZonedDateTime expiration) {
        return inTransaction(submission.getKey(), () -> {
            val entity = findForUpdate(submission.getKey());
            val existing = Optional.ofNullable(entity).map(JpaThrottledSubmissionsStore::toThrottledSubmission).orElse(null);
            val locked = ThrottledSubmissionsStore.lockedUntil(submission, existing, expiration);
            if (locked == null) {
                return null;
            }
            store(entity, locked);
            return ThrottledSubmissionsStore.isFirstLock(submission, existing) ? locked : null;
        });
    }

    /**
     * Release the records that no longer throttle anyone with a single statement, so that a failure or a lock that
     * another node writes in the meantime is judged on its new values rather than removed on the strength of old ones.
     * A record is released once its lock window, if any, has closed and its last failure is older than the failure
     * range, so that the window of its failures has closed too, and, for a key that was locked, once its lock and its
     * last failure are older than the time its locks are remembered, and, for a key with attempts in progress, once its
     * current bucket of them started at least twice the reservation timeout ago, so that none of them counts any more.
     */
    @Override
    public long release() {
        val now = Instant.now(Clock.systemUTC());
        val cutOff = now.minus(getFailureRange());
        val accountCutOff = now.minus(getFailureRange(ThrottledSubmission.builder().key(ThrottledSubmission.ACCOUNT_KEY_PREFIX).build()));
        val forgotten = now.minus(getLockHistoryRetention());
        val settled = now.minus(getReservationTimeout().multipliedBy(2));
        val removed = transactionTemplate.execute(_ -> entityManager
            .createQuery("DELETE FROM " + ENTITY_NAME + " r WHERE (r.expirationDate IS NULL OR r.expirationDate < :now) "
                + "AND ((r.submissionKey NOT LIKE :accounts AND r.submissionDate < :cutOff) "
                + "OR (r.submissionKey LIKE :accounts AND r.submissionDate < :accountCutOff)) "
                + "AND (r.locks = 0 OR (r.submissionDate < :forgotten "
                + "AND (r.expirationDate IS NULL OR r.expirationDate < :forgotten))) "
                + "AND (r.pending <= 0 OR r.reservationBucketDate IS NULL OR r.reservationBucketDate <= :settled)")
            .setParameter("now", now)
            .setParameter("cutOff", cutOff)
            .setParameter("accountCutOff", accountCutOff)
            .setParameter("accounts", ThrottledSubmission.ACCOUNT_KEY_PREFIX + '%')
            .setParameter("forgotten", forgotten)
            .setParameter("settled", settled)
            .executeUpdate());
        LOGGER.debug("Released [{}] throttled submission(s)", removed);
        return Objects.requireNonNullElse(removed, 0);
    }

    @Override
    public long count() {
        return Objects.requireNonNullElse(transactionTemplate.execute(_ -> entityManager
            .createQuery("SELECT COUNT(r) FROM " + ENTITY_NAME + " r", Long.class)
            .getSingleResult()), 0L);
    }

    @Override
    public long countLocked() {
        return Objects.requireNonNullElse(transactionTemplate.execute(_ -> entityManager
            .createQuery("SELECT COUNT(r) FROM " + ENTITY_NAME + " r WHERE r.expirationDate > :now", Long.class)
            .setParameter("now", Instant.now(Clock.systemUTC()))
            .getSingleResult()), 0L);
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
    public Stream<ThrottledSubmission> entries(final long limit) {
        if (limit <= 0) {
            return Stream.empty();
        }
        val records = transactionTemplate.execute(_ -> entityManager
            .createQuery("SELECT r FROM " + ENTITY_NAME + " r", JpaThrottledSubmission.class)
            .setMaxResults((int) Math.min(limit, Integer.MAX_VALUE))
            .getResultList());
        return Objects.requireNonNull(records).stream().map(JpaThrottledSubmissionsStore::toThrottledSubmission);
    }

    @Override
    public void clear() {
        transactionTemplate.executeWithoutResult(_ -> entityManager.createQuery("DELETE FROM " + ENTITY_NAME + " r").executeUpdate());
    }

    /**
     * Find the records of a username, of a client address, or of both with a query that the indexes on those columns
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
        val records = transactionTemplate.execute(_ -> withCriteria(entityManager.createQuery(
                "SELECT r FROM " + ENTITY_NAME + " r WHERE " + criteria(usernameKey, clientIpAddress), JpaThrottledSubmission.class),
            usernameKey, clientIpAddress).getResultList());
        return Objects.requireNonNull(records).stream().map(JpaThrottledSubmissionsStore::toThrottledSubmission);
    }

    /**
     * Remove the records of a username, of a client address, or of both with a single statement.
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
        return Objects.requireNonNull(transactionTemplate.execute(_ -> withCriteria(entityManager.createQuery(
                "DELETE FROM " + ENTITY_NAME + " r WHERE " + criteria(usernameKey, clientIpAddress)),
            usernameKey, clientIpAddress).executeUpdate()));
    }

    private static String criteria(final @Nullable String usernameKey, final @Nullable String clientIpAddress) {
        return Stream.of(usernameKey != null ? "r.usernameKey = :usernameKey" : null,
                clientIpAddress != null ? "r.clientIpAddress = :clientIpAddress" : null)
            .filter(Objects::nonNull)
            .collect(Collectors.joining(" AND "));
    }

    private static <Q extends Query> Q withCriteria(final Q query, final @Nullable String usernameKey,
                                                    final @Nullable String clientIpAddress) {
        if (usernameKey != null) {
            query.setParameter("usernameKey", StringUtils.left(usernameKey, MAX_COLUMN_LENGTH));
        }
        if (clientIpAddress != null) {
            query.setParameter("clientIpAddress", clientIpAddress);
        }
        return query;
    }

    private @Nullable JpaThrottledSubmission findForUpdate(final String key) {
        return entityManager.find(JpaThrottledSubmission.class, digest(key), LockModeType.PESSIMISTIC_WRITE);
    }

    private ThrottledSubmission store(final @Nullable JpaThrottledSubmission existing, final ThrottledSubmission submission) {
        if (existing == null) {
            entityManager.persist(newEntity(submission));
        } else {
            write(existing, submission);
        }
        return submission;
    }

    /**
     * Run the action in a transaction, and run it once more when another node stored the same key at the same time,
     * which ends the first run with a duplicate key, a lock conflict or a lock timeout.
     */
    private <R> @Nullable R inTransaction(final String key, final Supplier<@Nullable R> action) {
        try {
            return transactionTemplate.execute(_ -> action.get());
        } catch (final DataIntegrityViolationException | ConcurrencyFailureException | PessimisticLockException | LockTimeoutException e) {
            LOGGER.debug("Throttled submission [{}] was stored concurrently; storing it again", key, e);
            return transactionTemplate.execute(_ -> action.get());
        }
    }

    private static JpaThrottledSubmission newEntity(final ThrottledSubmission submission) {
        return write(new JpaThrottledSubmission().setId(digest(submission.getKey())), submission);
    }

    private static JpaThrottledSubmission write(final JpaThrottledSubmission entity, final ThrottledSubmission submission) {
        return entity
            .setSubmissionKey(submission.getKey())
            .setSubmissionId(submission.getId())
            .setUsername(StringUtils.abbreviate(submission.getUsername(), MAX_COLUMN_LENGTH))
            .setClientIpAddress(StringUtils.abbreviate(submission.getClientIpAddress(), MAX_COLUMN_LENGTH))
            .setTenant(StringUtils.abbreviate(submission.getTenant(), MAX_COLUMN_LENGTH))
            .setUsernameKey(StringUtils.left(ThrottledRequestFilter.usernameKey(submission.getUsername()), MAX_COLUMN_LENGTH))
            .setAttemptedUsername(StringUtils.abbreviate(submission.getAttemptedUsername(), MAX_COLUMN_LENGTH))
            .setFailures(submission.getFailures())
            .setFirstFailureDate(Optional.ofNullable(submission.getFirstFailure()).map(ZonedDateTime::toInstant).orElse(null))
            .setLocks(submission.getLocks())
            .setPending(submission.getPending())
            .setPreviousPending(submission.getPreviousPending())
            .setReservationBucketDate(Optional.ofNullable(submission.getReservationBucket()).map(ZonedDateTime::toInstant).orElse(null))
            .setEndpoint(StringUtils.abbreviate(submission.getEndpoint(), MAX_COLUMN_LENGTH))
            .setNode(StringUtils.abbreviate(submission.getNode(), MAX_COLUMN_LENGTH))
            .setSubmissionDate(submission.getValue().toInstant())
            .setExpirationDate(Optional.ofNullable(submission.getExpiration()).map(ZonedDateTime::toInstant).orElse(null));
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
            .tenant(entity.getTenant())
            .usernameKey(entity.getUsernameKey())
            .attemptedUsername(entity.getAttemptedUsername())
            .failures(entity.getFailures())
            .firstFailure(Optional.ofNullable(entity.getFirstFailureDate()).map(date -> date.atZone(ZoneOffset.UTC)).orElse(null))
            .locks(entity.getLocks())
            .pending(entity.getPending())
            .previousPending(entity.getPreviousPending())
            .reservationBucket(Optional.ofNullable(entity.getReservationBucketDate()).map(date -> date.atZone(ZoneOffset.UTC)).orElse(null))
            .endpoint(entity.getEndpoint())
            .node(entity.getNode())
            .value(entity.getSubmissionDate().atZone(ZoneOffset.UTC))
            .expiration(Optional.ofNullable(entity.getExpirationDate()).map(date -> date.atZone(ZoneOffset.UTC)).orElse(null))
            .build();
    }
}
