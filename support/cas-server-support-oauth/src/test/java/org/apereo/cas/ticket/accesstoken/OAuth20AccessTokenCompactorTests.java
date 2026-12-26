package org.apereo.cas.ticket.accesstoken;

import module java.base;
import org.apereo.cas.AbstractOAuth20Tests;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.authentication.DefaultAuthenticationBuilder;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.support.oauth.services.DefaultRegisteredServiceOAuthAccessTokenExpirationPolicy;
import org.apereo.cas.ticket.registry.compact.CompactTicketAuthentication;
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
 * This is {@link OAuth20AccessTokenCompactorTests}.
 *
 * @author Misagh Moayyed
 * @since 7.1.0
 */
@Tag("OAuthToken")
class OAuth20AccessTokenCompactorTests extends AbstractOAuth20Tests {
    @Autowired
    @Qualifier("oauth20AccessTokenTicketCompactor")
    private TicketCompactor<OAuth20AccessToken> oauth20AccessTokenTicketCompactor;

    @ParameterizedTest
    @MethodSource("codeProvider")
    void verifyOperation(final Service service, final Authentication authentication,
                         final Set scopes, final String clientId, final OAuth20ResponseTypes responseType,
                         final OAuth20GrantTypes grantType)
            throws Throwable {
        val registeredService = getRegisteredService("https://code.oauth.org", clientId, "secret-at");
        servicesManager.save(registeredService);
        val token = defaultAccessTokenFactory.create(service,
            authentication, scopes, clientId, responseType, grantType);
        token.setCredentialConfigurationIds(List.of("UniversityDegreeCredential"));
        val authorizationDetails = List.of(new LinkedHashMap<String, Object>(Map.of("type", "openid_credential",
            "credential_configuration_id", "UniversityDegreeCredential",
            "credential_identifiers", List.of("UniversityDegreeCredential"))));
        token.setAuthorizationDetails(authorizationDetails);
        token.setResources(List.of("https://api.example.org/", "https://other.example.org/"));
        token.setAudience(List.of("https://backend.example.org/"));
        assertSame(OAuth20AccessToken.class, oauth20AccessTokenTicketCompactor.getTicketType());
        val compacted = oauth20AccessTokenTicketCompactor.compact(token);
        assertNotNull(compacted);
        val result = (OAuth20AccessToken) oauth20AccessTokenTicketCompactor.expand(compacted);
        assertNotNull(result);
        assertEquals(result.getClientId(), token.getClientId());
        assertEquals(result.getScopes(), token.getScopes());

        assertEquals(result.getResponseType(), token.getResponseType());
        assertEquals(result.getGrantType(), token.getGrantType());
        assertEquals(List.of("UniversityDegreeCredential"), result.getCredentialConfigurationIds());
        assertEquals(authorizationDetails, result.getAuthorizationDetails());
        assertEquals(token.getResources(), result.getResources());
        assertEquals(2, result.getResources().size());
        assertEquals(Set.of("https://backend.example.org/"), result.getAudience());
        assertEquals(result.getAuthentication().getPrincipal(), token.getAuthentication().getPrincipal());
        assertEquals(List.of("SAML2Client"), result.getAuthentication().getAttributes().get(CompactTicketAuthentication.CLIENT_NAME_ATTRIBUTE));
        assertEquals(List.of("NzbLsXh8uDCcd-6MNwXF4W_7noWXFZAfHkxZsRGC9Xs"),
            result.getAuthentication().getAttributes().get(OAuth20Constants.DPOP_CONFIRMATION));
        assertEquals(List.of("bwcK0esc3ACC3DB2Y5_lESsXE8o9ltc05O89jdN-dg2"),
            result.getAuthentication().getAttributes().get(OAuth20Constants.X509_CERTIFICATE_DIGEST));
        assertEquals(List.of("n-0S6_WzA2Mj"), result.getAuthentication().getAttributes().get(OAuth20Constants.NONCE));
        assertEquals(token.getCreationTime().toEpochSecond(), result.getCreationTime().toEpochSecond());
        assertEquals(token.getExpirationPolicy().toMaximumExpirationTime(token).toEpochSecond(),
            result.getExpirationPolicy().toMaximumExpirationTime(result).toEpochSecond());
    }

