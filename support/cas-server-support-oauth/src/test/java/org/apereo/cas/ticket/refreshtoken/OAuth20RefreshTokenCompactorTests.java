package org.apereo.cas.ticket.refreshtoken;

import module java.base;
import org.apereo.cas.AbstractOAuth20Tests;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.support.oauth.services.DefaultRegisteredServiceOAuthRefreshTokenExpirationPolicy;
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
 * This is {@link OAuth20RefreshTokenCompactorTests}.
 *
 * @author Misagh Moayyed
 * @since 7.1.0
 */
@Tag("OAuthToken")
class OAuth20RefreshTokenCompactorTests extends AbstractOAuth20Tests {
    @Autowired
    @Qualifier("oauth20RefreshTokenTicketCompactor")
    private TicketCompactor<OAuth20RefreshToken> oauth20RefreshTokenTicketCompactor;

    @ParameterizedTest
    @MethodSource("codeProvider")
    void verifyOperation(final Service service, final Authentication authentication,
                         final Set scopes, final String clientId, final OAuth20ResponseTypes responseType,
                         final OAuth20GrantTypes grantType)
            throws Throwable {
        val registeredService = getRegisteredService("https://code.oauth.org", clientId, "secret-at");
        servicesManager.save(registeredService);
        val token = defaultRefreshTokenFactory.create(service, authentication, null, scopes,
            clientId, null, Map.of(), responseType, grantType);
        val authorizationDetails = List.of(new LinkedHashMap<String, Object>(Map.of("type", "openid_credential",
            "credential_configuration_id", "UniversityDegreeCredential")));
        token.setAuthorizationDetails(authorizationDetails);
        token.setResources(List.of("https://api.example.org/", "https://other.example.org/"));
        assertSame(OAuth20RefreshToken.class, oauth20RefreshTokenTicketCompactor.getTicketType());
        val compacted = oauth20RefreshTokenTicketCompactor.compact(token);
        assertNotNull(compacted);
        assertTrue(responseType == OAuth20ResponseTypes.CODE || compacted.contains(responseType.name()));
        assertTrue(grantType == OAuth20GrantTypes.AUTHORIZATION_CODE || compacted.contains(grantType.name()));
        val result = (OAuth20RefreshToken) oauth20RefreshTokenTicketCompactor.expand(compacted);
        assertNotNull(result);
        assertEquals(result.getClientId(), token.getClientId());
        assertEquals(result.getScopes(), token.getScopes());
        assertEquals(responseType, result.getResponseType());
        assertEquals(grantType, result.getGrantType());
        assertEquals(result.getAuthentication().getPrincipal(), token.getAuthentication().getPrincipal());
        assertEquals(authorizationDetails, result.getAuthorizationDetails());
        assertEquals(token.getResources(), result.getResources());
        assertEquals(2, result.getResources().size());
        assertEquals(token.getAuthentication().getAttributes().get(OAuth20Constants.DPOP_CONFIRMATION),
            result.getAuthentication().getAttributes().get(OAuth20Constants.DPOP_CONFIRMATION));
    }

    /**
     * The claims requested with the {@code claims} parameter survive the compact form, so that access tokens issued with
     * the refresh token keep releasing them.
     *
     * @throws Throwable the throwable
     */
    @Test
    void verifyRequestedClaimsAreKept() throws Throwable {
        val clientId = UUID.randomUUID().toString();
        servicesManager.save(getRegisteredService("https://code.oauth.org", clientId, "secret-at"));
        val claims = requestedClaims();
        val token = defaultRefreshTokenFactory.create(RegisteredServiceTestUtils.getService("https://code.oauth.org"),
            RegisteredServiceTestUtils.getAuthentication(), null, Set.of("openid"), clientId, null, claims,
            OAuth20ResponseTypes.CODE, OAuth20GrantTypes.AUTHORIZATION_CODE);
        val result = (OAuth20RefreshToken) oauth20RefreshTokenTicketCompactor.expand(oauth20RefreshTokenTicketCompactor.compact(token));
        assertEquals(claims, result.getClaims());
    }

