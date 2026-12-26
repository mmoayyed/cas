package org.apereo.cas.token.authentication;

import module java.base;
import org.apereo.cas.OAuth20TestUtils;
import org.apereo.cas.authentication.AuthenticationException;
import org.apereo.cas.authentication.AuthenticationHandler;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.config.CasOAuth20AutoConfiguration;
import org.apereo.cas.config.CasOidcAutoConfiguration;
import org.apereo.cas.mock.MockTicketGrantingTicket;
import org.apereo.cas.oidc.OidcConfigurationContext;
import org.apereo.cas.oidc.OidcConstants;
import org.apereo.cas.services.OidcRegisteredService;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.support.oauth.profile.DefaultOAuth20UserProfile;
import org.apereo.cas.support.oauth.services.OAuthRegisteredServiceClientSecret;
import org.apereo.cas.support.oauth.web.endpoints.OAuth20ConfigurationContext;
import org.apereo.cas.support.oauth.web.response.accesstoken.response.OAuth20JwtAccessTokenEncoder;
import org.apereo.cas.ticket.idtoken.IdTokenGenerationContext;
import org.apereo.cas.ticket.idtoken.IdTokenGeneratorService;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.DigestUtils;
import lombok.val;
import org.jose4j.jwt.JwtClaims;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.test.context.TestPropertySource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link OidcTokenAuthenticationHandlerTests}.
 *
 * @author Misagh Moayyed
 * @since 7.2.0
 */
@Tag("AuthenticationHandler")
@ImportAutoConfiguration({
    CasOAuth20AutoConfiguration.class,
    CasOidcAutoConfiguration.class
})
@TestPropertySource(properties = "cas.authn.oidc.jwks.file-system.jwks-file=file:${#systemProperties['java.io.tmpdir']}/tokenauthn.jwks")
class OidcTokenAuthenticationHandlerTests extends BaseTokenAuthenticationTests {
    @Autowired
    @Qualifier("oidcTokenAuthenticationHandler")
    private AuthenticationHandler oidcTokenAuthenticationHandler;

    @Autowired
    @Qualifier(OAuth20ConfigurationContext.BEAN_NAME)
    private OAuth20ConfigurationContext oauth20ConfigurationContext;

    @Autowired
    @Qualifier(OidcConfigurationContext.BEAN_NAME)
    private OidcConfigurationContext oidcConfigurationContext;

    @Autowired
    @Qualifier("oidcIdTokenGenerator")
    private IdTokenGeneratorService oidcIdTokenGenerator;
    
    @Test
    void verifyFailsOperation() {
        val serviceId = "https://token.example.org/%s".formatted(UUID.randomUUID().toString());
        val service = RegisteredServiceTestUtils.getService(serviceId);
        val credential = new TokenCredential(UUID.randomUUID().toString(), service);
        assertTrue(oidcTokenAuthenticationHandler.supports(credential));
        assertThrows(AuthenticationException.class, () -> oidcTokenAuthenticationHandler.authenticate(credential, service));
    }
    
    @Test
    void verifyOperation() throws Throwable {
        assertNotNull(oidcTokenAuthenticationHandler);
        val serviceId = "https://token.example.org/%s".formatted(UUID.randomUUID().toString());
        val service = RegisteredServiceTestUtils.getService(serviceId);

        val clientId = UUID.randomUUID().toString();
        val ticketGrantingTicket = new MockTicketGrantingTicket("casuser",
            CollectionUtils.wrap(
                "email", List.of("casuser@example.org"),
                "family_name", List.of("apereo")));
        val accessToken = OAuth20TestUtils.getAccessToken(ticketGrantingTicket,
            UUID.randomUUID().toString(), serviceId, clientId);
        when(accessToken.getScopes()).thenReturn(Set.of(OidcConstants.StandardScopes.EMAIL.getScope(),
            OidcConstants.StandardScopes.PROFILE.getScope(),
            OidcConstants.StandardScopes.OPENID.getScope()));
        ticketRegistry.addTicket(accessToken);

        val registeredService = new OidcRegisteredService();
        registeredService.setClientId(accessToken.getClientId());
        registeredService.setName("oidc-%s".formatted(UUID.randomUUID().toString()));
        registeredService.setClientSecrets(CollectionUtils.wrapList(OAuthRegisteredServiceClientSecret.withoutExpiration("secret")));
        registeredService.setJwtAccessToken(true);
        registeredService.setServiceId(serviceId);
        registeredService.setScopes(CollectionUtils.wrapSet(
            OidcConstants.StandardScopes.OPENID.getScope(),
            OidcConstants.StandardScopes.PROFILE.getScope(),
            OidcConstants.StandardScopes.EMAIL.getScope()
        ));
        servicesManager.save(registeredService);

        val encoder = OAuth20JwtAccessTokenEncoder.toEncodableCipher(oauth20ConfigurationContext, registeredService, accessToken);
        val encodedAccessToken = encoder.encode(accessToken.getId());

        val credential = new TokenCredential(encodedAccessToken, service);
        assertTrue(oidcTokenAuthenticationHandler.supports(credential));

        val result = oidcTokenAuthenticationHandler.authenticate(credential, service);
        assertEquals(result.getPrincipal(), ticketGrantingTicket.getAuthentication().getPrincipal());
    }

