package org.apereo.cas.aup;

import module java.base;
import org.apereo.cas.aup.jpa.JpaAcceptableUsagePolicyRecord;
import org.apereo.cas.authentication.principal.Principal;
import org.apereo.cas.configuration.model.support.aup.AcceptableUsagePolicyProperties;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.LoggingUtils;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.springframework.transaction.support.TransactionOperations;
import jakarta.persistence.EntityManager;

/**
 * Keeps acceptable usage policy decisions in a relational database, through JPA, in a table of its own that CAS manages:
 * a user who has a record has accepted the policy.
 *
 * @author Misagh Moayyed
 * @since 5.2
 */
@Slf4j
public class JdbcAcceptableUsagePolicyRepository extends BaseAcceptableUsagePolicyRepository {
    @Serial
    private static final long serialVersionUID = 1600024683199961892L;

    private static final String ENTITY_NAME = JpaAcceptableUsagePolicyRecord.class.getSimpleName();

    private final transient EntityManager entityManager;

    private final transient TransactionOperations transactionTemplate;

    public JdbcAcceptableUsagePolicyRepository(final AcceptableUsagePolicyProperties aupProperties,
                                               final EntityManager entityManager,
                                               final TransactionOperations transactionTemplate) {
        super(aupProperties);
        this.entityManager = entityManager;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public AcceptableUsagePolicyStatus verify(final AcceptableUsagePolicyRequest request) throws Throwable {
        val status = super.verify(request);
        if (status.isDenied() && findRecord(determinePrincipalId(request.getPrincipal())).isPresent()) {
            return AcceptableUsagePolicyStatus.accepted(status.getPrincipal());
        }
        return status;
    }

    @Override
    public boolean submit(final AcceptableUsagePolicyRequest request) {
        try {
            return saveRecord(determinePrincipalId(request.getPrincipal()));
        } catch (final Exception e) {
            LoggingUtils.error(LOGGER, e);
        }
        return false;
    }

    /**
     * Forget the user's acceptance by removing their record.
     *
     * @param request the user whose acceptance is forgotten
     * @return true if a record was removed
     */
    @Override
    public boolean reset(final AcceptableUsagePolicyRequest request) {
        val principalId = determinePrincipalId(request.getPrincipal());
        return Boolean.TRUE.equals(transactionTemplate.execute(_ -> entityManager
            .createQuery("DELETE FROM " + ENTITY_NAME + " r WHERE r.username = :username")
            .setParameter("username", principalId)
            .executeUpdate() > 0));
    }

    /**
     * Record that the user accepted the policy now, creating their record or refreshing its date. When saving fails,
     * such as when another sign-in of the same user created the record at the same moment and the unique user name
     * refused the second one, the acceptance still counts if a record is there.
     *
     * @param principalId the id under which the user's decision is kept
     * @return true if the user's acceptance is recorded
     */
    private boolean saveRecord(final String principalId) {
        try {
            transactionTemplate.executeWithoutResult(_ -> {
                val record = findRecord(principalId).orElseGet(() -> {
                    val created = new JpaAcceptableUsagePolicyRecord();
                    created.setUsername(principalId);
                    return created;
                });
                record.setAcceptedDate(Instant.now());
                entityManager.merge(record);
            });
            return true;
        } catch (final Exception e) {
            LoggingUtils.warn(LOGGER, e);
            return findRecord(principalId).isPresent();
        }
    }

    /**
     * The record of the user's acceptance, if they accepted the policy.
     *
     * @param principalId the id under which the user's decision is kept
     * @return the record, if any
     */
    private Optional<JpaAcceptableUsagePolicyRecord> findRecord(final String principalId) {
        return Objects.requireNonNull(transactionTemplate.execute(_ -> entityManager
            .createQuery("SELECT r FROM " + ENTITY_NAME + " r WHERE r.username = :username", JpaAcceptableUsagePolicyRecord.class)
            .setParameter("username", principalId)
            .getResultStream()
            .findFirst()));
    }

    /**
     * The id under which the user's decision is kept: the value of the principal id attribute, when one is defined,
     * or the principal id.
     *
     * @param principal the user
     * @return the id
     */
    protected String determinePrincipalId(final Principal principal) {
        if (StringUtils.isBlank(aupProperties.getJdbc().getPrincipalIdAttribute())) {
            return principal.getId();
        }
        val pIdAttribName = aupProperties.getJdbc().getPrincipalIdAttribute();
        if (!principal.getAttributes().containsKey(pIdAttribName)) {
            throw new IllegalStateException("Principal attribute [" + pIdAttribName + "] cannot be found");
        }
        val pIdAttributeValue = principal.getAttributes().get(pIdAttribName);
        val pIdAttributeValues = CollectionUtils.toCollection(pIdAttributeValue);
        var principalId = StringUtils.EMPTY;
        if (!pIdAttributeValues.isEmpty()) {
            principalId = pIdAttributeValues.iterator().next().toString().trim();
        }
        if (pIdAttributeValues.size() > 1) {
            LOGGER.warn("Principal attribute [{}] was found, but its value [{}] is multi-valued. "
                        + "Proceeding with the first element [{}]", pIdAttribName, pIdAttributeValue, principalId);
        }
        if (principalId.isEmpty()) {
            throw new IllegalStateException("Principal attribute [" + pIdAttribName + "] was found, but it is either empty"
                                            + " or multi-valued with an empty element");
        }
        return principalId;
    }
}
