package org.apereo.cas.audit.spi;

import module java.base;
import org.apereo.cas.audit.spi.resource.CredentialsAsFirstParameterResourceResolver;
import org.apereo.cas.authentication.AuthenticationException;
import org.apereo.cas.authentication.AuthenticationServiceSelectionPlan;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.authentication.Credential;
import org.apereo.cas.authentication.DefaultAuthenticationTransaction;
import org.apereo.cas.authentication.credential.AbstractCredential;
import org.apereo.cas.configuration.model.core.audit.AuditEngineProperties;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.test.CasTestExtension;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.apereo.inspektr.audit.spi.AuditResourceResolver;
import org.aspectj.lang.JoinPoint;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link CredentialsAsFirstParameterResourceResolverTests}.
 *
 * @author Misagh Moayyed
 * @since 6.4.0
 */
@Tag("Audits")
@SpringBootTest(classes = BaseAuditConfigurationTests.SharedTestConfiguration.class)
@ExtendWith(CasTestExtension.class)
class CredentialsAsFirstParameterResourceResolverTests {

    @Autowired
    @Qualifier("credentialsAsFirstParameterResourceResolver")
    private AuditResourceResolver credentialsAsFirstParameterResourceResolver;

    @Test
    void verifyCredential() {
        val jp = mock(JoinPoint.class);
        when(jp.getArgs()).thenReturn(new Object[]{CoreAuthenticationTestUtils.getCredentialsWithDifferentUsernameAndPassword()});
        assertNotNull(credentialsAsFirstParameterResourceResolver.resolveFrom(jp, new Object()));
    }

    @Test
    void verifyJsonCredential() {
        val jp = mock(JoinPoint.class);
        val cred = CoreAuthenticationTestUtils.getCredentialsWithDifferentUsernameAndPassword("casuser", "p@ssword");
        when(jp.getArgs()).thenReturn(new Object[]{cred});
        assertNotNull(credentialsAsFirstParameterResourceResolver.resolveFrom(jp, new Object()));
    }

    @Test
    void verifyException() {
        val jp = mock(JoinPoint.class);
        when(jp.getArgs()).thenReturn(new Object[]{CoreAuthenticationTestUtils.getCredentialsWithDifferentUsernameAndPassword()});
        assertNotNull(credentialsAsFirstParameterResourceResolver.resolveFrom(jp, new AuthenticationException()));
    }

    @Test
    void verifyTransaction() {
        val jp = mock(JoinPoint.class);
        val transaction = CoreAuthenticationTestUtils.getAuthenticationTransactionFactory()
            .newTransaction(CoreAuthenticationTestUtils.getCredentialsWithSameUsernameAndPassword("casuser"));
        when(jp.getArgs()).thenReturn(new Object[]{transaction});
        assertNotNull(credentialsAsFirstParameterResourceResolver.resolveFrom(jp, new Object()));
    }

    @Test
    void verifyTargetIsTheApplication() {
        val jp = mock(JoinPoint.class);
        val registeredService = RegisteredServiceTestUtils.getRegisteredService();
        val transaction = new DefaultAuthenticationTransaction(RegisteredServiceTestUtils.getService(), registeredService,
            List.<Credential>of(CoreAuthenticationTestUtils.getCredentialsWithSameUsernameAndPassword("casuser")));
        when(jp.getArgs()).thenReturn(new Object[]{transaction});
        assertEquals(String.valueOf(registeredService.getId()), credentialsAsFirstParameterResourceResolver.resolveTarget(jp, new Object()));
        assertEquals(String.valueOf(registeredService.getId()), credentialsAsFirstParameterResourceResolver.resolveTarget(jp, new AuthenticationException()));

        when(jp.getArgs()).thenReturn(new Object[]{CoreAuthenticationTestUtils.getCredentialsWithDifferentUsernameAndPassword()});
        assertNull(credentialsAsFirstParameterResourceResolver.resolveTarget(jp, new Object()));
    }

    @Test
    void verifyCredentialPropertiesAreNotAudited() {
        val credential = new SecretBearingCredential("s3cr3t-token");
        val transaction = CoreAuthenticationTestUtils.getAuthenticationTransactionFactory().newTransaction(credential);
        for (val format : AuditEngineProperties.AuditFormatTypes.values()) {
            val resolver = new CredentialsAsFirstParameterResourceResolver(mock(AuthenticationServiceSelectionPlan.class),
                new AuditEngineProperties().setAuditFormat(format));
            for (val argument : List.of(transaction, credential)) {
                val jp = mock(JoinPoint.class);
                when(jp.getArgs()).thenReturn(new Object[]{argument});
                val resources = String.join(",", resolver.resolveFrom(jp, new Object()));
                assertFalse(resources.contains("s3cr3t-token"), resources);
                assertTrue(resources.contains("SecretBearingCredential(id=casuser)"), resources);
            }
        }
    }

    @Getter
    @RequiredArgsConstructor
    private static final class SecretBearingCredential extends AbstractCredential {
        @Serial
        private static final long serialVersionUID = 4217853006120593301L;

        private final String secret;

        @Override
        public String getId() {
            return "casuser";
        }

        @Override
        public String toString() {
            return "SecretBearingCredential(id=casuser)";
        }
    }
}
