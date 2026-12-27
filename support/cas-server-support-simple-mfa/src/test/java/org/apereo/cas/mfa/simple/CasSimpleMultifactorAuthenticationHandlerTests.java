package org.apereo.cas.mfa.simple;

import module java.base;
import org.apereo.cas.authentication.AuthenticationHandler;
import org.apereo.cas.authentication.AuthenticationHandlerExecutionResult;
import org.apereo.cas.authentication.AuthenticationHolder;
import org.apereo.cas.authentication.Credential;
import org.apereo.cas.authentication.MultifactorAuthenticationFailedException;
import org.apereo.cas.authentication.MultifactorAuthenticationProvider;
import org.apereo.cas.authentication.SurrogatePrincipal;
import org.apereo.cas.authentication.credential.UsernamePasswordCredential;
import org.apereo.cas.authentication.principal.Principal;
import org.apereo.cas.authentication.principal.PrincipalFactoryUtils;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.bucket4j.consumer.BucketConsumer;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.mfa.simple.ticket.CasSimpleMultifactorAuthenticationTicket;
import org.apereo.cas.mfa.simple.ticket.CasSimpleMultifactorAuthenticationTicketFactory;
import org.apereo.cas.mfa.simple.validation.CasSimpleMultifactorAuthenticationService;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.ticket.TicketFactory;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.util.spring.DirectObjectProvider;
import lombok.val;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.TestPropertySource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link CasSimpleMultifactorAuthenticationHandlerTests}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@SpringBootTest(classes = BaseCasSimpleMultifactorAuthenticationTests.SharedTestConfiguration.class)
@EnableConfigurationProperties(CasConfigurationProperties.class)
@Tag("MFAProvider")
@ExtendWith(CasTestExtension.class)
class CasSimpleMultifactorAuthenticationHandlerTests {
    @Autowired
    @Qualifier("casSimpleMultifactorAuthenticationHandler")
    private AuthenticationHandler casSimpleMultifactorAuthenticationHandler;

    @Autowired
    @Qualifier(TicketRegistry.BEAN_NAME)
    private TicketRegistry ticketRegistry;

    @Autowired
    private ConfigurableApplicationContext applicationContext;

    @Autowired
    @Qualifier(TicketFactory.BEAN_NAME)
    private TicketFactory defaultTicketFactory;

    @Autowired
    private CasConfigurationProperties casProperties;

    @Autowired
    @Qualifier(CasSimpleMultifactorAuthenticationService.BEAN_NAME)
    private CasSimpleMultifactorAuthenticationService casSimpleMultifactorAuthenticationService;

    @BeforeEach
    void setup() {
        AuthenticationHolder.setCurrentAuthentication(RegisteredServiceTestUtils.getAuthentication());
    }

    @AfterEach
    void tearDown() {
        AuthenticationHolder.clear();
    }

    @Test
    void verifyFailsToFindToken() {
        val id = UUID.randomUUID().toString();
        val credential = new CasSimpleMultifactorTokenCredential(id);
        assertThrows(MultifactorAuthenticationFailedException.class,
            () -> casSimpleMultifactorAuthenticationHandler.authenticate(credential, mock(Service.class)));
    }

    @Test
    void verifyFailsPrincipal() throws Throwable {
        val factory = (CasSimpleMultifactorAuthenticationTicketFactory) defaultTicketFactory.get(CasSimpleMultifactorAuthenticationTicket.class);
        val ticket = factory.create(RegisteredServiceTestUtils.getService(), Map.of());
        ticketRegistry.addTicket(ticket);
        val credential = new CasSimpleMultifactorTokenCredential(ticket.getId());
        assertThrows(MultifactorAuthenticationFailedException.class, () -> casSimpleMultifactorAuthenticationHandler.authenticate(credential, mock(Service.class)));
        assertFalse(casSimpleMultifactorAuthenticationHandler.supports(new UsernamePasswordCredential()));
        assertFalse(casSimpleMultifactorAuthenticationHandler.supports(UsernamePasswordCredential.class));
    }

    @Test
    void verifyMismatchedPrincipal() throws Throwable {
        val principal = RegisteredServiceTestUtils.getPrincipal();
        val factory = (CasSimpleMultifactorAuthenticationTicketFactory) defaultTicketFactory.get(CasSimpleMultifactorAuthenticationTicket.class);
        val ticket = factory.create(RegisteredServiceTestUtils.getService(),
            Map.of(CasSimpleMultifactorAuthenticationConstants.PROPERTY_PRINCIPAL, principal));
        ticketRegistry.addTicket(ticket);
        AuthenticationHolder.setCurrentAuthentication(RegisteredServiceTestUtils.getAuthentication("principal2"));
        val credential = new CasSimpleMultifactorTokenCredential(ticket.getId());
        credential.setTicketId(ticket.getId());
        val error = assertThrows(MultifactorAuthenticationFailedException.class,
            () -> casSimpleMultifactorAuthenticationHandler.authenticate(credential, mock(Service.class)));
        assertFalse(error.getMessage().contains(ticket.getId()));
        assertFalse(credential.toString().contains(ticket.getId()));
        assertEquals(Credential.UNKNOWN_ID, credential.getId());
        AuthenticationHolder.clear();
    }

