package org.apereo.cas.ticket.factory;

import module java.base;
import org.apereo.cas.authentication.AuthenticationManager;
import org.apereo.cas.authentication.DefaultAuthenticationBuilder;
import org.apereo.cas.authentication.DefaultAuthenticationHandlerExecutionResult;
import org.apereo.cas.authentication.DefaultAuthenticationTransactionFactory;
import org.apereo.cas.authentication.credential.OneTimeTokenCredential;
import org.apereo.cas.authentication.credential.RememberMeUsernamePasswordCredential;
import org.apereo.cas.authentication.credential.UsernamePasswordCredential;
import org.apereo.cas.authentication.metadata.CacheCredentialsCipherExecutor;
import org.apereo.cas.authentication.metadata.CacheCredentialsMetaDataPopulator;
import org.apereo.cas.configuration.model.core.util.EncryptionJwtCryptoProperties;
import org.apereo.cas.configuration.support.Beans;
import org.apereo.cas.services.CasRegisteredService;
import org.apereo.cas.services.DefaultRegisteredServiceTicketGrantingTicketExpirationPolicy;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.ticket.TicketGrantingTicket;
import org.apereo.cas.ticket.TicketGrantingTicketFactory;
import org.apereo.cas.util.crypto.CipherExecutor;
import com.google.common.primitives.Bytes;
import lombok.val;
import org.apache.commons.lang3.SerializationUtils;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link DefaultTicketGrantingTicketFactoryTests}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@Tag("Tickets")
class DefaultTicketGrantingTicketFactoryTests extends BaseTicketFactoryTests {

    @Test
    void verifyCredentialSecretsAreNotKept() throws Throwable {
        val code = "735291";
        val credential = new OneTimeTokenCredential(code);
        credential.setId("casuser");
        val principal = RegisteredServiceTestUtils.getPrincipal("casuser");
        val handlerName = "OneTimeTokenHandler";
        val authentication = DefaultAuthenticationBuilder.newInstance(principal)
            .addCredential(credential)
            .addSuccess(handlerName, new DefaultAuthenticationHandlerExecutionResult(handlerName, credential, principal, new ArrayList<>()))
            .build();
        val factory = (TicketGrantingTicketFactory) ticketFactory.get(TicketGrantingTicket.class);
        val tgt = factory.create(authentication, RegisteredServiceTestUtils.getService());
        assertTrue(credential.getToken().isEmpty());
        val kept = (OneTimeTokenCredential) tgt.getAuthentication().getSuccesses().get(handlerName).getCredential();
        assertTrue(kept.getToken().isEmpty());
        assertEquals("casuser", kept.getId());
        val serialized = new String(SerializationUtils.serialize(tgt), StandardCharsets.ISO_8859_1);
        assertFalse(serialized.contains(code));
    }

    /**
     * The ticket keeps the password credential of the authentication without its password, in memory and once
     * serialized, while the password ClearPass captured during the authentication stays with it as an attribute.
     */
    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void verifyPasswordIsNotKeptButClearPassAttributeIs() throws Throwable {
        val password = "Pa55-" + UUID.randomUUID();
        val credential = new RememberMeUsernamePasswordCredential();
        credential.setUsername("casuser");
        credential.assignPassword(password);
        credential.setRememberMe(true);
        val principal = RegisteredServiceTestUtils.getPrincipal("casuser");
        val handlerName = "PasswordHandler";
        val builder = DefaultAuthenticationBuilder.newInstance(principal)
            .addCredential(credential)
            .addSuccess(handlerName, new DefaultAuthenticationHandlerExecutionResult(handlerName, credential, principal, new ArrayList<>()));
        val cipher = new CacheCredentialsCipherExecutor(null, null,
            EncryptionJwtCryptoProperties.DEFAULT_CONTENT_ENCRYPTION_ALGORITHM, 512,
            EncryptionJwtCryptoProperties.DEFAULT_STRINGABLE_ENCRYPTION_KEY_SIZE);
        new CacheCredentialsMetaDataPopulator((CipherExecutor<String, String>) (CipherExecutor) cipher).populateAttributes(builder,
            new DefaultAuthenticationTransactionFactory(servicesManager).newTransaction(credential));
        val authentication = builder.build();
        val hashCode = credential.hashCode();

        val factory = (TicketGrantingTicketFactory) ticketFactory.get(TicketGrantingTicket.class);
        val tgt = factory.create(authentication, RegisteredServiceTestUtils.getService());

        val kept = (RememberMeUsernamePasswordCredential) tgt.getAuthentication().getCredentials().getFirst();
        assertEquals(0, kept.getPassword().length);
        assertEquals("casuser", kept.getId());
        assertTrue(kept.isRememberMe());
        val keptByHandler = (UsernamePasswordCredential) tgt.getAuthentication().getSuccesses().get(handlerName).getCredential();
        assertEquals(0, keptByHandler.getPassword().length);
        assertEquals(hashCode, kept.hashCode());
        val resubmitted = new RememberMeUsernamePasswordCredential(true);
        resubmitted.setUsername("casuser");
        resubmitted.assignPassword(password);
        assertEquals(resubmitted, kept);
        val serialized = SerializationUtils.serialize(tgt);
        assertEquals(-1, Bytes.indexOf(serialized, password.getBytes(StandardCharsets.UTF_16BE)));
        assertEquals(-1, Bytes.indexOf(serialized, password.getBytes(StandardCharsets.UTF_8)));
        val cached = tgt.getAuthentication().getSingleValuedAttribute(UsernamePasswordCredential.AUTHENTICATION_ATTRIBUTE_PASSWORD, String.class);
        assertEquals(password, cipher.decode(cached));
    }