    /**
     * Expanding a stateless refresh token rebuilds a token that was counted when it was issued: the maximum number of
     * active refresh tokens of its client is not checked again, even when the client holds as many as it may.
     *
     * @throws Throwable the throwable
     */
    @Test
    void verifyExpandIgnoresActiveTokenLimit() throws Throwable {
        val clientId = UUID.randomUUID().toString();
        val registeredService = getRegisteredService("https://code.oauth.org", clientId, "secret-at");
        registeredService.setRefreshTokenExpirationPolicy(new DefaultRegisteredServiceOAuthRefreshTokenExpirationPolicy("PT10S", 1));
        servicesManager.save(registeredService);
        val service = RegisteredServiceTestUtils.getService("https://code.oauth.org");
        val token = defaultRefreshTokenFactory.create(service, RegisteredServiceTestUtils.getAuthentication(), null,
            Set.of("openid"), clientId, null, new HashMap<>(), OAuth20ResponseTypes.CODE, OAuth20GrantTypes.AUTHORIZATION_CODE);
        ticketRegistry.addTicket(token);
        assertThrows(IllegalArgumentException.class, () -> defaultRefreshTokenFactory.create(service,
            RegisteredServiceTestUtils.getAuthentication(), null, Set.of("openid"), clientId, null, new HashMap<>(),
            OAuth20ResponseTypes.CODE, OAuth20GrantTypes.AUTHORIZATION_CODE));
        val result = (OAuth20RefreshToken) oauth20RefreshTokenTicketCompactor.expand(oauth20RefreshTokenTicketCompactor.compact(token));
        assertEquals(clientId, result.getClientId());
    }

    static Stream<Arguments> codeProvider() {
        val service = RegisteredServiceTestUtils.getService("https://code.oauth.org");
        val authentication = RegisteredServiceTestUtils.getAuthentication();
        return Stream.of(
            Arguments.of(service, authentication,
                Set.of("Scope1", "Scope2"), "clientid-code",
                OAuth20ResponseTypes.CODE, OAuth20GrantTypes.AUTHORIZATION_CODE),
            Arguments.of(service, RegisteredServiceTestUtils.getAuthentication("casuser",
                    Map.of(OAuth20Constants.DPOP_CONFIRMATION, List.of("NzbLsXh8uDCcd-6MNwXF4W_7noWXFZAfHkxZsRGC9Xs"))),
                Set.of("Scope1"), "clientid-dpop",
                OAuth20ResponseTypes.CODE, OAuth20GrantTypes.AUTHORIZATION_CODE),
            Arguments.of(service, authentication, Set.of("Scope1"), "clientid-rt-password",
                OAuth20ResponseTypes.TOKEN, OAuth20GrantTypes.PASSWORD),
            Arguments.of(service, authentication, Set.of("Scope1"), "clientid-rt-device",
                OAuth20ResponseTypes.DEVICE_CODE, OAuth20GrantTypes.DEVICE_CODE),
            Arguments.of(service, authentication, Set.of("Scope1"), "clientid-rt-client-credentials",
                OAuth20ResponseTypes.NONE, OAuth20GrantTypes.CLIENT_CREDENTIALS),
            Arguments.of(service, authentication, Set.of("Scope1"), "clientid-rt-refresh",
                OAuth20ResponseTypes.CODE, OAuth20GrantTypes.REFRESH_TOKEN),
            Arguments.of(service, authentication, Set.of("Scope1"), "clientid-rt-token-exchange",
                OAuth20ResponseTypes.IDTOKEN_TOKEN, OAuth20GrantTypes.TOKEN_EXCHANGE),
            Arguments.of(service, authentication, Set.of("Scope1"), "clientid-rt-ciba",
                OAuth20ResponseTypes.ID_TOKEN, OAuth20GrantTypes.CIBA)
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
