package org.apereo.cas.aup;

import module java.base;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.authentication.AuthenticationException;
import org.apereo.cas.services.DefaultRegisteredServiceAcceptableUsagePolicy;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.web.flow.AcceptableUsagePolicyWebflowUtils;
import org.apereo.cas.web.support.WebUtils;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link JdbcAcceptableUsagePolicyRepositoryAdvancedTests}.
 *
 * @author Martin Böhmer
 * @since 5.3.8
 */
@TestPropertySource(properties = {
    "cas.acceptable-usage-policy.core.aup-attribute-name=aupAccepted",
    "cas.acceptable-usage-policy.core.aup-policy-terms-attribute-name=cn",
    "cas.acceptable-usage-policy.jdbc.principal-id-attribute=email"
})
@Tag("JDBC")
class JdbcAcceptableUsagePolicyRepositoryAdvancedTests extends BaseJdbcAcceptableUsagePolicyRepositoryTests {

    @Test
    void verifyRepositoryActionWithAdvancedConfig() throws Throwable {
        val mail = UUID.randomUUID() + "@example.org";
        verifyRepositoryAction("casuser",
            CollectionUtils.wrap("aupAccepted", List.of("false"), "email", List.of(mail)));
    }

    @Test
    void verifySubmitWithoutAuthn() throws Throwable {
        val c = getCredential("casuser");
        val context = getRequestContext("casuser", Map.of(), c);
        WebUtils.putAuthentication((Authentication) null, context);
        assertThrows(AuthenticationException.class, () -> AcceptableUsagePolicyWebflowUtils.toPolicyRequest(context));
    }

    @Test
    void verifyRepositoryPolicyText() throws Throwable {
        val service = RegisteredServiceTestUtils.getRegisteredService();
        val policy = new DefaultRegisteredServiceAcceptableUsagePolicy();
        policy.setMessageCode("aup.code");
        policy.setText("aup text here");
        service.setAcceptableUsagePolicy(policy);
        verifyFetchingPolicy(service, RegisteredServiceTestUtils.getAuthentication(), true);
    }

    @Test
    void verifyRepositoryPolicyNoService() throws Throwable {
        val service = RegisteredServiceTestUtils.getRegisteredService();
        verifyFetchingPolicy(service, RegisteredServiceTestUtils.getAuthentication(), false);
    }

    @Test
    void verifyRepositoryPolicyNoServiceViaAttr() throws Throwable {
        val service = RegisteredServiceTestUtils.getRegisteredService();
        val principal = RegisteredServiceTestUtils.getPrincipal("casuser");
        verifyFetchingPolicy(service, RegisteredServiceTestUtils.getAuthentication(principal), false);
    }

    @Test
    void determinePrincipalIdWithAdvancedConfig() {
        val principalId = determinePrincipalId("casuser",
            CollectionUtils.wrap("aupAccepted", List.of("false"), "email", List.of("CASuser@example.org")));
        assertEquals("CASuser@example.org", principalId);
    }

    @Test
    void raiseMissingPrincipalAttributeError() {
        val exception = assertThrows(IllegalStateException.class,
            () -> determinePrincipalId("casuser", CollectionUtils.wrap("aupAccepted", List.of("false"), "wrong-attribute",
                List.of("CASuser@example.org"))));
        assertTrue(exception.getMessage().contains("cannot be found"));
    }

    @Test
    void raiseEmptyPrincipalAttributeError() {
        val exception = assertThrows(IllegalStateException.class,
            () -> determinePrincipalId("casuser", CollectionUtils.wrap("aupAccepted", List.of("false"), "email", new ArrayList<>())));
        assertTrue(exception.getMessage().contains("empty or multi-valued with an empty element"));
    }
}
