package org.apereo.cas.qr.authentication;

import module java.base;
import org.apereo.cas.audit.spi.principal.DefaultAuditPrincipalIdProvider;
import org.apereo.cas.audit.spi.principal.DefaultAuditPrincipalResolver;
import org.apereo.cas.audit.spi.resource.CredentialsAsFirstParameterResourceResolver;
import org.apereo.cas.authentication.AuthenticationHandler;
import org.apereo.cas.authentication.AuthenticationManager;
import org.apereo.cas.authentication.AuthenticationServiceSelectionPlan;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.model.core.audit.AuditEngineProperties;
import org.apereo.cas.mock.MockTicketGrantingTicket;
import org.apereo.cas.qr.BaseQRAuthenticationTokenValidatorServiceTests;
import org.apereo.cas.qr.QRAuthenticationConstants;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.token.JwtBuilder;
import org.apereo.cas.util.DateTimeUtils;
import org.apereo.cas.web.flow.CasWebflowCredentialProvider;
import lombok.val;
import org.apereo.inspektr.audit.AuditTrailManager;
import org.aspectj.lang.JoinPoint;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link QRAuthenticationTokenAuthenticationHandlerTests}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@Tag("AuthenticationHandler")
@SpringBootTest(classes = BaseQRAuthenticationTokenValidatorServiceTests.SharedTestConfiguration.class)
@ExtendWith(CasTestExtension.class)
class QRAuthenticationTokenAuthenticationHandlerTests {
    @Autowired
    @Qualifier("qrAuthenticationTokenAuthenticationHandler")
    private AuthenticationHandler qrAuthenticationTokenAuthenticationHandler;

    @Autowired
    @Qualifier(JwtBuilder.TICKET_JWT_BUILDER_BEAN_NAME)
    private JwtBuilder jwtBuilder;

    @Autowired
    @Qualifier(TicketRegistry.BEAN_NAME)
    private TicketRegistry ticketRegistry;

    @Autowired
    private CasConfigurationProperties casProperties;

    @Autowired
    @Qualifier(AuthenticationManager.BEAN_NAME)
    private AuthenticationManager authenticationManager;

    @Autowired
    @Qualifier("qrAuthenticationDeviceRepository")
    private QRAuthenticationDeviceRepository qrAuthenticationDeviceRepository;

    @BeforeEach
    void beforeEach() {
        qrAuthenticationDeviceRepository.removeAll();
    }


    @Test
    void verifySupports() {
        val credential = new QRAuthenticationTokenCredential("token", UUID.randomUUID().toString());
        assertTrue(qrAuthenticationTokenAuthenticationHandler.supports(credential));
        assertTrue(qrAuthenticationTokenAuthenticationHandler.supports(QRAuthenticationTokenCredential.class));
    }

    @Test
    void verifyOperation() throws Throwable {
        assertNotNull(qrAuthenticationTokenAuthenticationHandler);

        val tgt = new MockTicketGrantingTicket("casuser");
        ticketRegistry.addTicket(tgt);

        val deviceId = UUID.randomUUID().toString();
        qrAuthenticationDeviceRepository.authorizeDeviceFor(deviceId, tgt.getAuthentication().getPrincipal().getId());

        val payload = JwtBuilder.JwtRequest.builder()
            .subject(tgt.getAuthentication().getPrincipal().getId())
            .jwtId(tgt.getId())
            .issuer(casProperties.getServer().getPrefix())
            .serviceAudience(Set.of("https://example.com/normal/"))
            .validUntilDate(DateTimeUtils.dateOf(LocalDate.now(Clock.systemUTC()).plusDays(1)))
            .attributes(Map.of(QRAuthenticationConstants.QR_AUTHENTICATION_DEVICE_ID, List.of(deviceId)))
            .build();
        val jwt = jwtBuilder.build(payload);
        val credential = new QRAuthenticationTokenCredential(jwt, deviceId);
        val result = qrAuthenticationTokenAuthenticationHandler.authenticate(credential, mock(Service.class));
        assertEquals(tgt.getAuthentication().getPrincipal().getId(), result.getPrincipal().getId());
    }