    @Test
    void verifyIdTokenAuthentication() throws Throwable {
        val serviceId = "https://idtoken.example.org/%s".formatted(UUID.randomUUID().toString());
        val service = RegisteredServiceTestUtils.getService(serviceId);

        val clientId = UUID.randomUUID().toString();
        val ticketGrantingTicket = new MockTicketGrantingTicket("casuser",
            CollectionUtils.wrap(
                "email", List.of("casuser@example.org"),
                "family_name", List.of("apereo")));
        val accessToken = OAuth20TestUtils.getAccessToken(ticketGrantingTicket,
            UUID.randomUUID().toString(), serviceId, clientId);
        when(accessToken.getScopes()).thenReturn(Set.of(OidcConstants.StandardScopes.EMAIL.getScope(),
            OidcConstants.StandardScopes.PROFILE.getScope(),
            OidcConstants.StandardScopes.OPENID.getScope()));
        ticketRegistry.addTicket(accessToken);

        val registeredService = new OidcRegisteredService();
        registeredService.setClientId(accessToken.getClientId());
        registeredService.setName("oidc-%s".formatted(UUID.randomUUID().toString()));
        registeredService.setClientSecrets(CollectionUtils.wrapList(OAuthRegisteredServiceClientSecret.withoutExpiration("secret")));
        registeredService.setJwtAccessToken(true);
        registeredService.setServiceId(serviceId);
        registeredService.setScopes(CollectionUtils.wrapSet(
            OidcConstants.StandardScopes.OPENID.getScope(),
            OidcConstants.StandardScopes.PROFILE.getScope(),
            OidcConstants.StandardScopes.EMAIL.getScope()
        ));
        servicesManager.save(registeredService);

        val profile = new DefaultOAuth20UserProfile(accessToken.getAuthentication().getPrincipal().getId());
        
        val idTokenContext = IdTokenGenerationContext.builder()
            .accessToken(accessToken)
            .userProfile(profile)
            .responseType(OAuth20ResponseTypes.ID_TOKEN)
            .grantType(OAuth20GrantTypes.NONE)
            .registeredService(registeredService)
            .build();
        val idToken = oidcIdTokenGenerator.generate(idTokenContext);
        assertNotNull(idToken);

        val credential = new TokenCredential(idToken.token(), service);
        assertTrue(oidcTokenAuthenticationHandler.supports(credential));

        val result = oidcTokenAuthenticationHandler.authenticate(credential, service);
        assertEquals(result.getPrincipal(), ticketGrantingTicket.getAuthentication().getPrincipal());
    }

    /**
     * The keys that sign ID tokens also sign JWT access tokens, so an access token that the ticket registry no longer has
     * must not be accepted in place of an ID token, and an ID token is not accepted once it has expired.
     */
    @Test
    void verifyExpiredIdTokensAndRevokedAccessTokensAreRefused() throws Throwable {
        val serviceId = "https://expired.example.org/%s".formatted(UUID.randomUUID().toString());
        val service = RegisteredServiceTestUtils.getService(serviceId);
        val ticketGrantingTicket = new MockTicketGrantingTicket("casuser");
        val accessToken = OAuth20TestUtils.getAccessToken(ticketGrantingTicket,
            UUID.randomUUID().toString(), serviceId, UUID.randomUUID().toString());
        when(accessToken.getScopes()).thenReturn(Set.of(OidcConstants.StandardScopes.OPENID.getScope()));
        ticketRegistry.addTicket(accessToken);

        val registeredService = new OidcRegisteredService();
        registeredService.setClientId(accessToken.getClientId());
        registeredService.setName("oidc-%s".formatted(UUID.randomUUID().toString()));
        registeredService.setJwtAccessToken(true);
        registeredService.setServiceId(serviceId);
        registeredService.setScopes(CollectionUtils.wrapSet(OidcConstants.StandardScopes.OPENID.getScope()));
        servicesManager.save(registeredService);

        val signingService = oidcConfigurationContext.getIdTokenSigningAndEncryptionService();
        val claims = new JwtClaims();
        claims.setIssuer(oidcConfigurationContext.getIssuerService().determineIssuer(Optional.of(registeredService)));
        claims.setSubject("casuser");
        claims.setJwtId(DigestUtils.sha512(ticketGrantingTicket.getId()));
        claims.setClaim(OidcConstants.CLAIM_SESSION_ID, DigestUtils.sha(claims.getJwtId()));
        claims.setStringClaim(OAuth20Constants.CLIENT_ID, registeredService.getClientId());
        claims.setExpirationTimeMinutesInTheFuture(5);
        val validToken = new TokenCredential(signingService.encode(registeredService, claims), service);
        assertEquals("casuser", oidcTokenAuthenticationHandler.authenticate(validToken, service).getPrincipal().getId());

        claims.setExpirationTimeMinutesInTheFuture(-1);
        assertRefused(signingService.encode(registeredService, claims), service);
        claims.unsetClaim(OAuth20Constants.CLAIM_EXP);
        assertRefused(signingService.encode(registeredService, claims), service);
        claims.setExpirationTimeMinutesInTheFuture(5);
        claims.setNotBeforeMinutesInThePast(-3);
        assertRefused(signingService.encode(registeredService, claims), service);

        val issuer = claims.getIssuer();
        val encodedAccessToken = OAuth20JwtAccessTokenEncoder.toEncodableCipher(
            oauth20ConfigurationContext, registeredService, accessToken, issuer).encode(accessToken.getId());
        val activeToken = new TokenCredential(encodedAccessToken, service);
        assertNotNull(oidcTokenAuthenticationHandler.authenticate(activeToken, service));
        ticketRegistry.deleteTicket(accessToken.getId());
        assertRefused(encodedAccessToken, service);
    }

    private void assertRefused(final String token, final Service service) {
        val credential = new TokenCredential(token, service);
        assertThrows(AuthenticationException.class, () -> oidcTokenAuthenticationHandler.authenticate(credential, service));
    }
}
