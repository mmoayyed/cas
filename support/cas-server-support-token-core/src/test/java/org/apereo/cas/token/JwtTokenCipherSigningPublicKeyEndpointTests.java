package org.apereo.cas.token;

import module java.base;
import org.apereo.cas.config.CasTokenCoreAutoConfiguration;
import org.apereo.cas.services.CasRegisteredService;
import org.apereo.cas.services.DefaultRegisteredServiceAccessStrategy;
import org.apereo.cas.services.DefaultRegisteredServiceExpirationPolicy;
import org.apereo.cas.services.DefaultRegisteredServiceProperty;
import org.apereo.cas.services.RegisteredServiceProperty;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.util.EncodingUtils;
import org.apereo.cas.web.report.AbstractCasEndpointTests;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.bouncycastle.util.io.pem.PemReader;
import org.jose4j.jwe.ContentEncryptionAlgorithmIdentifiers;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * This is {@link JwtTokenCipherSigningPublicKeyEndpointTests}.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@SpringBootTest(classes = {
    AbstractCasEndpointTests.SharedTestConfiguration.class,
    CasTokenCoreAutoConfiguration.class
},
    properties = {
        "management.endpoints.web.exposure.include=*",
        "management.endpoint.jwtTicketSigningPublicKey.access=UNRESTRICTED"
    })
@Tag("ActuatorEndpoint")
@ExtendWith(CasTestExtension.class)
class JwtTokenCipherSigningPublicKeyEndpointTests extends AbstractCasEndpointTests {
    @Test
    void verifyOperationWithoutService() throws Throwable {
        mockMvc.perform(get("/actuator/jwtTicketSigningPublicKey")
                .param("service", StringUtils.EMPTY)
                .accept(MediaType.TEXT_PLAIN))
            .andExpect(status().isOk())
            .andExpect(content().string(StringUtils.EMPTY));
    }

    @Test
    void verifyOperationByService() throws Throwable {
        val service = RegisteredServiceTestUtils.getService("https://publickey.service");
        val registeredService = RegisteredServiceTestUtils.getRegisteredService(service.getId());

        val signingKey = new DefaultRegisteredServiceProperty();
        signingKey.addValue("classpath:/jwtRS256.key");
        registeredService.getProperties().put(
            RegisteredServiceProperty.RegisteredServiceProperties.TOKEN_AS_SERVICE_TICKET_SIGNING_KEY.getPropertyName(), signingKey);
        servicesManager.save(registeredService);
        val publicKey = mockMvc.perform(get("/actuator/jwtTicketSigningPublicKey")
                .param("service", service.getId())
                .accept(MediaType.TEXT_PLAIN))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertNotNull(publicKey);
        try (val r = new PemReader(new StringReader(publicKey))) {
            assertNotNull(r.readPemObject());
        }
    }

    @Test
    void verifyOperationById() throws Throwable {
        val service = RegisteredServiceTestUtils.getService("https://publickey-by-id.service");
        val registeredService = RegisteredServiceTestUtils.getRegisteredService(service.getId());
        val signingKey = new DefaultRegisteredServiceProperty();
        signingKey.addValue("classpath:/jwtRS256.key");
        registeredService.getProperties().put(
            RegisteredServiceProperty.RegisteredServiceProperties.TOKEN_AS_SERVICE_TICKET_SIGNING_KEY.getPropertyName(), signingKey);
        val saved = servicesManager.save(registeredService);
        val byId = mockMvc.perform(get("/actuator/jwtTicketSigningPublicKey")
                .param("id", String.valueOf(saved.getId()))
                .accept(MediaType.TEXT_PLAIN))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        val byService = mockMvc.perform(get("/actuator/jwtTicketSigningPublicKey")
                .param("service", service.getId())
                .accept(MediaType.TEXT_PLAIN))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertTrue(byId.contains("BEGIN PUBLIC KEY"));
        assertEquals(byService, byId);
    }
    @Test
    void verifyUnknownIdIsRefused() throws Throwable {
        mockMvc.perform(get("/actuator/jwtTicketSigningPublicKey")
                .param("id", String.valueOf(Long.MAX_VALUE - 7))
                .accept(MediaType.TEXT_PLAIN))
            .andExpect(status().isForbidden())
            .andExpect(content().string(JwtTokenCipherSigningPublicKeyEndpoint.REFUSED_APPLICATION));
    }