    @Test
    void verifyDelegatedTokenKeepsItsActor() throws Throwable {
        val registeredService = getRegisteredService("https://code.oauth.org", "clientid-delegated", "secret-at");
        servicesManager.save(registeredService);
        val service = RegisteredServiceTestUtils.getService("https://code.oauth.org");
        val actor = new LinkedHashMap<String, Object>();
        actor.put(OAuth20Constants.CLAIM_SUB, "app03");
        actor.put(OAuth20Constants.CLAIM_ACT, new LinkedHashMap<String, Object>(Map.of(OAuth20Constants.CLAIM_SUB, "app02")));
        val delegated = DefaultAuthenticationBuilder.newInstance(RegisteredServiceTestUtils.getAuthentication("casuser"))
            .addAttribute(OAuth20Constants.CLAIM_ACT, actor)
            .build();
        val token = defaultAccessTokenFactory.create(service, delegated, Set.of("read"), "clientid-delegated",
            OAuth20ResponseTypes.NONE, OAuth20GrantTypes.TOKEN_EXCHANGE);
        val compacted = oauth20AccessTokenTicketCompactor.compact(token);
        val result = (OAuth20AccessToken) oauth20AccessTokenTicketCompactor.expand(compacted);
        assertEquals(List.of(actor), result.getAuthentication().getAttributes().get(OAuth20Constants.CLAIM_ACT));
        assertEquals("casuser", result.getAuthentication().getPrincipal().getId());

        val plain = defaultAccessTokenFactory.create(service, RegisteredServiceTestUtils.getAuthentication("casuser"),
            Set.of("read"), "clientid-delegated", OAuth20ResponseTypes.NONE, OAuth20GrantTypes.TOKEN_EXCHANGE);
        val plainCompacted = oauth20AccessTokenTicketCompactor.compact(plain);
        assertEquals(CompactTicketCodec.decode(compacted).size() - 1, CompactTicketCodec.decode(plainCompacted).size());
        val plainResult = (OAuth20AccessToken) oauth20AccessTokenTicketCompactor.expand(plainCompacted);
        assertFalse(plainResult.getAuthentication().containsAttribute(OAuth20Constants.CLAIM_ACT));

        assertThrows(IllegalArgumentException.class, () -> oauth20AccessTokenTicketCompactor.expand(compacted + "2:{}1:x"));
    }

    /**
     * The claims requested with the {@code claims} parameter survive the compact form, with or without the actor of a
     * token exchange before them: the ID token and user info are released by the claims of the access token read back
     * from its compact form.
     *
     * @throws Throwable the throwable
     */
    @Test
    void verifyRequestedClaimsAreKept() throws Throwable {
        val clientId = UUID.randomUUID().toString();
        servicesManager.save(getRegisteredService("https://code.oauth.org", clientId, "secret-at"));
        val service = RegisteredServiceTestUtils.getService("https://code.oauth.org");
        val claims = requestedClaims();
        val token = defaultAccessTokenFactory.create(service, RegisteredServiceTestUtils.getAuthentication("casuser"), null,
            Set.of("openid"), Set.of(), null, clientId, claims, OAuth20ResponseTypes.CODE, OAuth20GrantTypes.AUTHORIZATION_CODE);
        val result = (OAuth20AccessToken) oauth20AccessTokenTicketCompactor.expand(oauth20AccessTokenTicketCompactor.compact(token));
        assertEquals(claims, result.getClaims());
        assertFalse(result.getAuthentication().containsAttribute(OAuth20Constants.CLAIM_ACT));

        val actor = new LinkedHashMap<String, Object>(Map.of(OAuth20Constants.CLAIM_SUB, "app02"));
        val delegated = DefaultAuthenticationBuilder.newInstance(RegisteredServiceTestUtils.getAuthentication("casuser"))
            .addAttribute(OAuth20Constants.CLAIM_ACT, actor)
            .build();
        val delegatedToken = defaultAccessTokenFactory.create(service, delegated, null, Set.of("openid"), Set.of(), null, clientId,
            claims, OAuth20ResponseTypes.NONE, OAuth20GrantTypes.TOKEN_EXCHANGE);
        val delegatedResult = (OAuth20AccessToken) oauth20AccessTokenTicketCompactor.expand(
            oauth20AccessTokenTicketCompactor.compact(delegatedToken));
        assertEquals(claims, delegatedResult.getClaims());
        assertEquals(List.of(actor), delegatedResult.getAuthentication().getAttributes().get(OAuth20Constants.CLAIM_ACT));
    }

