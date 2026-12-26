package org.apereo.cas.ticket.code;

import module java.base;
import org.apereo.cas.AbstractOAuth20Tests;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.mock.MockTicketGrantingTicket;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.ticket.Ticket;
import org.apereo.cas.ticket.registry.compact.CompactTicketCodec;
import org.apereo.cas.ticket.registry.compact.TicketCompactor;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link OAuth20CodeCompactorTests}.
 *
 * @author Misagh Moayyed
 * @since 7.1.0
 */
@Tag("OAuthToken")
class OAuth20CodeCompactorTests extends AbstractOAuth20Tests {
    @Autowired
    @Qualifier("oauth20CodeTicketCompactor")
    private TicketCompactor<OAuth20Code> oauth20CodeTicketCompactor;

    @ParameterizedTest
    @MethodSource("codeProvider")
    void verifyOperation(final Service service, final Authentication authentication,
                         final Ticket tgt, final Set scopes, final String codeChallenge,
                         final String codeChallengeMethod,
                         final String clientId, final Map claims,
                         final OAuth20ResponseTypes responseType,
                         final OAuth20GrantTypes grantType)
            throws Throwable {
        val registeredService = getRegisteredService("https://code.oauth.org", clientId, "secret-at");
        servicesManager.save(registeredService);
        val token = defaultOAuthCodeFactory.create(service, authentication, tgt,
            scopes, codeChallenge, codeChallengeMethod, clientId,
            claims, responseType, grantType);
        val authorizationDetails = List.of(new LinkedHashMap<String, Object>(Map.of("type", "openid_credential",
            "credential_configuration_id", "UniversityDegreeCredential")));
        token.setAuthorizationDetails(authorizationDetails);
        token.setResources(List.of("https://api.example.org/", "https://other.example.org/"));
        assertSame(OAuth20Code.class, oauth20CodeTicketCompactor.getTicketType());
        val limitedCompactors = applicationContext.getBeansOfType(TicketCompactor.class).values()
            .stream().filter(compactor -> compactor.getMaximumTicketLength() > 0).toList();
        assertTrue(limitedCompactors.size() >= 5);
        limitedCompactors.forEach(compactor -> assertEquals(TicketCompactor.MAXIMUM_TICKET_LENGTH, compactor.getMaximumTicketLength()));
        val compacted = oauth20CodeTicketCompactor.compact(token);
        assertNotNull(compacted);
        assertEquals(responseType != OAuth20ResponseTypes.CODE, compacted.contains(responseType.name()));
        assertEquals(grantType != OAuth20GrantTypes.AUTHORIZATION_CODE, compacted.contains(grantType.name()));
        val result = (OAuth20Code) oauth20CodeTicketCompactor.expand(compacted);
        assertNotNull(result);
        assertEquals(result.getClientId(), token.getClientId());
        assertEquals(result.getScopes(), token.getScopes());
        assertEquals(result.getCodeChallenge(), token.getCodeChallenge());
        assertEquals(result.getCodeChallengeMethod(), token.getCodeChallengeMethod());
        assertEquals(result.getResponseType(), token.getResponseType());
        assertEquals(result.getGrantType(), token.getGrantType());
        assertEquals(result.getAuthentication().getPrincipal(), token.getAuthentication().getPrincipal());
        assertEquals(authorizationDetails, result.getAuthorizationDetails());
        assertEquals(token.getResources(), result.getResources());
        assertEquals(2, result.getResources().size());
        assertEquals(token.getAuthentication().getAttributes().get(OAuth20Constants.DPOP_JKT),
            result.getAuthentication().getAttributes().get(OAuth20Constants.DPOP_JKT));
        assertEquals(token.getAuthentication().getAttributes().get(OAuth20Constants.NONCE),
            result.getAuthentication().getAttributes().get(OAuth20Constants.NONCE));
        assertEquals(token.getAuthentication().getAttributes().get(OAuth20Constants.REDIRECT_URI),
            result.getAuthentication().getAttributes().get(OAuth20Constants.REDIRECT_URI));
    }

