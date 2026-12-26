package org.apereo.cas.ticket.accesstoken;

import module java.base;
import org.apereo.cas.AbstractOAuth20Tests;
import org.apereo.cas.mock.MockTicketGrantingTicket;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.support.oauth.services.DefaultRegisteredServiceOAuthAccessTokenExpirationPolicy;
import org.apereo.cas.support.oauth.services.OAuthRegisteredService;
import org.apereo.cas.ticket.TicketGrantingTicket;
import org.apereo.cas.ticket.accesstoken.OAuth20AccessTokenExpirationPolicy.OAuthAccessTokenSovereignExpirationPolicy;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link OAuth20DefaultAccessTokenFactoryTests}.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@Tag("OAuthToken")
class OAuth20DefaultAccessTokenFactoryTests extends AbstractOAuth20Tests {

    @Nested
    @TestPropertySource(properties = "cas.ticket.track-descendant-tickets=true")
    class TrackingDescendantTicketsEnabled extends AbstractOAuth20Tests {

        @Test
        void verifyOperationCreate() throws Throwable {
            val registeredService = getRegisteredService("https://app.oauth.org", "clientid-at", "secret-at");
            registeredService.setAccessTokenExpirationPolicy(new DefaultRegisteredServiceOAuthAccessTokenExpirationPolicy("PT10S", "PT10S", 0));
            servicesManager.save(registeredService);
            val token = createAccessToken(new MockTicketGrantingTicket("casuser"), registeredService);
            assertNotNull(token);
            assertEquals(Set.of("https://api.example.org/"), token.getResources());
            assertNotNull(defaultAccessTokenFactory.get(OAuth20AccessToken.class));
        }