    @Test
    void verifyDisabledApplicationIsRefused() throws Throwable {
        val registeredService = signingService("https://publickey-disabled.example.org/" + UUID.randomUUID());
        registeredService.setAccessStrategy(new DefaultRegisteredServiceAccessStrategy(false, true));
        val saved = servicesManager.save(registeredService);
        mockMvc.perform(get("/actuator/jwtTicketSigningPublicKey")
                .param("id", String.valueOf(saved.getId()))
                .accept(MediaType.TEXT_PLAIN))
            .andExpect(status().isForbidden())
            .andExpect(content().string(JwtTokenCipherSigningPublicKeyEndpoint.REFUSED_APPLICATION));
    }

    @Test
    void verifyExpiredApplicationIsRefused() throws Throwable {
        val registeredService = signingService("https://publickey-expired.example.org/" + UUID.randomUUID());
        registeredService.setExpirationPolicy(new DefaultRegisteredServiceExpirationPolicy(false,
            ZonedDateTime.now(Clock.systemUTC()).minusDays(1)));
        val saved = servicesManager.save(registeredService);
        mockMvc.perform(get("/actuator/jwtTicketSigningPublicKey")
                .param("id", String.valueOf(saved.getId()))
                .accept(MediaType.TEXT_PLAIN))
            .andExpect(status().isForbidden())
            .andExpect(content().string(JwtTokenCipherSigningPublicKeyEndpoint.REFUSED_APPLICATION));
    }

    @Test
    void verifyEncryptionKeyOnly() throws Throwable {
        val registeredService = RegisteredServiceTestUtils.getRegisteredService("https://publickey-encryption.example.org/" + UUID.randomUUID());
        registeredService.getProperties().put(
            RegisteredServiceProperty.RegisteredServiceProperties.TOKEN_AS_SERVICE_TICKET_ENCRYPTION_KEY.getPropertyName(),
            new DefaultRegisteredServiceProperty(EncodingUtils.generateJsonWebKey(256)));
        registeredService.getProperties().put(
            RegisteredServiceProperty.RegisteredServiceProperties.TOKEN_AS_SERVICE_TICKET_ENCRYPTION_ALG.getPropertyName(),
            new DefaultRegisteredServiceProperty(ContentEncryptionAlgorithmIdentifiers.AES_128_CBC_HMAC_SHA_256));
        val saved = servicesManager.save(registeredService);
        mockMvc.perform(get("/actuator/jwtTicketSigningPublicKey")
                .param("id", String.valueOf(saved.getId()))
                .accept(MediaType.TEXT_PLAIN))
            .andExpect(status().isOk())
            .andExpect(content().string(StringUtils.EMPTY));
    }

    @Test
    void verifyServiceWinsOverId() throws Throwable {
        val disabled = signingService("https://publickey-other.example.org/" + UUID.randomUUID());
        disabled.setAccessStrategy(new DefaultRegisteredServiceAccessStrategy(false, true));
        val other = servicesManager.save(disabled);
        val serviceId = "https://publickey-wins.example.org/" + UUID.randomUUID();
        servicesManager.save(signingService(serviceId));
        val byService = mockMvc.perform(get("/actuator/jwtTicketSigningPublicKey")
                .param("service", serviceId)
                .accept(MediaType.TEXT_PLAIN))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        val both = mockMvc.perform(get("/actuator/jwtTicketSigningPublicKey")
                .param("service", serviceId)
                .param("id", String.valueOf(other.getId()))
                .accept(MediaType.TEXT_PLAIN))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertTrue(both.contains("BEGIN PUBLIC KEY"));
        assertEquals(byService, both);
    }

    private static CasRegisteredService signingService(final String serviceId) {
        val registeredService = RegisteredServiceTestUtils.getRegisteredService(serviceId);
        registeredService.getProperties().put(
            RegisteredServiceProperty.RegisteredServiceProperties.TOKEN_AS_SERVICE_TICKET_SIGNING_KEY.getPropertyName(),
            new DefaultRegisteredServiceProperty("classpath:/jwtRS256.key"));
        return registeredService;
    }
}