    @Test
    void verifyNoExpirationPolicy() throws Throwable {
        val service = RegisteredServiceTestUtils.getService("noExpirationPolicy");
        val factory = (TicketGrantingTicketFactory) ticketFactory.get(TicketGrantingTicket.class);
        val tgt = factory.create(RegisteredServiceTestUtils.getAuthentication(), service);
        val seconds = Beans.newDuration(casProperties.getTicket().getTgt().getPrimary().getMaxTimeToLiveInSeconds()).toSeconds();
        assertEquals(seconds, tgt.getExpirationPolicy().getTimeToLive());
    }

    @Test
    void verifyExpirationPolicyPerAuthenticationAsSeconds() throws Throwable {
        val registeredService = RegisteredServiceTestUtils.getRegisteredService("someTgtExpirationPolicy", CasRegisteredService.class);
        servicesManager.save(registeredService);
        val factory = (TicketGrantingTicketFactory) ticketFactory.get(TicketGrantingTicket.class);
        val authentication = RegisteredServiceTestUtils.getAuthentication("casuser",
            Map.of(AuthenticationManager.AUTHENTICATION_SESSION_TIMEOUT_ATTRIBUTE, List.of(600)));
        val tgt = factory.create(authentication, RegisteredServiceTestUtils.getService(registeredService.getServiceId()));
        assertEquals(600, tgt.getExpirationPolicy().getTimeToLive());
    }

    @Test
    void verifyExpirationPolicyPerAuthenticationAsDuration() throws Throwable {
        val registeredService = RegisteredServiceTestUtils.getRegisteredService("durationTgtExpirationPolicy", CasRegisteredService.class);
        servicesManager.save(registeredService);
        val factory = (TicketGrantingTicketFactory) ticketFactory.get(TicketGrantingTicket.class);
        val authentication = RegisteredServiceTestUtils.getAuthentication("casuser",
            Map.of(AuthenticationManager.AUTHENTICATION_SESSION_TIMEOUT_ATTRIBUTE, List.of("PT10S")));
        val tgt = factory.create(authentication, RegisteredServiceTestUtils.getService(registeredService.getServiceId()));
        assertEquals(10, tgt.getExpirationPolicy().getTimeToLive());
    }

    @Test
    void verifyCustomExpirationPolicy() throws Throwable {
        val defaultSvc = RegisteredServiceTestUtils.getRegisteredService("customTgtExpirationPolicy", CasRegisteredService.class);
        val policy = new DefaultRegisteredServiceTicketGrantingTicketExpirationPolicy().setMaxTimeToLiveInSeconds(120);
        defaultSvc.setTicketGrantingTicketExpirationPolicy(policy);
        servicesManager.save(defaultSvc);

        val service = RegisteredServiceTestUtils.getService("customTgtExpirationPolicy");
        val factory = (TicketGrantingTicketFactory) this.ticketFactory.get(TicketGrantingTicket.class);
        val tgt = factory.create(RegisteredServiceTestUtils.getAuthentication(), service);
        assertEquals(120, tgt.getExpirationPolicy().getTimeToLive());
    }
}