        @Test
        void verifyMaxActiveTokensAllowed() throws Throwable {
            val registeredService = getRegisteredService(UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
            registeredService.setAccessTokenExpirationPolicy(new DefaultRegisteredServiceOAuthAccessTokenExpirationPolicy("PT10S", "PT10S", 3));
            servicesManager.save(registeredService);

            val tgt = new MockTicketGrantingTicket("casuser");
            ticketRegistry.addTicket(tgt);
            for (var i = 0; i < 3; i++) {
                val token = createAccessToken(tgt, registeredService);
                assertNotNull(token);
                ticketRegistry.addTicket(token);
            }
            ticketRegistry.updateTicket(tgt);
            assertThrows(IllegalArgumentException.class, () -> createAccessToken(tgt, registeredService));
        }

        @Test
        void verifyOperationWithExpPolicy() throws Throwable {
            val registeredService = getRegisteredService(UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
            registeredService.setAccessTokenExpirationPolicy(new DefaultRegisteredServiceOAuthAccessTokenExpirationPolicy("PT10S", "PT10S", 0));
            servicesManager.save(registeredService);

            val tgt = new MockTicketGrantingTicket("casuser");
            ticketRegistry.addTicket(tgt);
            val token = createAccessToken(tgt, registeredService);
            assertNotNull(token);
            assertInstanceOf(OAuth20AccessTokenExpirationPolicy.class, token.getExpirationPolicy());
        }

        /**
         * The limit counts the active access tokens of the client, whether they were issued with a single sign-on
         * session or without one, as by the client credentials grant, and whatever their redirect URI; the tokens of
         * another client do not count.
         *
         * @throws Throwable the throwable
         */
        @Test
        void verifyMaxActiveTokensCountsEveryTokenOfClient() throws Throwable {
            val registeredService = getRegisteredService(UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
            registeredService.setAccessTokenExpirationPolicy(new DefaultRegisteredServiceOAuthAccessTokenExpirationPolicy("PT10S", "PT10S", 2));
            servicesManager.save(registeredService);
            ticketRegistry.addTicket(createAccessToken(null, registeredService, "https://one.example.org/cb", OAuth20GrantTypes.CLIENT_CREDENTIALS));
            ticketRegistry.addTicket(createAccessToken(null, registeredService, "https://two.example.org/cb", OAuth20GrantTypes.CLIENT_CREDENTIALS));

            val tgt = new MockTicketGrantingTicket("casuser");
            ticketRegistry.addTicket(tgt);
            assertThrows(IllegalArgumentException.class,
                () -> createAccessToken(tgt, registeredService, "https://three.example.org/cb", OAuth20GrantTypes.AUTHORIZATION_CODE));
            assertThrows(IllegalArgumentException.class,
                () -> createAccessToken(null, registeredService, "https://three.example.org/cb", OAuth20GrantTypes.CLIENT_CREDENTIALS));

            val otherService = getRegisteredService(UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
            otherService.setAccessTokenExpirationPolicy(new DefaultRegisteredServiceOAuthAccessTokenExpirationPolicy("PT10S", "PT10S", 2));
            servicesManager.save(otherService);
            assertNotNull(createAccessToken(null, otherService, "https://one.example.org/cb", OAuth20GrantTypes.CLIENT_CREDENTIALS));
        }


        /**
         * The access token that stands for the subject token of a token exchange is never issued or stored, so it is
         * created even when the client holds as many active access tokens as it may.
         *
         * @throws Throwable the throwable
         */
        @Test
        void verifySubjectTokenRepresentationIsNotCounted() throws Throwable {
            val registeredService = getRegisteredService(UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
            registeredService.setAccessTokenExpirationPolicy(new DefaultRegisteredServiceOAuthAccessTokenExpirationPolicy("PT10S", "PT10S", 1));
            servicesManager.save(registeredService);
            ticketRegistry.addTicket(createAccessToken(null, registeredService, "https://one.example.org/cb", OAuth20GrantTypes.CLIENT_CREDENTIALS));
            assertThrows(IllegalArgumentException.class,
                () -> createAccessToken(null, registeredService, "https://two.example.org/cb", OAuth20GrantTypes.TOKEN_EXCHANGE));

            val representation = defaultAccessTokenFactory.createSubjectTokenRepresentation(
                RegisteredServiceTestUtils.getService("https://two.example.org/cb"), RegisteredServiceTestUtils.getAuthentication(),
                Set.of("Scope1"), registeredService.getClientId());
            assertEquals(registeredService.getClientId(), representation.getClientId());
            assertEquals(OAuth20GrantTypes.TOKEN_EXCHANGE, representation.getGrantType());
        }

        @Test
        void verifyAccessTokenForIdTokenIsNotCounted() throws Throwable {
            val registeredService = getRegisteredService(UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
            registeredService.setAccessTokenExpirationPolicy(new DefaultRegisteredServiceOAuthAccessTokenExpirationPolicy("PT10S", "PT10S", 1));
            servicesManager.save(registeredService);

            val tgt = new MockTicketGrantingTicket("casuser");
            ticketRegistry.addTicket(tgt);
            val issued = createAccessToken(tgt, registeredService);
            ticketRegistry.addTicket(issued);
            ticketRegistry.updateTicket(tgt);
            assertEquals(1, tgt.getDescendantTickets().size());
            assertThrows(IllegalArgumentException.class, () -> createAccessToken(tgt, registeredService));

            val forIdToken = createAccessToken(tgt, registeredService, OAuth20ResponseTypes.ID_TOKEN);
            assertSame(tgt, forIdToken.getTicketGrantingTicket());
            assertEquals(1, tgt.getDescendantTickets().size());
        }

        private OAuth20AccessToken createAccessToken(
            final @Nullable TicketGrantingTicket ticketGrantingTicket,
            final OAuthRegisteredService registeredService,
            final String serviceUrl,
            final OAuth20GrantTypes grantType)
                throws Throwable {
            return defaultAccessTokenFactory.create(
                RegisteredServiceTestUtils.getService(serviceUrl),
                RegisteredServiceTestUtils.getAuthentication(),
                ticketGrantingTicket,
                Set.of("Scope1"), Set.of(), null, registeredService.getClientId(), Map.of(),
                OAuth20ResponseTypes.NONE, grantType);
        }

        private OAuth20AccessToken createAccessToken(
            final TicketGrantingTicket ticketGrantingTicket,
            final OAuthRegisteredService registeredService)
                throws Throwable {
            return createAccessToken(ticketGrantingTicket, registeredService, OAuth20ResponseTypes.CODE);
        }

        private OAuth20AccessToken createAccessToken(
            final TicketGrantingTicket ticketGrantingTicket,
            final OAuthRegisteredService registeredService,
            final OAuth20ResponseTypes responseType)
                throws Throwable {
            return defaultAccessTokenFactory.create(
                RegisteredServiceTestUtils.getService(registeredService.getServiceId()),
                RegisteredServiceTestUtils.getAuthentication(),
                ticketGrantingTicket,
                Set.of("Scope1", "Scope2"), Set.of("https://api.example.org/"), null, registeredService.getClientId(), Map.of(),
                responseType, OAuth20GrantTypes.AUTHORIZATION_CODE);
        }
    }

    @Nested
    @TestPropertySource(properties = "cas.ticket.track-descendant-tickets=false")
    class TrackingDescendantTicketsDisabled extends AbstractOAuth20Tests {

        @Test
        void verifyOperationWithExpPolicy() throws Throwable {
            val registeredService = getRegisteredService(UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
            registeredService.setAccessTokenExpirationPolicy(new DefaultRegisteredServiceOAuthAccessTokenExpirationPolicy("PT10S", "PT10S", 0));
            servicesManager.save(registeredService);

            val tgt = new MockTicketGrantingTicket("casuser");
            ticketRegistry.addTicket(tgt);
            val token = defaultAccessTokenFactory.create(
                RegisteredServiceTestUtils.getService(registeredService.getServiceId()),
                RegisteredServiceTestUtils.getAuthentication(),
                tgt,
                Set.of("Scope1", "Scope2"), null, registeredService.getClientId(), Map.of(),
                OAuth20ResponseTypes.CODE, OAuth20GrantTypes.AUTHORIZATION_CODE);
            assertNotNull(token);
            assertInstanceOf(OAuthAccessTokenSovereignExpirationPolicy.class, token.getExpirationPolicy());
        }
    }
}
