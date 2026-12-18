package org.apereo.cas.oidc.ticket;

import module java.base;
import org.apereo.cas.oidc.AbstractOidcTests;
import org.apereo.cas.oidc.OidcConstants;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.support.oauth.profile.DefaultOAuth20UserProfile;
import org.apereo.cas.support.oauth.validator.authorization.OAuth20AuthorizationRequestValidator;
import org.apereo.cas.support.oauth.web.response.accesstoken.ext.AccessTokenRequestContext;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link OidcPushedAuthorizationRequestValidatorTests}.
 *
 * @author Misagh Moayyed
 * @since 6.5.0
 */
@Tag("OIDC")
class OidcPushedAuthorizationRequestValidatorTests extends AbstractOidcTests {
    @Autowired
    @Qualifier("oidcPushedAuthorizationRequestValidator")
    private OAuth20AuthorizationRequestValidator oidcPushedAuthorizationRequestValidator;

    @Test
    void verifyOperation() throws Throwable {
        val registeredService = getOidcRegisteredService();
        val profile = new DefaultOAuth20UserProfile("casTest");
        val holder = AccessTokenRequestContext.builder()
            .clientId(registeredService.getClientId())
            .service(RegisteredServiceTestUtils.getService())
            .authentication(RegisteredServiceTestUtils.getAuthentication())
            .registeredService(registeredService)
            .grantType(OAuth20GrantTypes.AUTHORIZATION_CODE)
            .responseType(OAuth20ResponseTypes.CODE)
            .userProfile(profile)
            .build();
        val factory = (OidcPushedAuthorizationRequestFactory) defaultTicketFactory.get(OidcPushedAuthorizationRequest.class);
        val ticket = factory.create(holder);
        assertNotNull(ticket);
        ticketRegistry.addTicket(ticket);
        
        val request = new MockHttpServletRequest();
        request.addParameter(OAuth20Constants.CLIENT_ID, holder.getClientId());
        request.addParameter(OidcConstants.REQUEST_URI, ticket.getId());

        val response = new MockHttpServletResponse();
        assertTrue(oidcPushedAuthorizationRequestValidator.supports(request, response));
        assertTrue(oidcPushedAuthorizationRequestValidator.validate(request, response));
        assertEquals(0, oidcPushedAuthorizationRequestValidator.getOrder());
        assertNull(request.getAttribute(OAuth20Constants.ERROR));

        val otherClient = getOidcRegisteredService(UUID.randomUUID().toString());
        servicesManager.save(otherClient);
        val otherRequest = new MockHttpServletRequest();
        otherRequest.addParameter(OAuth20Constants.CLIENT_ID, otherClient.getClientId());
        otherRequest.addParameter(OidcConstants.REQUEST_URI, ticket.getId());
        assertFalse(oidcPushedAuthorizationRequestValidator.validate(otherRequest, response));
        assertEquals(OAuth20Constants.INVALID_REQUEST, otherRequest.getAttribute(OAuth20Constants.ERROR));
        assertEquals(Boolean.FALSE, otherRequest.getAttribute(OAuth20Constants.ERROR_WITH_CALLBACK));
        assertNull(otherRequest.getAttribute(OidcPushedAuthorizationRequest.class.getName()));
        val pushedRequest = ticketRegistry.getTicket(ticket.getId(), OidcPushedAuthorizationRequest.class);
        assertNotNull(pushedRequest);
        assertFalse(pushedRequest.isExpired());
        assertTrue(oidcPushedAuthorizationRequestValidator.validate(request, response));

        val unknownRequest = new MockHttpServletRequest();
        unknownRequest.addParameter(OAuth20Constants.CLIENT_ID, holder.getClientId());
        unknownRequest.addParameter(OidcConstants.REQUEST_URI, "urn:unknown");
        assertFalse(oidcPushedAuthorizationRequestValidator.validate(unknownRequest, response));
        assertEquals(OAuth20Constants.INVALID_REQUEST, unknownRequest.getAttribute(OAuth20Constants.ERROR));
    }
}
