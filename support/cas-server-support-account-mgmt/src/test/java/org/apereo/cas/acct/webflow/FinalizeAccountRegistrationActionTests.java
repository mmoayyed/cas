package org.apereo.cas.acct.webflow;

import module java.base;
import org.apereo.cas.acct.AccountRegistrationRequest;
import org.apereo.cas.acct.AccountRegistrationResponse;
import org.apereo.cas.acct.AccountRegistrationUtils;
import org.apereo.cas.acct.provision.AccountRegistrationProvisioner;
import org.apereo.cas.config.CasAccountManagementWebflowAutoConfiguration;
import org.apereo.cas.util.MockRequestContext;
import org.apereo.cas.web.flow.BaseWebflowConfigurerTests;
import org.apereo.cas.web.flow.CasWebflowConstants;
import lombok.val;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.webflow.execution.Action;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link FinalizeAccountRegistrationActionTests}.
 *
 * @author Misagh Moayyed
 * @since 6.5.0
 */
@Tag("WebflowAccountActions")
@Import(FinalizeAccountRegistrationActionTests.FinalizeAccountRegistrationActionTestConfiguration.class)
@ImportAutoConfiguration(CasAccountManagementWebflowAutoConfiguration.class)
class FinalizeAccountRegistrationActionTests extends BaseWebflowConfigurerTests {
    @Autowired
    @Qualifier(CasWebflowConstants.ACTION_ID_FINALIZE_ACCOUNT_REGISTRATION_REQUEST)
    private Action finalizeAccountRegistrationAction;

    private MockRequestContext context;

    @BeforeEach
    void setup() throws Exception {
        this.context = MockRequestContext.create(applicationContext);
    }

    @Test
    void verifyOperationFailsWithMissingRequest() throws Throwable {
        val results = finalizeAccountRegistrationAction.execute(context);
        assertEquals(CasWebflowConstants.TRANSITION_ID_ERROR, results.getId());
    }

    @Test
    void verifyOperationPasses() throws Throwable {
        val registrationRequest = new AccountRegistrationRequest(Map.of("username", "casuser"));
        AccountRegistrationUtils.putAccountRegistrationRequest(context, registrationRequest);
        val results = finalizeAccountRegistrationAction.execute(context);
        assertEquals(CasWebflowConstants.TRANSITION_ID_SUCCESS, results.getId());
    }

    @Test
    void verifyOnlyValuesOfLastStepAreAccepted() throws Throwable {
        val registrationRequest = new AccountRegistrationRequest(Map.of("username", "casuser", "email", "cas@example.org"));
        AccountRegistrationUtils.putAccountRegistrationRequest(context, registrationRequest);
        val submitted = Map.of("password", "P@ssw0rd", "confirmedPassword", "P@ssw0rd",
            "securityquestion1", "Question", "securityanswer1", "Answer");
        submitted.forEach(context::setParameter);
        Map.of("username", "admin", "email", "admin@example.org", "realm", "/", "memberships", "admins", "securityanswer99", "Answer")
            .forEach(context::setParameter);

        val results = finalizeAccountRegistrationAction.execute(context);
        assertEquals(CasWebflowConstants.TRANSITION_ID_SUCCESS, results.getId());
        val expected = new HashMap<String, Object>(submitted);
        expected.put("username", "casuser");
        expected.put("email", "cas@example.org");
        assertEquals(expected, registrationRequest.getProperties());
    }

    @TestConfiguration(value = "FinalizeAccountRegistrationActionTestConfiguration", proxyBeanMethods = false)
    static class FinalizeAccountRegistrationActionTestConfiguration {
        @Bean
        public AccountRegistrationProvisioner accountMgmtRegistrationProvisioner() throws Throwable {
            val response = new AccountRegistrationResponse();
            response.putProperty("success", true);
            val provisioner = mock(AccountRegistrationProvisioner.class);
            when(provisioner.provision(any())).thenReturn(response);
            return provisioner;
        }
    }
}