    @Test
    void verifyFailsExpiredToken() throws Throwable {
        val principal = RegisteredServiceTestUtils.getPrincipal();

        val factory = (CasSimpleMultifactorAuthenticationTicketFactory) defaultTicketFactory.get(CasSimpleMultifactorAuthenticationTicket.class);
        val ticket = factory.create(RegisteredServiceTestUtils.getService(),
            Map.of(CasSimpleMultifactorAuthenticationConstants.PROPERTY_PRINCIPAL, principal));
        ticketRegistry.addTicket(ticket);
        val credential = new CasSimpleMultifactorTokenCredential(ticket.getId());
        ticket.markTicketExpired();

        val handler = new CasSimpleMultifactorAuthenticationHandler(casProperties.getAuthn().getMfa().getSimple(),
            applicationContext, PrincipalFactoryUtils.newPrincipalFactory(), casSimpleMultifactorAuthenticationService,
            new DirectObjectProvider<>(mock(MultifactorAuthenticationProvider.class)), BucketConsumer.permitAll());
        assertThrows(MultifactorAuthenticationFailedException.class, () -> handler.authenticate(credential, mock(Service.class)));
    }

    @Test
    void verifySuccessfulAuthenticationWithTokenWithoutPrefix() throws Throwable {
        val principal = RegisteredServiceTestUtils.getPrincipal();
        val factory = (CasSimpleMultifactorAuthenticationTicketFactory) defaultTicketFactory.get(CasSimpleMultifactorAuthenticationTicket.class);
        val ticket = factory.create(RegisteredServiceTestUtils.getService(),
            Map.of(CasSimpleMultifactorAuthenticationConstants.PROPERTY_PRINCIPAL, principal));
        ticketRegistry.addTicket(ticket);
        val ticketIdWithoutPrefix = ticket.getId().substring(CasSimpleMultifactorAuthenticationTicket.PREFIX.length() + 1);
        val credential = new CasSimpleMultifactorTokenCredential(ticketIdWithoutPrefix);
        AuthenticationHolder.setCurrentAuthentication(RegisteredServiceTestUtils.getAuthentication(principal));
        assertNotNull(casSimpleMultifactorAuthenticationHandler.authenticate(credential, mock(Service.class)).getPrincipal());
        assertEquals(principal.getId(), credential.getId());
        assertFalse(credential.toString().contains(ticketIdWithoutPrefix));
        credential.setTicketId(ticket.getId());
        credential.clearSecrets();
        assertTrue(credential.getToken().isEmpty());
        assertNull(credential.getTicketId());
        assertEquals(principal.getId(), credential.getId());
        AuthenticationHolder.clear();
    }

    @Test
    void verifySuccessWithImpersonation() throws Throwable {
        val principal = RegisteredServiceTestUtils.getPrincipal();
        val factory = (CasSimpleMultifactorAuthenticationTicketFactory) defaultTicketFactory.get(CasSimpleMultifactorAuthenticationTicket.class);
        val ticket = factory.create(RegisteredServiceTestUtils.getService(),
            Map.of(CasSimpleMultifactorAuthenticationConstants.PROPERTY_PRINCIPAL, principal));
        ticketRegistry.addTicket(ticket);
        val ticketIdWithoutPrefix = ticket.getId().substring(CasSimpleMultifactorAuthenticationTicket.PREFIX.length() + 1);
        val credential = new CasSimpleMultifactorTokenCredential(ticketIdWithoutPrefix);

        val surrogatePrincipal = new SurrogatePrincipal(principal, RegisteredServiceTestUtils.getPrincipal("surrogate"));
        AuthenticationHolder.setCurrentAuthentication(RegisteredServiceTestUtils.getAuthentication(surrogatePrincipal));
        assertNotNull(casSimpleMultifactorAuthenticationHandler.authenticate(credential, mock(Service.class)).getPrincipal());
        AuthenticationHolder.clear();
    }

    @Nested
    @TestPropertySource(properties = {
        "cas.authn.mfa.simple.bucket4j.enabled=true",
        "cas.authn.mfa.simple.bucket4j.blocking=false",
        "cas.authn.mfa.simple.bucket4j.bandwidth[0].capacity=2",
        "cas.authn.mfa.simple.bucket4j.bandwidth[0].duration=PT1H"
    })
    class RateLimitTests {
        @Test
        void verifyWrongCodesCountTowardsRateLimit() throws Throwable {
            val throttledPrincipal = RegisteredServiceTestUtils.getPrincipal(UUID.randomUUID().toString());
            assertRefused(throttledPrincipal, UUID.randomUUID().toString());
            assertRefused(throttledPrincipal, UUID.randomUUID().toString());
            assertRefused(throttledPrincipal, createCode(throttledPrincipal));

            val principal = RegisteredServiceTestUtils.getPrincipal(UUID.randomUUID().toString());
            val code = createCode(principal);
            assertRefused(principal, UUID.randomUUID().toString());
            assertNotNull(authenticate(principal, code).getPrincipal());
        }

        private void assertRefused(final Principal principal, final String code) {
            assertThrows(MultifactorAuthenticationFailedException.class, () -> authenticate(principal, code));
        }

        private AuthenticationHandlerExecutionResult authenticate(final Principal principal, final String code) throws Throwable {
            AuthenticationHolder.setCurrentAuthentication(RegisteredServiceTestUtils.getAuthentication(principal));
            return casSimpleMultifactorAuthenticationHandler.authenticate(new CasSimpleMultifactorTokenCredential(code), mock(Service.class));
        }

        private String createCode(final Principal principal) throws Throwable {
            val factory = (CasSimpleMultifactorAuthenticationTicketFactory) defaultTicketFactory.get(CasSimpleMultifactorAuthenticationTicket.class);
            val ticket = factory.create(RegisteredServiceTestUtils.getService(),
                Map.of(CasSimpleMultifactorAuthenticationConstants.PROPERTY_PRINCIPAL, principal));
            ticketRegistry.addTicket(ticket);
            return ticket.getId();
        }
    }
}