    /**
     * Expanding a stateless access token rebuilds a token that was counted when it was issued: the maximum number of
     * active access tokens of its client is not checked again, even when the client holds as many as it may.
     *
     * @throws Throwable the throwable
     */
    @Test
    void verifyExpandIgnoresActiveTokenLimit() throws Throwable {
        val clientId = UUID.randomUUID().toString();
        val registeredService = getRegisteredService("https://code.oauth.org", clientId, "secret-at");
        registeredService.setAccessTokenExpirationPolicy(new DefaultRegisteredServiceOAuthAccessTokenExpirationPolicy("PT10S", "PT10S", 1));
        servicesManager.save(registeredService);
        val service = RegisteredServiceTestUtils.getService("https://code.oauth.org");
        val token = defaultAccessTokenFactory.create(service, RegisteredServiceTestUtils.getAuthentication("casuser"), null,
            Set.of("openid"), Set.of(), null, clientId, new HashMap<>(), OAuth20ResponseTypes.CODE, OAuth20GrantTypes.AUTHORIZATION_CODE);
        ticketRegistry.addTicket(token);
        assertThrows(IllegalArgumentException.class, () -> defaultAccessTokenFactory.create(service,
            RegisteredServiceTestUtils.getAuthentication("casuser"), Set.of("openid"), clientId, OAuth20ResponseTypes.CODE,
            OAuth20GrantTypes.AUTHORIZATION_CODE));
        val result = (OAuth20AccessToken) oauth20AccessTokenTicketCompactor.expand(oauth20AccessTokenTicketCompactor.compact(token));
        assertEquals(clientId, result.getClientId());
        assertEquals(Set.of("openid"), Set.copyOf(result.getScopes()));
    }

    static Stream<Arguments> codeProvider() {
        val service = RegisteredServiceTestUtils.getService("https://code.oauth.org");
        val authentication = RegisteredServiceTestUtils.getAuthentication(RegisteredServiceTestUtils.getPrincipal("casuser"),
            new HashMap<>(Map.of(CompactTicketAuthentication.CLIENT_NAME_ATTRIBUTE, List.of("SAML2Client"),
                OAuth20Constants.DPOP_CONFIRMATION, List.of("NzbLsXh8uDCcd-6MNwXF4W_7noWXFZAfHkxZsRGC9Xs"),
                OAuth20Constants.X509_CERTIFICATE_DIGEST, List.of("bwcK0esc3ACC3DB2Y5_lESsXE8o9ltc05O89jdN-dg2"),
                OAuth20Constants.NONCE, List.of("n-0S6_WzA2Mj"))));
        return Stream.of(
            Arguments.of(service, authentication,
                Set.of("Scope1", "Scope2"), "clientid-code",
                OAuth20ResponseTypes.CODE, OAuth20GrantTypes.AUTHORIZATION_CODE)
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