    @Test
    void verifyTokenIsNeverLoggedOrAudited() throws Throwable {
        val tgt = new MockTicketGrantingTicket("casuser");
        ticketRegistry.addTicket(tgt);
        val deviceId = UUID.randomUUID().toString();
        qrAuthenticationDeviceRepository.authorizeDeviceFor(deviceId, tgt.getAuthentication().getPrincipal().getId());
        val jwt = buildToken(tgt, deviceId);

        val credential = new QRAuthenticationTokenCredential(jwt, deviceId);
        assertEquals(deviceId, credential.getId());
        assertEquals(deviceId, credential.getCredentialMetadata().getId());
        assertFalse(credential.toString().contains(jwt));
        assertFalse(AuditTrailManager.AuditFormats.JSON.serialize(credential).contains(jwt));

        val transaction = CoreAuthenticationTestUtils.getAuthenticationTransactionFactory().newTransaction(credential);
        val joinPoint = mock(JoinPoint.class);
        when(joinPoint.getArgs()).thenReturn(new Object[]{transaction});
        val principalResolver = new DefaultAuditPrincipalResolver(new DefaultAuditPrincipalIdProvider(), mock(CasWebflowCredentialProvider.class));
        assertEquals(deviceId, principalResolver.resolveFrom(joinPoint, new FailedLoginException()));

        val authentication = authenticationManager.authenticate(transaction);
        assertEquals("casuser", authentication.getPrincipal().getId());
        assertEquals("casuser", principalResolver.resolveFrom(joinPoint, authentication));
        assertFalse(credential.toString().contains(jwt));
        credential.clearSecrets();
        assertTrue(credential.getToken().isEmpty());
        assertEquals("casuser", credential.getId());
        assertTrue(authentication.getCredentials().stream().noneMatch(metadata -> metadata.getId().contains(jwt)));

        for (val format : AuditEngineProperties.AuditFormatTypes.values()) {
            val resourceResolver = new CredentialsAsFirstParameterResourceResolver(mock(AuthenticationServiceSelectionPlan.class),
                new AuditEngineProperties().setAuditFormat(format));
            assertTrue(Arrays.stream(resourceResolver.resolveFrom(joinPoint, authentication)).noneMatch(resource -> resource.contains(jwt)));
        }
    }

    @Test
    void verifyFailureDoesNotCarryToken() throws Throwable {
        val tgt = new MockTicketGrantingTicket("casuser");
        ticketRegistry.addTicket(tgt);
        val deviceId = UUID.randomUUID().toString();
        val jwt = buildToken(tgt, deviceId);
        val credential = new QRAuthenticationTokenCredential(jwt, UUID.randomUUID().toString());
        val error = assertThrows(FailedLoginException.class,
            () -> qrAuthenticationTokenAuthenticationHandler.authenticate(credential, mock(Service.class)));
        assertFalse(error.getMessage().contains(jwt));
        assertEquals(credential.getDeviceId(), credential.getId());
    }

    @Test
    void verifyFailsOperation() throws Throwable {
        val tgt = new MockTicketGrantingTicket("casuser");
        ticketRegistry.addTicket(tgt);

        val payload = JwtBuilder.JwtRequest.builder()
            .subject("unknown")
            .jwtId(tgt.getId())
            .issuer(casProperties.getServer().getPrefix())
            .serviceAudience(Set.of("https://example.com/normal/"))
            .validUntilDate(DateTimeUtils.dateOf(LocalDate.now(Clock.systemUTC()).plusDays(1)))
            .build();
        val jwt = jwtBuilder.build(payload);
        val credential = new QRAuthenticationTokenCredential(jwt, UUID.randomUUID().toString());
        assertThrows(FailedLoginException.class,
            () -> qrAuthenticationTokenAuthenticationHandler.authenticate(credential, mock(Service.class)));
    }

    private String buildToken(final MockTicketGrantingTicket tgt, final String deviceId) throws Throwable {
        val payload = JwtBuilder.JwtRequest.builder()
            .subject(tgt.getAuthentication().getPrincipal().getId())
            .jwtId(tgt.getId())
            .issuer(casProperties.getServer().getPrefix())
            .serviceAudience(Set.of("https://example.com/normal/"))
            .validUntilDate(DateTimeUtils.dateOf(LocalDate.now(Clock.systemUTC()).plusDays(1)))
            .attributes(Map.of(QRAuthenticationConstants.QR_AUTHENTICATION_DEVICE_ID, List.of(deviceId)))
            .build();
        return jwtBuilder.build(payload);
    }
}
