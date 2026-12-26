package org.apereo.cas.aup;

import module java.base;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.util.CollectionUtils;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link JdbcAcceptableUsagePolicyRepositoryTests}.
 *
 * @author Misagh Moayyed
 * @since 5.3.0
 */
@TestPropertySource(properties = "cas.acceptable-usage-policy.core.aup-attribute-name=accepted")
@Tag("JDBC")
class JdbcAcceptableUsagePolicyRepositoryTests extends BaseJdbcAcceptableUsagePolicyRepositoryTests {

    @Test
    void verifyRepositoryAction() throws Throwable {
        verifyRepositoryAction(UUID.randomUUID().toString(), CollectionUtils.wrap("accepted", "false"));
    }

    @Test
    void verifySubmitTwiceAndReset() throws Throwable {
        val request = AcceptableUsagePolicyRequest.builder()
            .principal(CoreAuthenticationTestUtils.getPrincipal(UUID.randomUUID().toString()))
            .build();
        val repository = getAcceptableUsagePolicyRepository();
        assertFalse(repository.reset(request));
        assertTrue(repository.submit(request));
        assertTrue(repository.submit(request));
        assertTrue(repository.verify(request).isAccepted());
        assertTrue(repository.reset(request));
        assertFalse(repository.reset(request));
        assertTrue(repository.verify(request).isDenied());
    }

    @Test
    void verifySubmitWhenSavingFails() throws Throwable {
        val failingTemplate = new TransactionOperations() {
            @Override
            public <T> @Nullable T execute(final TransactionCallback<T> action) {
                return jdbcAcceptableUsagePolicyTransactionTemplate.execute(action);
            }

            @Override
            public void executeWithoutResult(final Consumer<TransactionStatus> action) {
                throw new IllegalStateException("Unique user name violated");
            }
        };
        val repository = new JdbcAcceptableUsagePolicyRepository(casProperties.getAcceptableUsagePolicy(),
            SharedEntityManagerCreator.createSharedEntityManager(acceptableUsagePolicyEntityManagerFactory), failingTemplate);

        val accepted = AcceptableUsagePolicyRequest.builder()
            .principal(CoreAuthenticationTestUtils.getPrincipal(UUID.randomUUID().toString()))
            .build();
        assertTrue(getAcceptableUsagePolicyRepository().submit(accepted));
        assertTrue(repository.submit(accepted));

        val unknown = AcceptableUsagePolicyRequest.builder()
            .principal(CoreAuthenticationTestUtils.getPrincipal(UUID.randomUUID().toString()))
            .build();
        assertFalse(repository.submit(unknown));
        assertTrue(repository.verify(unknown).isDenied());
    }

    @Test
    void determinePrincipalId() {
        val principalId = determinePrincipalId("casuser", CollectionUtils.wrap("accepted", "false"));
        assertEquals("casuser", principalId);
    }
}
