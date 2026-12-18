package org.apereo.cas.support.oauth.web.response.callback;

import module java.base;
import org.apereo.cas.AbstractOAuth20Tests;
import org.apereo.cas.mock.MockTicketGrantingTicket;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.support.oauth.web.response.OAuth20AuthorizationRequest;
import org.apereo.cas.support.oauth.web.response.accesstoken.ext.AccessTokenRequestContext;
import org.apereo.cas.ticket.code.OAuth20Code;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.view.RedirectView;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link OAuth20AuthorizationCodeAuthorizationResponseBuilderTests}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@Tag("OAuth")
class OAuth20AuthorizationCodeAuthorizationResponseBuilderTests extends AbstractOAuth20Tests {
    private static final String STATE = UUID.randomUUID().toString();

    private static final String NONCE = UUID.randomUUID().toString();

    @Test
    void verifyOperation() throws Throwable {
        val registeredService = getRegisteredService("example", CLIENT_SECRET, new LinkedHashSet<>());
        servicesManager.save(registeredService);

        val attributes = new HashMap<String, List<Object>>();
        attributes.put(OAuth20Constants.STATE, List.of(STATE));
        attributes.put(OAuth20Constants.NONCE, List.of(NONCE));
        val authentication = RegisteredServiceTestUtils.getAuthentication(
            RegisteredServiceTestUtils.getPrincipal("casuser"), attributes);
        val holder = AccessTokenRequestContext.builder()
            .clientId(registeredService.getClientId())
            .authentication(authentication)
            .registeredService(registeredService)
            .responseType(OAuth20ResponseTypes.CODE)
            .ticketGrantingTicket(new MockTicketGrantingTicket(authentication))
            .service(RegisteredServiceTestUtils.getService("example"))
            .resources(Set.of("https://api.example.org/"))
            .redirectUri("https://github.com/apereo/cas")
            .build();

        val mv = oauthAuthorizationCodeResponseBuilder.build(holder);
        assertInstanceOf(RedirectView.class, mv.getView());
        assertTrue(mv.getModel().containsKey(OAuth20Constants.CODE));
        assertTrue(mv.getModel().containsKey(OAuth20Constants.STATE));
        assertTrue(mv.getModel().containsKey(OAuth20Constants.NONCE));

        val code = mv.getModel().get(OAuth20Constants.CODE).toString();
        val issuedCode = ticketRegistry.getTicket(code, OAuth20Code.class);
        assertNotNull(issuedCode);
        assertEquals(List.of(holder.getRedirectUri()), issuedCode.getAuthentication().getAttributes().get(OAuth20Constants.REDIRECT_URI));
        assertFalse(authentication.getAttributes().containsKey(OAuth20Constants.REDIRECT_URI));
        assertEquals(Set.of("https://api.example.org/"), issuedCode.getResources());

        val authzRequest = OAuth20AuthorizationRequest.builder()
            .responseType(OAuth20ResponseTypes.CODE.getType())
            .clientId(holder.getClientId())
            .build();
        assertTrue(oauthAuthorizationCodeResponseBuilder.supports(authzRequest));
    }

    /**
     * A pushed authorization request of a public client is refused unless it carries a code challenge made with S256.
     */
    @Test
    void verifyPushedRequestOfPublicClientNeedsS256CodeChallenge() {
        val publicClient = getRegisteredService("example", CLIENT_SECRET, new LinkedHashSet<>());
        publicClient.setClientSecrets(new ArrayList<>());
        val withoutChallenge = AccessTokenRequestContext.builder()
            .clientId(publicClient.getClientId())
            .registeredService(publicClient)
            .responseType(OAuth20ResponseTypes.CODE)
            .build();
        assertEquals(OAuth20Constants.INVALID_REQUEST,
            oauthAuthorizationCodeResponseBuilder.verifyPushedAuthorizationRequest(withoutChallenge).orElseThrow().get(OAuth20Constants.ERROR));
        val withChallenge = withoutChallenge
            .withCodeChallenge("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM")
            .withCodeChallengeMethod("S256");
        assertTrue(oauthAuthorizationCodeResponseBuilder.verifyPushedAuthorizationRequest(withChallenge).isEmpty());
        val confidential = getRegisteredService("example", CLIENT_SECRET, new LinkedHashSet<>());
        assertTrue(oauthAuthorizationCodeResponseBuilder.verifyPushedAuthorizationRequest(withoutChallenge.withRegisteredService(confidential)).isEmpty());
    }
}