    /**
     * The claims an OpenID Connect request asks for with the {@code claims} parameter survive the compact form, members
     * asked for with {@code null} or with {@code essential} false included, so that the access token issued for the code
     * releases them on a stateless deployment.
     *
     * @throws Throwable the throwable
     */
    @Test
    void verifyRequestedClaimsAreKept() throws Throwable {
        val clientId = UUID.randomUUID().toString();
        servicesManager.save(getRegisteredService("https://code.oauth.org", clientId, "secret-at"));
        val claims = requestedClaims();
        val code = defaultOAuthCodeFactory.create(RegisteredServiceTestUtils.getService("https://code.oauth.org"),
            RegisteredServiceTestUtils.getAuthentication(), new MockTicketGrantingTicket("casuser"),
            Set.of("openid"), null, null, clientId, claims, OAuth20ResponseTypes.CODE, OAuth20GrantTypes.AUTHORIZATION_CODE);
        val result = (OAuth20Code) oauth20CodeTicketCompactor.expand(oauth20CodeTicketCompactor.compact(code));
        assertEquals(claims, result.getClaims());
        assertNull(result.getClaims().get("userinfo").get("email"));
        assertTrue(result.getClaims().get("userinfo").containsKey("email"));

        val withoutClaims = defaultOAuthCodeFactory.create(RegisteredServiceTestUtils.getService("https://code.oauth.org"),
            RegisteredServiceTestUtils.getAuthentication(), new MockTicketGrantingTicket("casuser"),
            Set.of("openid"), null, null, clientId, Map.of(), OAuth20ResponseTypes.CODE, OAuth20GrantTypes.AUTHORIZATION_CODE);
        val compacted = oauth20CodeTicketCompactor.compact(withoutClaims);
        assertEquals(CompactTicketCodec.decode(oauth20CodeTicketCompactor.compact(code)).size() - 1, CompactTicketCodec.decode(compacted).size());
        assertTrue(((OAuth20Code) oauth20CodeTicketCompactor.expand(compacted)).getClaims().isEmpty());
    }

    static Stream<Arguments> codeProvider() {
        val tgt = new MockTicketGrantingTicket("casuser");
        val service = RegisteredServiceTestUtils.getService("https://code.oauth.org");
        val authentication = RegisteredServiceTestUtils.getAuthentication();

        return Stream.of(
            Arguments.of(service, RegisteredServiceTestUtils.getAuthentication("casuser",
                    Map.of(OAuth20Constants.DPOP_JKT, List.of("NzbLsXh8uDCcd-6MNwXF4W_7noWXFZAfHkxZsRGC9Xs"),
                        OAuth20Constants.NONCE, List.of("n-0S6_WzA2Mj"),
                        OAuth20Constants.REDIRECT_URI, List.of("https://code.oauth.org/callback?tenant=a,b|c:d#e"))),
                tgt, Set.of("Scope1", "Scope2"), "code-challenge", "plain",
                "clientid-code", Map.of(), OAuth20ResponseTypes.CODE, OAuth20GrantTypes.AUTHORIZATION_CODE),
            Arguments.of(service, authentication,
                tgt, Set.of(), null, null,
                "clientid", Map.of(), OAuth20ResponseTypes.ID_TOKEN, OAuth20GrantTypes.CLIENT_CREDENTIALS),
            Arguments.of(service, RegisteredServiceTestUtils.getAuthentication("CN=Jane Doe,OU=Staff:Faculty,O=Example"),
                tgt, Set.of("openid,profile", "email|phone", "offline#access"), "challenge,1:2#3|4", "S256",
                "client,id:1", Map.of(), OAuth20ResponseTypes.CODE, OAuth20GrantTypes.AUTHORIZATION_CODE)
        );
    }

    private static Map<String, Map<String, Object>> requestedClaims() {
        val userInfo = new LinkedHashMap<String, Object>();
        userInfo.put("email", null);
        userInfo.put("given_name", new LinkedHashMap<String, Object>(Map.of("essential", false)));
        val idToken = new LinkedHashMap<String, Object>();
        idToken.put("acr", new LinkedHashMap<String, Object>(Map.of("values", List.of("urn:mace:incommon:iap:silver", "mfa"))));
        idToken.put("auth_time", new LinkedHashMap<String, Object>(Map.of("essential", true)));
        val claims = new LinkedHashMap<String, Map<String, Object>>();
        claims.put("userinfo", userInfo);
        claims.put("id_token", idToken);
        return claims;
    }
}
