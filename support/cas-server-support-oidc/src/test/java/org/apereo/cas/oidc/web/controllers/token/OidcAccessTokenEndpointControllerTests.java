package org.apereo.cas.oidc.web.controllers.token;

import module java.base;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.authentication.DefaultAuthenticationBuilder;
import org.apereo.cas.oidc.AbstractOidcTests;
import org.apereo.cas.oidc.OidcConstants;
import org.apereo.cas.oidc.web.OidcAccessTokenResponseGenerator;
import org.apereo.cas.services.DefaultRegisteredServiceAccessStrategy;
import org.apereo.cas.services.DefaultRegisteredServiceUsernameProvider;
import org.apereo.cas.services.OidcRegisteredService;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.support.oauth.OAuth20ClientAuthenticationMethods;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.support.oauth.OAuth20TokenExchangeTypes;
import org.apereo.cas.support.oauth.profile.DefaultOAuth20UserProfile;
import org.apereo.cas.support.oauth.services.DefaultRegisteredServiceOAuthTokenExchangePolicy;
import org.apereo.cas.support.oauth.util.OAuth20Utils;
import org.apereo.cas.ticket.TicketGrantingTicket;
import org.apereo.cas.ticket.TicketGrantingTicketImpl;
import org.apereo.cas.ticket.accesstoken.OAuth20AccessToken;
import org.apereo.cas.ticket.expiration.TimeoutExpirationPolicy;
import org.apereo.cas.ticket.idtoken.IdTokenGenerationContext;
import org.apereo.cas.ticket.refreshtoken.OAuth20RefreshToken;
import org.apereo.cas.ticket.refreshtoken.OAuth20RefreshTokenFactory;
import org.apereo.cas.token.JwtBuilder;
import org.apereo.cas.util.EncodingUtils;
import org.apereo.cas.util.crypto.CertUtils;
import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.JWTParser;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.oauth2.sdk.dpop.DefaultDPoPProofFactory;
import com.nimbusds.oauth2.sdk.token.DPoPAccessToken;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.hc.core5.http.HttpHeaders;
import org.jose4j.keys.AesKey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.security.cert.X509Certificate;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * This is {@link OidcAccessTokenEndpointControllerTests}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@Tag("OIDCWeb")
class OidcAccessTokenEndpointControllerTests {

    @Nested
    @TestPropertySource(properties = {
        "cas.authn.oidc.core.accepted-issuers-pattern=.*",
        "cas.authn.oauth.trusted-issuers[0].issuer=" + MvcTests.TRUSTED_ISSUER,
        "cas.authn.oauth.trusted-issuers[0].jwks=classpath:trusted-issuer-jwks.json"
    })
    class MvcTests extends AbstractOidcTests {
        private static final String TRUSTED_ISSUER = "https://idp.example.org";

        private static final String TRUSTED_ISSUER_KEY_ID = "trusted-issuer";

        private MockMvc mvc;

        @BeforeEach
        void setup() {
            mvc = MockMvcBuilders
                .webAppContextSetup(applicationContext)
                .apply(springSecurity())
                .defaultRequest(post("/")
                    .contextPath("/cas")
                    .header("Host", "sso.example.org")
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_PLAIN)
                    .contentType(MediaType.APPLICATION_JSON)
                )
                .build();
        }

        @Test
        void verifyClientCredentialsWithPrivateJWT() throws Throwable {
            val key = EncodingUtils.generateJsonWebKey(512);
            val registeredService = getOidcRegisteredService(UUID.randomUUID().toString());
            registeredService.setEncryptIdToken(false);
            registeredService.setJwks(key);
            registeredService.setTokenEndpointAuthenticationMethod(OAuth20ClientAuthenticationMethods.PRIVATE_KEY_JWT.getType());

            val audience = casProperties.getAuthn().getOidc().getCore().getIssuer();
            val claims = getClaims(registeredService.getClientId(),
                registeredService.getClientId(),
                registeredService.getClientId(),
                audience);
            registeredService.setSupportedGrantTypes(Set.of(OAuth20GrantTypes.CLIENT_CREDENTIALS.getType()));
            servicesManager.save(registeredService);

            val jwt = new String(EncodingUtils.signJwsHMACSha512(new AesKey(key.getBytes(StandardCharsets.UTF_8)),
                claims.toJson().getBytes(StandardCharsets.UTF_8), Map.of()), StandardCharsets.UTF_8);

            mvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.ACCESS_TOKEN_URL)
                    .secure(true)
                    .queryParam(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                    .queryParam(OAuth20Constants.CLIENT_ASSERTION_TYPE, OAuth20Constants.CLIENT_ASSERTION_TYPE_JWT_BEARER)
                    .queryParam(OAuth20Constants.CLIENT_ASSERTION, jwt)
                    .queryParam(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.CLIENT_CREDENTIALS.name()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access_token").exists())
                .andReturn();
        }

        /**
         * A client whose grant types leave out the JWT bearer grant, as for a client registered from a client ID metadata
         * document, cannot exchange an assertion for tokens of the user it names.
         */
        @Test
        void verifyJwtBearerGrantRefusedForClientWithoutIt() throws Throwable {
            val registeredService = getOidcRegisteredService(UUID.randomUUID().toString());
            registeredService.setSupportedGrantTypes(new HashSet<>(Set.of(OAuth20GrantTypes.AUTHORIZATION_CODE.getType(),
                OAuth20GrantTypes.REFRESH_TOKEN.getType())));
            servicesManager.save(registeredService);
            val claims = JWTClaimsSet.parse(Map.of(OAuth20Constants.CLIENT_ID, registeredService.getClientId(),
                OAuth20Constants.CLAIM_SUB, "casuser"));
            mvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                    .secure(true)
                    .queryParam(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.JWT_BEARER.getType())
                    .queryParam(OAuth20Constants.ASSERTION, new PlainJWT(claims).serialize()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.UNAUTHORIZED_CLIENT))
                .andExpect(jsonPath("$.access_token").doesNotExist());
        }

        @Test
        void verifyClientCredentialsWithFormPost() throws Throwable {
            val registeredService = getOidcRegisteredService(UUID.randomUUID().toString());
            registeredService.setEncryptIdToken(false);
            registeredService.setJwtAccessToken(true);
            registeredService.setSupportedGrantTypes(Set.of(OAuth20GrantTypes.CLIENT_CREDENTIALS.getType()));
            registeredService.setTokenEndpointAuthenticationMethod(OAuth20ClientAuthenticationMethods.CLIENT_SECRET_POST.getType());
            servicesManager.save(registeredService);
            mvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                    .secure(true)
                    .param(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                    .param(OAuth20Constants.CLIENT_SECRET, registeredService.getClientSecrets().getFirst().getValue())
                    .queryParam(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.CLIENT_CREDENTIALS.name()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access_token").exists())
                .andReturn();
        }

        @Test
        void verifyClientCredentialsWithTlsEnabled() throws Throwable {
            val registeredService = getOidcRegisteredService(UUID.randomUUID().toString());
            registeredService.setEncryptIdToken(false);
            registeredService.setJwtAccessToken(true);
            registeredService.setSupportedGrantTypes(Set.of(OAuth20GrantTypes.CLIENT_CREDENTIALS.getType()));
            registeredService.setTokenEndpointAuthenticationMethod(OAuth20ClientAuthenticationMethods.TLS_CLIENT_AUTH.getType());
            registeredService.setTlsClientAuthSubjectDn("CN=apereo.org,OU=CAS,O=Apereo,L=Gilbert,ST=AZ,C=US");
            servicesManager.save(registeredService);
            val certificate = CertUtils.readCertificate(new ClassPathResource("RSA1024x509Cert.pem").getInputStream());
            mvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                    .secure(true)
                    .queryParam(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                    .queryParam(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.CLIENT_CREDENTIALS.name())
                    .requestAttr("jakarta.servlet.request.X509Certificate", new X509Certificate[]{certificate}))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access_token").exists())
                .andReturn();
        }

        @Test
        void verifyExchangeAccessTokenWithActorTokenIdToken() throws Throwable {
            val registeredService = getOidcRegisteredService(UUID.randomUUID().toString());
            registeredService.setSupportedGrantTypes(Set.of(OAuth20GrantTypes.TOKEN_EXCHANGE.getType()));
            val tokenExchangePolicy = new DefaultRegisteredServiceOAuthTokenExchangePolicy()
                .setAllowedActorTokenTypes(Set.of(OAuth20TokenExchangeTypes.ID_TOKEN.getType()))
                .setAllowedTokenTypes(Set.of(OAuth20TokenExchangeTypes.JWT.getType()));
            registeredService.setTokenExchangePolicy(tokenExchangePolicy);
            servicesManager.save(registeredService);

            val accessToken = getAccessToken(registeredService.getClientId());
            ticketRegistry.addTicket(accessToken);
            
            val userProfile = new DefaultOAuth20UserProfile("casuser");
            userProfile.addAttributes((Map) RegisteredServiceTestUtils.getTestAttributes());
            
            val idTokenContext = IdTokenGenerationContext.builder()
                .accessToken(accessToken)
                .userProfile(userProfile)
                .responseType(OAuth20ResponseTypes.CODE)
                .grantType(OAuth20GrantTypes.AUTHORIZATION_CODE)
                .registeredService(registeredService)
                .build();
            val idToken = oidcIdTokenGenerator.generate(idTokenContext);
            
            val resource = "https://api.example.org/%s".formatted(UUID.randomUUID().toString());
            val result = mvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                    .secure(true)
                    .param(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                    .param(OAuth20Constants.CLIENT_SECRET, registeredService.getClientSecrets().getFirst().getValue())
                    .queryParam(OAuth20Constants.RESOURCE, resource)
                    .queryParam(OAuth20Constants.SUBJECT_TOKEN, accessToken.getId())
                    .queryParam(OAuth20Constants.ACTOR_TOKEN, idToken.token())
                    .queryParam(OAuth20Constants.ACTOR_TOKEN_TYPE, OAuth20TokenExchangeTypes.ID_TOKEN.getType())
                    .queryParam(OAuth20Constants.SCOPE, OidcConstants.StandardScopes.OPENID.getScope()
                        + ' ' + OidcConstants.StandardScopes.EMAIL.getScope())
                    .queryParam(OAuth20Constants.SUBJECT_TOKEN_TYPE, OAuth20TokenExchangeTypes.ACCESS_TOKEN.getType())
                    .queryParam(OAuth20Constants.REQUESTED_TOKEN_TYPE, OAuth20TokenExchangeTypes.JWT.getType())
                    .queryParam(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.TOKEN_EXCHANGE.getType())
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access_token").exists())
                .andReturn();

            val json = result.getResponse().getContentAsString();
            val accessTokenAsJwt = JsonPath.read(json, "$.access_token");
            val claims = JwtBuilder.parse(accessTokenAsJwt.toString());
            assertNotNull(claims);
            assertTrue(claims.getClaims().containsKey(OAuth20Constants.CLAIM_ACT));
        }

        @Test
        void verifyExchangeAccessTokenWithIdToken() throws Throwable {
            val registeredService = getOidcRegisteredService(UUID.randomUUID().toString());
            registeredService.setSupportedGrantTypes(Set.of(OAuth20GrantTypes.TOKEN_EXCHANGE.getType()));
            val tokenExchangePolicy = new DefaultRegisteredServiceOAuthTokenExchangePolicy()
                .setAllowedTokenTypes(Set.of(OAuth20TokenExchangeTypes.ID_TOKEN.getType()));
            registeredService.setTokenExchangePolicy(tokenExchangePolicy);
            servicesManager.save(registeredService);

            val accessToken = getAccessToken(registeredService.getClientId());
            ticketRegistry.addTicket(accessToken);

            val resource = "https://api.example.org/%s".formatted(UUID.randomUUID().toString());
            mvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                    .secure(true)
                    .param(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                    .param(OAuth20Constants.CLIENT_SECRET, registeredService.getClientSecrets().getFirst().getValue())
                    .queryParam(OAuth20Constants.RESOURCE, resource)
                    .queryParam(OAuth20Constants.SUBJECT_TOKEN, accessToken.getId())
                    .queryParam(OAuth20Constants.SCOPE, OidcConstants.StandardScopes.OPENID.getScope()
                        + ' ' + OidcConstants.StandardScopes.EMAIL.getScope())
                    .queryParam(OAuth20Constants.SUBJECT_TOKEN_TYPE, OAuth20TokenExchangeTypes.ACCESS_TOKEN.getType())
                    .queryParam(OAuth20Constants.REQUESTED_TOKEN_TYPE, OAuth20TokenExchangeTypes.ID_TOKEN.getType())
                    .queryParam(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.TOKEN_EXCHANGE.getType()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id_token").doesNotExist())
                .andExpect(jsonPath("$.access_token").exists())
                .andExpect(jsonPath("$.token_type").value(OAuth20Constants.TOKEN_TYPE_NOT_APPLICABLE))
                .andExpect(jsonPath("$.issued_token_type").value(OAuth20TokenExchangeTypes.ID_TOKEN.getType()))
                .andExpect(jsonPath("$.expires_in").exists())
                .andReturn();

            mvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                    .secure(true)
                    .param(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                    .param(OAuth20Constants.CLIENT_SECRET, registeredService.getClientSecrets().getFirst().getValue())
                    .queryParam(OAuth20Constants.RESOURCE, resource)
                    .queryParam(OAuth20Constants.SUBJECT_TOKEN, accessToken.getId())
                    .queryParam(OAuth20Constants.SCOPE, OidcConstants.StandardScopes.EMAIL.getScope())
                    .queryParam(OAuth20Constants.SUBJECT_TOKEN_TYPE, OAuth20TokenExchangeTypes.ACCESS_TOKEN.getType())
                    .queryParam(OAuth20Constants.REQUESTED_TOKEN_TYPE, OAuth20TokenExchangeTypes.ID_TOKEN.getType())
                    .queryParam(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.TOKEN_EXCHANGE.getType()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_REQUEST))
                .andExpect(jsonPath("$.access_token").doesNotExist());
        }

        @Test
        void verifyExchangeIdTokenRequiresDeviceSecret() throws Throwable {
            val registeredService = getOidcRegisteredService(UUID.randomUUID().toString());
            registeredService.setEncryptIdToken(false);
            registeredService.setSupportedGrantTypes(Set.of(OAuth20GrantTypes.TOKEN_EXCHANGE.getType()));
            servicesManager.save(registeredService);

            val accessToken = getAccessToken(registeredService.getClientId(), Set.of(
                OidcConstants.StandardScopes.OPENID.getScope(), OidcConstants.StandardScopes.DEVICE_SSO.getScope()));
            ticketRegistry.addTicket(accessToken.getTicketGrantingTicket());
            ticketRegistry.addTicket(accessToken);
            val idToken = oidcIdTokenGenerator.generate(IdTokenGenerationContext.builder()
                .accessToken(accessToken)
                .userProfile(new DefaultOAuth20UserProfile("casuser"))
                .responseType(OAuth20ResponseTypes.CODE)
                .grantType(OAuth20GrantTypes.AUTHORIZATION_CODE)
                .registeredService(registeredService)
                .build());

            mvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                    .secure(true)
                    .param(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                    .param(OAuth20Constants.CLIENT_SECRET, registeredService.getClientSecrets().getFirst().getValue())
                    .queryParam(OAuth20Constants.SUBJECT_TOKEN, idToken.token())
                    .queryParam(OAuth20Constants.SUBJECT_TOKEN_TYPE, OAuth20TokenExchangeTypes.ID_TOKEN.getType())
                    .queryParam(OAuth20Constants.SCOPE, OidcConstants.StandardScopes.OPENID.getScope())
                    .queryParam(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.TOKEN_EXCHANGE.getType()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_REQUEST))
                .andExpect(jsonPath("$.access_token").doesNotExist());

            val issuer = oidcIssuerService.determineIssuer(Optional.empty());
            val nativeSsoExchange = post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                .secure(true)
                .param(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                .param(OAuth20Constants.CLIENT_SECRET, registeredService.getClientSecrets().getFirst().getValue())
                .queryParam(OAuth20Constants.SUBJECT_TOKEN, idToken.token())
                .queryParam(OAuth20Constants.SUBJECT_TOKEN_TYPE, OAuth20TokenExchangeTypes.ID_TOKEN.getType())
                .queryParam(OAuth20Constants.ACTOR_TOKEN, idToken.deviceSecret())
                .queryParam(OAuth20Constants.ACTOR_TOKEN_TYPE, OAuth20TokenExchangeTypes.DEVICE_SECRET.getType())
                .queryParam(OAuth20Constants.AUDIENCE, issuer)
                .queryParam(OAuth20Constants.SCOPE, OidcConstants.StandardScopes.OPENID.getScope())
                .queryParam(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.TOKEN_EXCHANGE.getType());
            mvc.perform(nativeSsoExchange)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INTERACTION_REQUIRED))
                .andExpect(jsonPath("$.access_token").doesNotExist());

            registeredService.setBypassApprovalPrompt(true);
            registeredService.setGenerateRefreshToken(true);
            registeredService.setJwtAccessToken(false);
            servicesManager.save(registeredService);
            val result = mvc.perform(nativeSsoExchange)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access_token").exists())
                .andExpect(jsonPath("$.refresh_token").exists())
                .andExpect(jsonPath("$.id_token").exists())
                .andExpect(jsonPath("$.token_type").value(OAuth20Constants.TOKEN_TYPE_BEARER))
                .andExpect(jsonPath("$.issued_token_type").value(OAuth20TokenExchangeTypes.ACCESS_TOKEN.getType()))
                .andReturn();
            val exchangedToken = OAuth20Utils.resolveAccessToken(ticketRegistry, oidcAccessTokenJwtBuilder,
                JsonPath.read(result.getResponse().getContentAsString(), "$.access_token").toString());
            assertFalse(exchangedToken.getAuthentication().containsAttribute(OAuth20Constants.CLAIM_ACT));
            assertFalse(exchangedToken.getAudience().contains(issuer));
        }

        @Test
        void verifyRefreshKeepsValidDeviceSecret() throws Throwable {
            val registeredService = getOidcRegisteredService(UUID.randomUUID().toString());
            registeredService.setEncryptIdToken(false);
            registeredService.setSupportedGrantTypes(Set.of(OAuth20GrantTypes.TOKEN_EXCHANGE.getType()));
            registeredService.setBypassApprovalPrompt(true);
            registeredService.setJwtAccessToken(false);
            servicesManager.save(registeredService);

            val accessToken = getAccessToken(registeredService.getClientId(), Set.of(
                OidcConstants.StandardScopes.OPENID.getScope(), OidcConstants.StandardScopes.DEVICE_SSO.getScope()));
            ticketRegistry.addTicket(accessToken.getTicketGrantingTicket());
            ticketRegistry.addTicket(accessToken);
            val idTokenContext = IdTokenGenerationContext.builder()
                .accessToken(accessToken)
                .userProfile(new DefaultOAuth20UserProfile("casuser"))
                .responseType(OAuth20ResponseTypes.CODE)
                .grantType(OAuth20GrantTypes.AUTHORIZATION_CODE)
                .registeredService(registeredService)
                .build();
            val codeIdToken = oidcIdTokenGenerator.generate(idTokenContext);
            val deviceSecret = codeIdToken.deviceSecret();
            assertFalse(deviceSecret.isBlank());

            val refreshContext = idTokenContext.withGrantType(OAuth20GrantTypes.REFRESH_TOKEN).withResponseType(OAuth20ResponseTypes.NONE);
            val refreshedIdToken = oidcIdTokenGenerator.generate(refreshContext.withDeviceSecret(deviceSecret));
            assertTrue(refreshedIdToken.deviceSecret().isBlank());
            assertEquals(codeIdToken.claims().getStringClaimValue(OidcConstants.DS_HASH),
                refreshedIdToken.claims().getStringClaimValue(OidcConstants.DS_HASH));
            assertTrue(refreshedIdToken.claims().hasClaim(OidcConstants.CLAIM_SESSION_REF));

            val otherAccessToken = getAccessToken(registeredService.getClientId(), Set.of(
                OidcConstants.StandardScopes.OPENID.getScope(), OidcConstants.StandardScopes.DEVICE_SSO.getScope()));
            ticketRegistry.addTicket(otherAccessToken.getTicketGrantingTicket());
            val otherSessionDeviceSecret = oidcIdTokenGenerator.generate(idTokenContext.withAccessToken(otherAccessToken)).deviceSecret();
            assertFalse(otherSessionDeviceSecret.isBlank());

            for (val presented : Arrays.asList(otherSessionDeviceSecret, "ODS-" + UUID.randomUUID(), null)) {
                val reissued = oidcIdTokenGenerator.generate(refreshContext.withDeviceSecret(presented));
                assertFalse(reissued.deviceSecret().isBlank());
                assertNotEquals(deviceSecret, reissued.deviceSecret());
                assertNotEquals(codeIdToken.claims().getStringClaimValue(OidcConstants.DS_HASH),
                    reissued.claims().getStringClaimValue(OidcConstants.DS_HASH));
            }

            mvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                    .secure(true)
                    .param(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                    .param(OAuth20Constants.CLIENT_SECRET, registeredService.getClientSecrets().getFirst().getValue())
                    .queryParam(OAuth20Constants.SUBJECT_TOKEN, refreshedIdToken.token())
                    .queryParam(OAuth20Constants.SUBJECT_TOKEN_TYPE, OAuth20TokenExchangeTypes.ID_TOKEN.getType())
                    .queryParam(OAuth20Constants.ACTOR_TOKEN, deviceSecret)
                    .queryParam(OAuth20Constants.ACTOR_TOKEN_TYPE, OAuth20TokenExchangeTypes.DEVICE_SECRET.getType())
                    .queryParam(OAuth20Constants.AUDIENCE, oidcIssuerService.determineIssuer(Optional.empty()))
                    .queryParam(OAuth20Constants.SCOPE, OidcConstants.StandardScopes.OPENID.getScope())
                    .queryParam(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.TOKEN_EXCHANGE.getType()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access_token").exists());
        }

        @Test
        void verifyIdentityAssertionGrant() throws Throwable {
            val audience = "https://as.example.org/" + UUID.randomUUID();
            val registeredService = getOidcRegisteredService(UUID.randomUUID().toString());
            registeredService.setEncryptIdToken(false);
            registeredService.setGenerateRefreshToken(true);
            registeredService.setJwtAccessToken(true);
            registeredService.setSupportedGrantTypes(Set.of(OAuth20GrantTypes.AUTHORIZATION_CODE.getType(),
                OAuth20GrantTypes.REFRESH_TOKEN.getType(), OAuth20GrantTypes.TOKEN_EXCHANGE.getType()));
            val otherService = getOidcRegisteredService(UUID.randomUUID().toString());
            otherService.setEncryptIdToken(false);
            servicesManager.save(otherService);
            val tokenExchangePolicy = new DefaultRegisteredServiceOAuthTokenExchangePolicy()
                .setAllowRefreshTokenSubject(true)
                .setAllowedSubjectClientIds(Set.of(otherService.getClientId()))
                .setIdJagAudiences(new HashMap<>(Map.of(audience, "remote-client")))
                .setIdJagAllowedScopes(new HashMap<>(Map.of(audience, new ArrayList<>(List.of("chat\\..+")))));
            registeredService.setTokenExchangePolicy(tokenExchangePolicy);
            servicesManager.save(registeredService);

            val ticketGrantingTicket = new TicketGrantingTicketImpl(UUID.randomUUID().toString(),
                RegisteredServiceTestUtils.getAuthentication(), new TimeoutExpirationPolicy(60));
            ticketRegistry.addTicket(ticketGrantingTicket);
            val code = addCode(ticketGrantingTicket, registeredService);
            val tokens = mvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                    .secure(true)
                    .param(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                    .param(OAuth20Constants.CLIENT_SECRET, registeredService.getClientSecrets().getFirst().getValue())
                    .queryParam(OAuth20Constants.SCOPE, OidcConstants.StandardScopes.OPENID.getScope())
                    .queryParam(OAuth20Constants.CODE, code.getId())
                    .queryParam(OAuth20Constants.REDIRECT_URI, "https://oauth.example.org")
                    .queryParam(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.AUTHORIZATION_CODE.getType()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
            val idToken = JsonPath.read(tokens, "$.id_token").toString();
            val subjects = Map.of(
                idToken, OAuth20TokenExchangeTypes.ID_TOKEN.getType(),
                JsonPath.read(tokens, "$.refresh_token").toString(), OAuth20TokenExchangeTypes.REFRESH_TOKEN.getType());

            for (val subject : subjects.entrySet()) {
                val result = mvc.perform(identityAssertionGrantRequest(registeredService, subject.getKey(), subject.getValue(), audience)
                        .queryParam(OAuth20Constants.RESOURCE, "https://api.example.org/files")
                        .queryParam(OAuth20Constants.SCOPE, "chat.read files.read"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.issued_token_type").value(OAuth20TokenExchangeTypes.ID_JAG.getType()))
                    .andExpect(jsonPath("$.token_type").value(OAuth20Constants.TOKEN_TYPE_NOT_APPLICABLE))
                    .andExpect(jsonPath("$.scope").value("chat.read"))
                    .andExpect(jsonPath("$.expires_in").exists())
                    .andExpect(jsonPath("$.refresh_token").doesNotExist())
                    .andExpect(jsonPath("$.id_token").doesNotExist())
                    .andReturn();
                val identityAssertionGrant = JsonPath.read(result.getResponse().getContentAsString(), "$.access_token").toString();
                assertEquals(OidcAccessTokenResponseGenerator.ID_JAG_MEDIA_TYPE, JwtBuilder.parseHeader(identityAssertionGrant).getType().getType());
                val claims = oidcTokenSigningAndEncryptionService.decode(identityAssertionGrant, Optional.of(registeredService));
                assertEquals(ticketGrantingTicket.getAuthentication().getPrincipal().getId(), claims.getSubject());
                assertEquals(List.of(audience), claims.getAudience());
                assertEquals("remote-client", claims.getStringClaimValue(OAuth20Constants.CLIENT_ID));
                assertEquals("chat.read", claims.getStringClaimValue(OAuth20Constants.SCOPE));
                assertEquals("https://api.example.org/files", claims.getStringClaimValue(OAuth20Constants.RESOURCE));
                assertTrue(claims.getExpirationTime().getValue() - claims.getIssuedAt().getValue() <= 300);
                assertTrue(claims.hasClaim(OidcConstants.CLAIM_AUTH_TIME));
                assertFalse(claims.hasClaim("cnf"));
            }

            val ecJwk = new ECKeyGenerator(Curve.P_256).keyID(UUID.randomUUID().toString()).generate();
            val dpopProof = new DefaultDPoPProofFactory(ecJwk, JWSAlgorithm.ES256).createDPoPJWT(HttpMethod.POST.name(),
                new URI("https://sso.example.org/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL));
            val boundResult = mvc.perform(identityAssertionGrantRequest(registeredService, idToken, OAuth20TokenExchangeTypes.ID_TOKEN.getType(), audience)
                    .with(withHttpRequestProcessor())
                    .header(OAuth20Constants.DPOP, dpopProof.serialize()))
                .andExpect(status().isOk())
                .andReturn();
            val boundClaims = oidcTokenSigningAndEncryptionService.decode(
                JsonPath.read(boundResult.getResponse().getContentAsString(), "$.access_token").toString(), Optional.of(registeredService));
            assertEquals(ecJwk.computeThumbprint().toString(), ((Map<?, ?>) boundClaims.getClaimValue("cnf")).get("jkt"));

            tokenExchangePolicy.setMaxTimeToLive("PT1M");
            servicesManager.save(registeredService);
            val cappedResult = mvc.perform(identityAssertionGrantRequest(registeredService, idToken, OAuth20TokenExchangeTypes.ID_TOKEN.getType(), audience))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expires_in").value(lessThanOrEqualTo(60)))
                .andReturn();
            val cappedClaims = oidcTokenSigningAndEncryptionService.decode(
                JsonPath.read(cappedResult.getResponse().getContentAsString(), "$.access_token").toString(), Optional.of(registeredService));
            assertTrue(cappedClaims.getExpirationTime().getValue() - cappedClaims.getIssuedAt().getValue() <= 60);
            tokenExchangePolicy.setMaxTimeToLive(null);
            servicesManager.save(registeredService);

            mvc.perform(identityAssertionGrantRequest(registeredService, JsonPath.read(tokens, "$.access_token").toString(),
                    OAuth20TokenExchangeTypes.ACCESS_TOKEN.getType(), audience))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_REQUEST));
            mvc.perform(identityAssertionGrantRequest(registeredService, idToken, OAuth20TokenExchangeTypes.ID_TOKEN.getType(), audience)
                    .queryParam(OAuth20Constants.AUDIENCE, "https://other.example.org"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_REQUEST));
            mvc.perform(identityAssertionGrantRequest(registeredService, idToken, OAuth20TokenExchangeTypes.ID_TOKEN.getType(),
                    "https://other.example.org"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_TARGET));
            mvc.perform(identityAssertionGrantRequest(registeredService, idToken, OAuth20TokenExchangeTypes.ID_TOKEN.getType(), audience)
                    .queryParam(OAuth20Constants.ACTOR_TOKEN, idToken)
                    .queryParam(OAuth20Constants.ACTOR_TOKEN_TYPE, OAuth20TokenExchangeTypes.ID_TOKEN.getType()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_REQUEST));
            mvc.perform(identityAssertionGrantRequest(registeredService, idToken, OAuth20TokenExchangeTypes.ID_TOKEN.getType(), audience)
                    .queryParam(OAuth20Constants.SCOPE, "files.read"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_SCOPE));

            mvc.perform(identityAssertionGrantRequest(registeredService, JsonPath.read(tokens, "$.access_token").toString(),
                    OAuth20TokenExchangeTypes.ID_TOKEN.getType(), audience))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_REQUEST));

            val otherAccessToken = getAccessToken(otherService.getClientId(), Set.of(OidcConstants.StandardScopes.OPENID.getScope()));
            ticketRegistry.addTicket(otherAccessToken.getTicketGrantingTicket());
            val otherIdToken = oidcIdTokenGenerator.generate(IdTokenGenerationContext.builder()
                .accessToken(otherAccessToken)
                .userProfile(new DefaultOAuth20UserProfile("casuser"))
                .responseType(OAuth20ResponseTypes.CODE)
                .grantType(OAuth20GrantTypes.AUTHORIZATION_CODE)
                .registeredService(otherService)
                .build());
            mvc.perform(identityAssertionGrantRequest(registeredService, otherIdToken.token(), OAuth20TokenExchangeTypes.ID_TOKEN.getType(), audience))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_REQUEST));

            ticketRegistry.addTicket(otherAccessToken);
            val exchangedIdToken = mvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                    .secure(true)
                    .param(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                    .param(OAuth20Constants.CLIENT_SECRET, registeredService.getClientSecrets().getFirst().getValue())
                    .queryParam(OAuth20Constants.SUBJECT_TOKEN, otherAccessToken.getId())
                    .queryParam(OAuth20Constants.SUBJECT_TOKEN_TYPE, OAuth20TokenExchangeTypes.ACCESS_TOKEN.getType())
                    .queryParam(OAuth20Constants.REQUESTED_TOKEN_TYPE, OAuth20TokenExchangeTypes.ID_TOKEN.getType())
                    .queryParam(OAuth20Constants.SCOPE, OidcConstants.StandardScopes.OPENID.getScope())
                    .queryParam(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.TOKEN_EXCHANGE.getType()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.issued_token_type").value(OAuth20TokenExchangeTypes.ID_TOKEN.getType()))
                .andReturn();
            val crossClientResult = mvc.perform(identityAssertionGrantRequest(registeredService,
                    JsonPath.read(exchangedIdToken.getResponse().getContentAsString(), "$.access_token").toString(),
                    OAuth20TokenExchangeTypes.ID_TOKEN.getType(), audience)
                    .param(OAuth20Constants.SCOPE, "chat.read+write"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scope").value("chat.read+write"))
                .andReturn();
            val crossClientClaims = oidcTokenSigningAndEncryptionService.decode(
                JsonPath.read(crossClientResult.getResponse().getContentAsString(), "$.access_token").toString(), Optional.of(registeredService));
            assertEquals(((TicketGrantingTicket) otherAccessToken.getTicketGrantingTicket()).getAuthentication().getPrincipal().getId(),
                crossClientClaims.getSubject());
            assertEquals("chat.read+write", crossClientClaims.getStringClaimValue(OAuth20Constants.SCOPE));

            val expiredClaims = oidcTokenSigningAndEncryptionService.decode(idToken, Optional.of(registeredService));
            expiredClaims.setExpirationTimeMinutesInTheFuture(-5);
            mvc.perform(identityAssertionGrantRequest(registeredService, oidcTokenSigningAndEncryptionService.encode(registeredService, expiredClaims),
                    OAuth20TokenExchangeTypes.ID_TOKEN.getType(), audience))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_REQUEST));

            val shortLivedClaims = oidcTokenSigningAndEncryptionService.decode(idToken, Optional.of(registeredService));
            shortLivedClaims.setExpirationTimeMinutesInTheFuture(1);
            val shortLivedResult = mvc.perform(identityAssertionGrantRequest(registeredService,
                    oidcTokenSigningAndEncryptionService.encode(registeredService, shortLivedClaims), OAuth20TokenExchangeTypes.ID_TOKEN.getType(), audience))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expires_in").value(lessThanOrEqualTo(60)))
                .andReturn();
            val shortLivedGrant = oidcTokenSigningAndEncryptionService.decode(
                JsonPath.read(shortLivedResult.getResponse().getContentAsString(), "$.access_token").toString(), Optional.of(registeredService));
            assertTrue(shortLivedGrant.getExpirationTime().getValue() <= shortLivedClaims.getExpirationTime().getValue());

            val delegatedClaims = oidcTokenSigningAndEncryptionService.decode(idToken, Optional.of(registeredService));
            delegatedClaims.setClaim(OAuth20Constants.CLAIM_ACT, Map.of(OAuth20Constants.CLAIM_SUB, "actor"));
            mvc.perform(identityAssertionGrantRequest(registeredService, oidcTokenSigningAndEncryptionService.encode(registeredService, delegatedClaims),
                    OAuth20TokenExchangeTypes.ID_TOKEN.getType(), audience))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_REQUEST));

            val refreshToken = ticketRegistry.getTicket(JsonPath.read(tokens, "$.refresh_token").toString(), OAuth20RefreshToken.class);
            val delegatedAuthentication = DefaultAuthenticationBuilder.newInstance(refreshToken.getAuthentication())
                .addAttribute(OAuth20Constants.CLAIM_ACT, Map.of(OAuth20Constants.CLAIM_SUB, "actor"))
                .build();
            val delegatedRefreshToken = ((OAuth20RefreshTokenFactory) defaultTicketFactory.get(OAuth20RefreshToken.class))
                .create(refreshToken.getService(), delegatedAuthentication, refreshToken.getTicketGrantingTicket(), refreshToken.getScopes(),
                    registeredService.getClientId(), StringUtils.EMPTY, new HashMap<>(), OAuth20ResponseTypes.CODE, OAuth20GrantTypes.AUTHORIZATION_CODE);
            ticketRegistry.addTicket(delegatedRefreshToken);
            mvc.perform(identityAssertionGrantRequest(registeredService, delegatedRefreshToken.getId(),
                    OAuth20TokenExchangeTypes.REFRESH_TOKEN.getType(), audience))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_REQUEST));

            val publicService = getOidcRegisteredService(UUID.randomUUID().toString());
            publicService.setEncryptIdToken(false);
            publicService.setClientSecrets(new ArrayList<>());
            publicService.setSupportedGrantTypes(Set.of(OAuth20GrantTypes.TOKEN_EXCHANGE.getType()));
            publicService.setTokenExchangePolicy(registeredService.getTokenExchangePolicy());
            servicesManager.save(publicService);
            val publicAccessToken = getAccessToken(publicService.getClientId(), Set.of(OidcConstants.StandardScopes.OPENID.getScope()));
            ticketRegistry.addTicket(publicAccessToken.getTicketGrantingTicket());
            val publicIdToken = oidcIdTokenGenerator.generate(IdTokenGenerationContext.builder()
                .accessToken(publicAccessToken)
                .userProfile(new DefaultOAuth20UserProfile("casuser"))
                .responseType(OAuth20ResponseTypes.CODE)
                .grantType(OAuth20GrantTypes.AUTHORIZATION_CODE)
                .registeredService(publicService)
                .build());
            mvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                    .secure(true)
                    .param(OAuth20Constants.CLIENT_ID, publicService.getClientId())
                    .queryParam(OAuth20Constants.SUBJECT_TOKEN, publicIdToken.token())
                    .queryParam(OAuth20Constants.SUBJECT_TOKEN_TYPE, OAuth20TokenExchangeTypes.ID_TOKEN.getType())
                    .queryParam(OAuth20Constants.REQUESTED_TOKEN_TYPE, OAuth20TokenExchangeTypes.ID_JAG.getType())
                    .queryParam(OAuth20Constants.AUDIENCE, audience)
                    .queryParam(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.TOKEN_EXCHANGE.getType()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.access_token").doesNotExist());

            val tokenEndpointAuthenticationMethod = registeredService.getTokenEndpointAuthenticationMethod();
            registeredService.setTokenEndpointAuthenticationMethod(OAuth20ClientAuthenticationMethods.TLS_CLIENT_AUTH.getType());
            registeredService.setTlsClientAuthSubjectDn("CN=apereo.org,OU=CAS,O=Apereo,L=Gilbert,ST=AZ,C=US");
            servicesManager.save(registeredService);
            val certificate = CertUtils.readCertificate(new ClassPathResource("RSA1024x509Cert.pem").getInputStream());
            val certificateBoundResult = mvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                    .secure(true)
                    .param(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                    .queryParam(OAuth20Constants.SUBJECT_TOKEN, idToken)
                    .queryParam(OAuth20Constants.SUBJECT_TOKEN_TYPE, OAuth20TokenExchangeTypes.ID_TOKEN.getType())
                    .queryParam(OAuth20Constants.REQUESTED_TOKEN_TYPE, OAuth20TokenExchangeTypes.ID_JAG.getType())
                    .queryParam(OAuth20Constants.AUDIENCE, audience)
                    .queryParam(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.TOKEN_EXCHANGE.getType())
                    .requestAttr("jakarta.servlet.request.X509Certificate", new X509Certificate[]{certificate}))
                .andExpect(status().isOk())
                .andReturn();
            val certificateBoundClaims = oidcTokenSigningAndEncryptionService.decode(
                JsonPath.read(certificateBoundResult.getResponse().getContentAsString(), "$.access_token").toString(), Optional.of(registeredService));
            val certificateConfirmation = (Map<?, ?>) certificateBoundClaims.getClaimValue("cnf");
            assertEquals(OAuth20Utils.computeCertificateThumbprint(certificate), certificateConfirmation.get("x5t#S256"));
            assertFalse(certificateConfirmation.containsKey("jkt"));
            registeredService.setTokenEndpointAuthenticationMethod(tokenEndpointAuthenticationMethod);
            registeredService.setTlsClientAuthSubjectDn(null);
            servicesManager.save(registeredService);

            val usernameProvider = new DefaultRegisteredServiceUsernameProvider();
            usernameProvider.setCanonicalizationMode("UPPER");
            registeredService.setUsernameAttributeProvider(usernameProvider);
            servicesManager.save(registeredService);
            mvc.perform(identityAssertionGrantRequest(registeredService, idToken, OAuth20TokenExchangeTypes.ID_TOKEN.getType(), audience))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_REQUEST));
            registeredService.setUsernameAttributeProvider(new DefaultRegisteredServiceUsernameProvider());
            servicesManager.save(registeredService);
            mvc.perform(identityAssertionGrantRequest(registeredService, idToken, OAuth20TokenExchangeTypes.ID_TOKEN.getType(), audience))
                .andExpect(status().isOk());

            ticketRegistry.deleteTicket(ticketGrantingTicket.getId());
            mvc.perform(identityAssertionGrantRequest(registeredService, idToken, OAuth20TokenExchangeTypes.ID_TOKEN.getType(), audience))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_REQUEST));
        }

        @Test
        void verifyOutsideSubjectTokenExchange() throws Throwable {
            val registeredService = getOidcRegisteredService(UUID.randomUUID().toString());
            registeredService.setEncryptIdToken(false);
            registeredService.setGenerateRefreshToken(true);
            registeredService.setSupportedGrantTypes(Set.of(OAuth20GrantTypes.TOKEN_EXCHANGE.getType(), OAuth20GrantTypes.REFRESH_TOKEN.getType()));
            val tokenExchangePolicy = new DefaultRegisteredServiceOAuthTokenExchangePolicy();
            registeredService.setTokenExchangePolicy(tokenExchangePolicy);
            servicesManager.save(registeredService);
            val issuer = oidcIssuerService.determineIssuer(Optional.empty());
            val subjectToken = signOutsideToken(JOSEObjectType.JWT, outsideClaims(issuer).claim(OAuth20Constants.CLIENT_ID, registeredService.getClientId()).build());

            mvc.perform(outsideSubjectRequest(registeredService, subjectToken, OAuth20TokenExchangeTypes.JWT))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_REQUEST));

            tokenExchangePolicy.setAllowedSubjectIssuers(Set.of(TRUSTED_ISSUER)).setAllowedSubjectAudiences(Set.of("outside-client"));
            servicesManager.save(registeredService);
            val result = mvc.perform(outsideSubjectRequest(registeredService, subjectToken, OAuth20TokenExchangeTypes.JWT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access_token").exists())
                .andExpect(jsonPath("$.refresh_token").doesNotExist())
                .andExpect(jsonPath("$.expires_in").value(lessThanOrEqualTo(120)))
                .andReturn();
            val accessToken = ticketRegistry.getTicket(JsonPath.read(result.getResponse().getContentAsString(), "$.access_token").toString(),
                OAuth20AccessToken.class);
            assertEquals("casuser", accessToken.getAuthentication().getPrincipal().getId());
            assertEquals(registeredService.getClientId(), accessToken.getClientId());
            assertNull(accessToken.getTicketGrantingTicket());
            assertFalse(accessToken.getAuthentication().getPrincipal().getAttributes().containsKey("outside-claim"));

            val outsideIdToken = signOutsideToken(JOSEObjectType.JWT, outsideClaims("outside-client").build());
            mvc.perform(outsideSubjectRequest(registeredService, outsideIdToken, OAuth20TokenExchangeTypes.ID_TOKEN)
                    .queryParam(OAuth20Constants.SCOPE, OidcConstants.StandardScopes.OPENID.getScope()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access_token").exists())
                .andExpect(jsonPath("$.refresh_token").doesNotExist())
                .andExpect(jsonPath("$.id_token").doesNotExist());

            val otherService = getOidcRegisteredService(UUID.randomUUID().toString());
            otherService.setSupportedGrantTypes(Set.of(OAuth20GrantTypes.TOKEN_EXCHANGE.getType()));
            otherService.setTokenExchangePolicy(new DefaultRegisteredServiceOAuthTokenExchangePolicy().setAllowedSubjectIssuers(Set.of(TRUSTED_ISSUER)));
            servicesManager.save(otherService);
            mvc.perform(outsideSubjectRequest(otherService, outsideIdToken, OAuth20TokenExchangeTypes.ID_TOKEN)
                    .queryParam(OAuth20Constants.SCOPE, OidcConstants.StandardScopes.OPENID.getScope()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_REQUEST))
                .andExpect(jsonPath("$.access_token").doesNotExist());
            otherService.setTokenExchangePolicy(new DefaultRegisteredServiceOAuthTokenExchangePolicy()
                .setAllowedSubjectIssuers(Set.of(TRUSTED_ISSUER)).setAllowedSubjectAudiences(Set.of("other-outside-client")));
            servicesManager.save(otherService);
            mvc.perform(outsideSubjectRequest(otherService, outsideIdToken, OAuth20TokenExchangeTypes.ID_TOKEN)
                    .queryParam(OAuth20Constants.SCOPE, OidcConstants.StandardScopes.OPENID.getScope()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_REQUEST))
                .andExpect(jsonPath("$.access_token").doesNotExist());

            mvc.perform(outsideSubjectRequest(registeredService, signOutsideToken(JOSEObjectType.JWT, outsideClaims(issuer)
                    .claim(OAuth20Constants.CLAIM_AZP, registeredService.getClientId()).build()), OAuth20TokenExchangeTypes.JWT))
                .andExpect(status().isOk());
            mvc.perform(outsideSubjectRequest(otherService, subjectToken, OAuth20TokenExchangeTypes.JWT))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_REQUEST))
                .andExpect(jsonPath("$.access_token").doesNotExist());
            otherService.setTokenExchangePolicy(new DefaultRegisteredServiceOAuthTokenExchangePolicy()
                .setAllowedSubjectIssuers(Set.of(TRUSTED_ISSUER)).setAllowedSubjectClientIds(Set.of(registeredService.getClientId())));
            servicesManager.save(otherService);
            mvc.perform(outsideSubjectRequest(otherService, subjectToken, OAuth20TokenExchangeTypes.JWT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access_token").exists());

            val refused = List.of(
                outsideSubjectRequest(registeredService, signOutsideToken(JOSEObjectType.JWT, outsideClaims(issuer).build()),
                    OAuth20TokenExchangeTypes.JWT),
                outsideSubjectRequest(registeredService, signOutsideToken(JOSEObjectType.JWT, outsideClaims(issuer)
                    .claim(OAuth20Constants.CLIENT_ID, "other-client").claim(OAuth20Constants.CLAIM_AZP, registeredService.getClientId()).build()),
                    OAuth20TokenExchangeTypes.JWT),
                outsideSubjectRequest(registeredService, signOutsideToken(JOSEObjectType.JWT, outsideClaims("https://other.example.org").build()),
                    OAuth20TokenExchangeTypes.JWT),
                outsideSubjectRequest(registeredService, signOutsideToken(JOSEObjectType.JWT, outsideClaims(issuer).claim(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                    .claim(OAuth20Constants.CLAIM_ACT, Map.of(OAuth20Constants.CLAIM_SUB, "actor")).build()), OAuth20TokenExchangeTypes.JWT),
                outsideSubjectRequest(registeredService, signOutsideToken(JOSEObjectType.JWT, outsideClaims(issuer).claim(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                    .expirationTime(Date.from(Instant.now().minusSeconds(300))).build()), OAuth20TokenExchangeTypes.JWT),
                outsideSubjectRequest(registeredService, signOutsideToken(new JOSEObjectType(OidcAccessTokenResponseGenerator.ID_JAG_MEDIA_TYPE),
                    outsideClaims(issuer).claim(OAuth20Constants.CLIENT_ID, registeredService.getClientId()).build()), OAuth20TokenExchangeTypes.JWT),
                outsideSubjectRequest(registeredService, signWithKey(new RSAKeyGenerator(2048).keyID(TRUSTED_ISSUER_KEY_ID).generate(),
                    JOSEObjectType.JWT, outsideClaims(issuer).claim(OAuth20Constants.CLIENT_ID, registeredService.getClientId()).build()), OAuth20TokenExchangeTypes.JWT),
                outsideSubjectRequest(registeredService, subjectToken, OAuth20TokenExchangeTypes.JWT)
                    .queryParam(OAuth20Constants.ACTOR_TOKEN, accessToken.getId())
                    .queryParam(OAuth20Constants.ACTOR_TOKEN_TYPE, OAuth20TokenExchangeTypes.ACCESS_TOKEN.getType()),
                outsideSubjectRequest(registeredService, subjectToken, OAuth20TokenExchangeTypes.JWT)
                    .queryParam(OAuth20Constants.REQUESTED_TOKEN_TYPE, OAuth20TokenExchangeTypes.REFRESH_TOKEN.getType()),
                outsideSubjectRequest(registeredService, outsideIdToken, OAuth20TokenExchangeTypes.ID_TOKEN)
                    .queryParam(OAuth20Constants.REQUESTED_TOKEN_TYPE, OAuth20TokenExchangeTypes.ID_TOKEN.getType()));
            for (val request : refused) {
                mvc.perform(request)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_REQUEST))
                    .andExpect(jsonPath("$.access_token").doesNotExist());
            }

            mvc.perform(outsideSubjectRequest(registeredService, subjectToken, OAuth20TokenExchangeTypes.JWT)
                    .queryParam(OAuth20Constants.SCOPE, OidcConstants.CLIENT_REGISTRATION_SCOPE))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_SCOPE));

            val ecJwk = new ECKeyGenerator(Curve.P_256).keyID(UUID.randomUUID().toString()).generate();
            val boundSubjectToken = signOutsideToken(JOSEObjectType.JWT, outsideClaims(issuer).claim(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                .claim(OAuth20Constants.CLAIM_CONFIRMATION, Map.of(OAuth20Constants.CONFIRMATION_JWK_THUMBPRINT, ecJwk.computeThumbprint().toString())).build());
            mvc.perform(outsideSubjectRequest(registeredService, boundSubjectToken, OAuth20TokenExchangeTypes.JWT))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_DPOP_PROOF));
            mvc.perform(outsideSubjectRequest(registeredService, boundSubjectToken, OAuth20TokenExchangeTypes.JWT)
                    .with(withHttpRequestProcessor())
                    .header(OAuth20Constants.DPOP, dpopProof(ecJwk)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token_type").value(OAuth20Constants.TOKEN_TYPE_DPOP));
            mvc.perform(outsideSubjectRequest(registeredService, signOutsideToken(JOSEObjectType.JWT, outsideClaims(issuer).claim(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                    .claim(OAuth20Constants.CLAIM_CONFIRMATION, Map.of(OAuth20Constants.CONFIRMATION_CERTIFICATE_THUMBPRINT, "thumbprint")).build()),
                    OAuth20TokenExchangeTypes.JWT))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_REQUEST));

            val publicService = getOidcRegisteredService(UUID.randomUUID().toString());
            publicService.setClientSecrets(new ArrayList<>());
            publicService.setSupportedGrantTypes(Set.of(OAuth20GrantTypes.TOKEN_EXCHANGE.getType()));
            publicService.setTokenExchangePolicy(new DefaultRegisteredServiceOAuthTokenExchangePolicy().setAllowedSubjectIssuers(Set.of(TRUSTED_ISSUER)));
            servicesManager.save(publicService);
            val publicSubjectToken = signOutsideToken(JOSEObjectType.JWT, outsideClaims(issuer)
                .claim(OAuth20Constants.CLIENT_ID, publicService.getClientId()).build());
            mvc.perform(outsideSubjectRequest(publicService, publicSubjectToken, OAuth20TokenExchangeTypes.JWT))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_REQUEST))
                .andExpect(jsonPath("$.access_token").doesNotExist());

            registeredService.setAccessStrategy(new DefaultRegisteredServiceAccessStrategy(Map.of("memberOf", Set.of("admins"))));
            servicesManager.save(registeredService);
            mvc.perform(outsideSubjectRequest(registeredService, subjectToken, OAuth20TokenExchangeTypes.JWT))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_GRANT))
                .andExpect(jsonPath("$.access_token").doesNotExist());
        }

        @Test
        void verifyIdentityAssertionGrantRedemption() throws Throwable {
            val registeredService = getOidcRegisteredService(UUID.randomUUID().toString());
            registeredService.setEncryptIdToken(false);
            registeredService.setGenerateRefreshToken(true);
            registeredService.setSupportedGrantTypes(Set.of(OAuth20GrantTypes.JWT_BEARER.getType()));
            val tokenExchangePolicy = new DefaultRegisteredServiceOAuthTokenExchangePolicy().setAllowedSubjectIssuers(Set.of(TRUSTED_ISSUER));
            registeredService.setTokenExchangePolicy(tokenExchangePolicy);
            servicesManager.save(registeredService);
            val issuer = oidcIssuerService.determineIssuer(Optional.empty());
            val idJagType = new JOSEObjectType(OidcAccessTokenResponseGenerator.ID_JAG_MEDIA_TYPE);
            val grant = signOutsideToken(idJagType, identityAssertionGrantClaims(issuer, registeredService).build());

            mvc.perform(get("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.WELL_KNOWN_OPENID_CONFIGURATION_URL))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authorization_grant_profiles_supported[0]").value(OAuth20Constants.GRANT_PROFILE_ID_JAG));

            val result = mvc.perform(identityAssertionGrantRedemptionRequest(registeredService, grant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token_type").value(OAuth20Constants.TOKEN_TYPE_BEARER))
                .andExpect(jsonPath("$.scope").value(OidcConstants.StandardScopes.OPENID.getScope()))
                .andExpect(jsonPath("$.refresh_token").doesNotExist())
                .andReturn();
            val accessToken = ticketRegistry.getTicket(JsonPath.read(result.getResponse().getContentAsString(), "$.access_token").toString(),
                OAuth20AccessToken.class);
            assertEquals("casuser", accessToken.getAuthentication().getPrincipal().getId());
            assertEquals(registeredService.getClientId(), accessToken.getClientId());
            assertFalse(accessToken.getAuthentication().getPrincipal().getAttributes().containsKey("outside-claim"));
            mvc.perform(identityAssertionGrantRedemptionRequest(registeredService, grant))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_GRANT))
                .andExpect(jsonPath("$.access_token").doesNotExist());

            mvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                    .secure(true)
                    .param(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                    .param(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.JWT_BEARER.getType())
                    .param(OAuth20Constants.ASSERTION, grant))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.access_token").doesNotExist());

            val ecJwk = new ECKeyGenerator(Curve.P_256).keyID(UUID.randomUUID().toString()).generate();
            val keyConfirmation = Map.of(OAuth20Constants.CONFIRMATION_JWK_THUMBPRINT, ecJwk.computeThumbprint().toString());
            mvc.perform(identityAssertionGrantRedemptionRequest(registeredService, signOutsideToken(idJagType, identityAssertionGrantClaims(issuer, registeredService)
                    .claim(OAuth20Constants.CLAIM_CONFIRMATION, keyConfirmation).build()))
                    .with(withHttpRequestProcessor())
                    .header(OAuth20Constants.DPOP, dpopProof(ecJwk)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token_type").value(OAuth20Constants.TOKEN_TYPE_DPOP));

            val refused = List.of(
                identityAssertionGrantRedemptionRequest(registeredService, signOutsideToken(idJagType, identityAssertionGrantClaims(issuer, registeredService)
                    .claim(OAuth20Constants.CLAIM_CONFIRMATION, keyConfirmation).build())),
                identityAssertionGrantRedemptionRequest(registeredService, signOutsideToken(idJagType,
                    identityAssertionGrantClaims(issuer, registeredService).jwtID(null).build())),
                identityAssertionGrantRedemptionRequest(registeredService, signOutsideToken(idJagType,
                    identityAssertionGrantClaims(issuer, registeredService).issueTime(null).build())),
                identityAssertionGrantRedemptionRequest(registeredService, signOutsideToken(idJagType,
                    identityAssertionGrantClaims(issuer, registeredService).claim(OAuth20Constants.CLAIM_CONFIRMATION,
                        Map.of(OAuth20Constants.CONFIRMATION_CERTIFICATE_THUMBPRINT, "thumbprint")).build())),
                identityAssertionGrantRedemptionRequest(registeredService, signOutsideToken(idJagType,
                    identityAssertionGrantClaims(issuer, registeredService).audience(List.of(issuer, "https://other.example.org")).build())),
                identityAssertionGrantRedemptionRequest(registeredService, signOutsideToken(idJagType,
                    identityAssertionGrantClaims(issuer, registeredService).claim(OAuth20Constants.CLIENT_ID, "other-client").build())),
                identityAssertionGrantRedemptionRequest(registeredService, signOutsideToken(idJagType,
                    identityAssertionGrantClaims(issuer, registeredService).claim(OAuth20Constants.CLAIM_ACT, Map.of(OAuth20Constants.CLAIM_SUB, "actor")).build())),
                identityAssertionGrantRedemptionRequest(registeredService, signOutsideToken(idJagType,
                    identityAssertionGrantClaims(issuer, registeredService).expirationTime(Date.from(Instant.now().minusSeconds(300))).build())),
                identityAssertionGrantRedemptionRequest(registeredService, signWithKey(new RSAKeyGenerator(2048).keyID(TRUSTED_ISSUER_KEY_ID).generate(),
                    idJagType, identityAssertionGrantClaims(issuer, registeredService).build())),
                identityAssertionGrantRedemptionRequest(registeredService, signOutsideToken(idJagType, identityAssertionGrantClaims(issuer, registeredService)
                    .claim("resource", "https://api.example.org/files#fragment").build())));
            for (val request : refused) {
                mvc.perform(request)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_GRANT))
                    .andExpect(jsonPath("$.access_token").doesNotExist());
            }

            val publicService = getOidcRegisteredService(UUID.randomUUID().toString());
            publicService.setClientSecrets(new ArrayList<>());
            publicService.setSupportedGrantTypes(Set.of(OAuth20GrantTypes.JWT_BEARER.getType()));
            publicService.setTokenExchangePolicy(new DefaultRegisteredServiceOAuthTokenExchangePolicy().setAllowedSubjectIssuers(Set.of(TRUSTED_ISSUER)));
            servicesManager.save(publicService);
            mvc.perform(identityAssertionGrantRedemptionRequest(publicService,
                    signOutsideToken(idJagType, identityAssertionGrantClaims(issuer, publicService).build())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_CLIENT))
                .andExpect(jsonPath("$.access_token").doesNotExist());
            mvc.perform(identityAssertionGrantRedemptionRequest(publicService, signOutsideToken(idJagType, identityAssertionGrantClaims(issuer, publicService)
                    .claim(OAuth20Constants.CLAIM_CONFIRMATION, keyConfirmation).build()))
                    .with(withHttpRequestProcessor())
                    .header(OAuth20Constants.DPOP, dpopProof(ecJwk)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token_type").value(OAuth20Constants.TOKEN_TYPE_DPOP));

            registeredService.setAllowedResources(Set.of("https://api.example.org/files"));
            registeredService.setTokenExchangePolicy(new DefaultRegisteredServiceOAuthTokenExchangePolicy());
            servicesManager.save(registeredService);
            mvc.perform(identityAssertionGrantRedemptionRequest(registeredService,
                    signOutsideToken(idJagType, identityAssertionGrantClaims(issuer, registeredService).build())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_GRANT));
            registeredService.setTokenExchangePolicy(tokenExchangePolicy);
            servicesManager.save(registeredService);
            mvc.perform(identityAssertionGrantRedemptionRequest(registeredService, signOutsideToken(idJagType, identityAssertionGrantClaims(issuer, registeredService)
                    .claim("resource", "https://other.example.org/api").build())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.ACCESS_DENIED));
            val resourceResult = mvc.perform(identityAssertionGrantRedemptionRequest(registeredService, signOutsideToken(idJagType,
                    identityAssertionGrantClaims(issuer, registeredService)
                        .claim("resource", List.of("https://api.example.org/files", "https://other.example.org/api")).build())))
                .andExpect(status().isOk())
                .andReturn();
            val resourceToken = ticketRegistry.getTicket(JsonPath.read(resourceResult.getResponse().getContentAsString(), "$.access_token").toString(),
                OAuth20AccessToken.class);
            assertEquals(Set.of("https://api.example.org/files"), resourceToken.getResources());

            registeredService.setAccessStrategy(new DefaultRegisteredServiceAccessStrategy(Map.of("memberOf", Set.of("admins"))));
            servicesManager.save(registeredService);
            val deniedGrant = signOutsideToken(idJagType, identityAssertionGrantClaims(issuer, registeredService).build());
            mvc.perform(identityAssertionGrantRedemptionRequest(registeredService, deniedGrant))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.ACCESS_DENIED))
                .andExpect(jsonPath("$.access_token").doesNotExist());
            registeredService.setAccessStrategy(new DefaultRegisteredServiceAccessStrategy());
            servicesManager.save(registeredService);
            mvc.perform(identityAssertionGrantRedemptionRequest(registeredService, deniedGrant))
                .andExpect(status().isOk());
            mvc.perform(identityAssertionGrantRedemptionRequest(registeredService, deniedGrant))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_GRANT));
        }

        private static String dpopProof(final ECKey ecJwk) throws Exception {
            return new DefaultDPoPProofFactory(ecJwk, JWSAlgorithm.ES256).createDPoPJWT(HttpMethod.POST.name(),
                new URI("https://sso.example.org/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)).serialize();
        }

        private static JWTClaimsSet.Builder outsideClaims(final String audience) {
            return new JWTClaimsSet.Builder()
                .issuer(TRUSTED_ISSUER)
                .subject("casuser")
                .audience(audience)
                .issueTime(new Date())
                .expirationTime(Date.from(Instant.now().plusSeconds(120)))
                .jwtID(UUID.randomUUID().toString())
                .claim("outside-claim", "outside-value");
        }

        private static JWTClaimsSet.Builder identityAssertionGrantClaims(final String issuer, final OidcRegisteredService registeredService) {
            return outsideClaims(issuer)
                .claim(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                .claim(OAuth20Constants.SCOPE, OidcConstants.StandardScopes.OPENID.getScope());
        }

        private static String signOutsideToken(final JOSEObjectType type, final JWTClaimsSet claims) throws Exception {
            try (val input = new ClassPathResource("trusted-issuer-jwks.json").getInputStream()) {
                return signWithKey(JWKSet.load(input).getKeyByKeyId(TRUSTED_ISSUER_KEY_ID).toRSAKey(), type, claims);
            }
        }

        private static String signWithKey(final RSAKey key, final JOSEObjectType type, final JWTClaimsSet claims) throws Exception {
            val jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).type(type).keyID(key.getKeyID()).build(), claims);
            jwt.sign(new RSASSASigner(key));
            return jwt.serialize();
        }

        private static MockHttpServletRequestBuilder outsideSubjectRequest(final OidcRegisteredService registeredService, final String subjectToken,
                                                                           final OAuth20TokenExchangeTypes subjectTokenType) {
            return post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                .secure(true)
                .param(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                .param(OAuth20Constants.CLIENT_SECRET, registeredService.getClientSecrets().isEmpty()
                    ? StringUtils.EMPTY : registeredService.getClientSecrets().getFirst().getValue())
                .queryParam(OAuth20Constants.SUBJECT_TOKEN, subjectToken)
                .queryParam(OAuth20Constants.SUBJECT_TOKEN_TYPE, subjectTokenType.getType())
                .queryParam(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.TOKEN_EXCHANGE.getType());
        }

        private static MockHttpServletRequestBuilder identityAssertionGrantRedemptionRequest(final OidcRegisteredService registeredService,
                                                                                             final String grant) {
            return post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                .secure(true)
                .param(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                .param(OAuth20Constants.CLIENT_SECRET, registeredService.getClientSecrets().isEmpty()
                    ? StringUtils.EMPTY : registeredService.getClientSecrets().getFirst().getValue())
                .param(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.JWT_BEARER.getType())
                .param(OAuth20Constants.ASSERTION, grant);
        }

        private static MockHttpServletRequestBuilder identityAssertionGrantRequest(final OidcRegisteredService registeredService,
                                                                                   final String subjectToken, final String subjectTokenType,
                                                                                   final String audience) {
            return post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                .secure(true)
                .param(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                .param(OAuth20Constants.CLIENT_SECRET, registeredService.getClientSecrets().getFirst().getValue())
                .queryParam(OAuth20Constants.SUBJECT_TOKEN, subjectToken)
                .queryParam(OAuth20Constants.SUBJECT_TOKEN_TYPE, subjectTokenType)
                .queryParam(OAuth20Constants.REQUESTED_TOKEN_TYPE, OAuth20TokenExchangeTypes.ID_JAG.getType())
                .queryParam(OAuth20Constants.AUDIENCE, audience)
                .queryParam(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.TOKEN_EXCHANGE.getType());
        }

        @Test
        void verifyRefreshTokenUpdatesTicketGrantingTicket() throws Throwable {
            val registeredService = getOidcRegisteredService(UUID.randomUUID().toString());
            registeredService.setSupportedGrantTypes(Set.of(OAuth20GrantTypes.REFRESH_TOKEN.getType(), OAuth20GrantTypes.AUTHORIZATION_CODE.getType()));
            registeredService.setGenerateRefreshToken(true);
            servicesManager.save(registeredService);

            val expirationPolicy = new TimeoutExpirationPolicy(5);
            val ticketGrantingTicket = new TicketGrantingTicketImpl(UUID.randomUUID().toString(),
                RegisteredServiceTestUtils.getAuthentication(), expirationPolicy);
            val expirationTime = expirationPolicy.getIdleExpirationTime(ticketGrantingTicket);
            val lastTimeUsed = ticketGrantingTicket.getLastTimeUsed();
            
            ticketRegistry.addTicket(ticketGrantingTicket);
            val code = addCode(ticketGrantingTicket, registeredService);
            val result = mvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                    .secure(true)
                    .param(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                    .param(OAuth20Constants.CLIENT_SECRET, registeredService.getClientSecrets().getFirst().getValue())
                    .queryParam(OAuth20Constants.SCOPE, OidcConstants.StandardScopes.OPENID.getScope())
                    .queryParam(OAuth20Constants.CODE, code.getId())
                    .queryParam(OAuth20Constants.REDIRECT_URI, "https://oauth.example.org")
                    .queryParam(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.AUTHORIZATION_CODE.getType()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id_token").exists())
                .andExpect(jsonPath("$.access_token").exists())
                .andExpect(jsonPath("$.refresh_token").exists())
                .andReturn();

            val refreshToken = result.getModelAndView().getModel().get(OAuth20Constants.REFRESH_TOKEN).toString();
            val auth = EncodingUtils.encodeBase64(registeredService.getClientId() + ':' + registeredService.getClientSecrets().getFirst().getValue());

            for (var i = 0; i < 5; i++) {
                mvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                        .secure(true)
                        .header(HttpHeaders.AUTHORIZATION, "Basic " + auth)
                        .param(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                        .param(OAuth20Constants.CLIENT_SECRET, registeredService.getClientSecrets().getFirst().getValue())
                        .queryParam(OAuth20Constants.SCOPE, OidcConstants.StandardScopes.OPENID.getScope())
                        .queryParam(OAuth20Constants.REFRESH_TOKEN, refreshToken)
                        .queryParam(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.REFRESH_TOKEN.getType()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id_token").exists())
                    .andExpect(jsonPath("$.access_token").exists());
                Thread.sleep(1000);
            }
            val tgt = ticketRegistry.getTicket(ticketGrantingTicket.getId(), TicketGrantingTicket.class);
            assertNotNull(tgt);
            val updatedExpirationTime = expirationPolicy.getIdleExpirationTime(tgt);
            val updatedLastTimeUsed = tgt.getLastTimeUsed();
            assertTrue(updatedExpirationTime.isAfter(expirationTime));
            assertTrue(updatedLastTimeUsed.isAfter(lastTimeUsed));
        }
    }

    @Nested
    class DefaultTests extends AbstractOidcTests {
        @Test
        void verifyBadEndpointRequest() throws Throwable {
            mockMvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                    .with(withHttpRequestProcessor())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .with(request -> {
                        request.setServerName("unknown.issuer.org");
                        return request;
                    }))
                .andExpect(status().isUnauthorized());

            val registeredService = getOidcRegisteredService(UUID.randomUUID().toString());
            servicesManager.save(registeredService);
            val principal = CoreAuthenticationTestUtils.getPrincipal("casuser");
            val code = addCode(principal, registeredService);
            val ecJwk = new ECKeyGenerator(Curve.P_256).keyID("1234567890").generate();
            val proofFactory = new DefaultDPoPProofFactory(ecJwk, JWSAlgorithm.ES256);
            val invalidDpopProof = proofFactory.createDPoPJWT(HttpMethod.POST.name(),
                new URI("https://sso.example.org/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.PROFILE_URL));

            mockMvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                    .with(withHttpRequestProcessor())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .header(OAuth20Constants.DPOP, invalidDpopProof.serialize())
                    .param(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
                    .param(OAuth20Constants.CLIENT_SECRET, registeredService.getClientSecret())
                    .param(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.AUTHORIZATION_CODE.getType())
                    .param(OAuth20Constants.REDIRECT_URI, "https://oauth.example.org")
                    .param(OAuth20Constants.CODE, code.getId()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(OAuth20Constants.INVALID_DPOP_PROOF));
        }

        @Test
        void verifyClientNoCode() throws Throwable {
            mockMvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.ACCESS_TOKEN_URL)
                    .with(withHttpRequestProcessor())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(status().isUnauthorized());

            mockMvc.perform(get("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.ACCESS_TOKEN_URL)
                    .with(withHttpRequestProcessor()))
                .andExpect(status().isUnauthorized());
        }

        @Test
        void verifyDPoPRequest() throws Throwable {
            val ecJWK = new ECKeyGenerator(Curve.P_256).keyID("1234567890").generate();
            val proofFactory = new DefaultDPoPProofFactory(ecJWK, JWSAlgorithm.ES256);

            val principal = CoreAuthenticationTestUtils.getPrincipal("casuser");
            val oidcRegisteredService = getOidcRegisteredService(UUID.randomUUID().toString());
            servicesManager.save(oidcRegisteredService);
            val code = addCode(principal, oidcRegisteredService);
            val tokenUri = new URI("https://sso.example.org/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL);
            var dpopProof = proofFactory.createDPoPJWT(HttpMethod.POST.name(), tokenUri);
            val result = mockMvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.TOKEN_URL)
                    .with(withHttpRequestProcessor())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .header(OAuth20Constants.DPOP, dpopProof.serialize())
                    .param(OAuth20Constants.CLIENT_ID, oidcRegisteredService.getClientId())
                    .param(OAuth20Constants.CLIENT_SECRET, oidcRegisteredService.getClientSecret())
                    .param(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.AUTHORIZATION_CODE.getType())
                    .param(OAuth20Constants.REDIRECT_URI, "https://oauth.example.org")
                    .param(OAuth20Constants.CODE, code.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access_token").exists())
                .andReturn();
            val accessToken = JsonPath.read(result.getResponse().getContentAsString(), "$.access_token").toString();
            assertNotNull(accessToken);
            val dpopAccessToken = JWTParser.parse(accessToken);
            assertNotNull(dpopAccessToken);

            val profileUri = new URI("https://sso.example.org/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.PROFILE_URL);
            dpopProof = proofFactory.createDPoPJWT(HttpMethod.POST.name(), profileUri, new DPoPAccessToken(accessToken));

            mockMvc.perform(post("/cas/" + OidcConstants.BASE_OIDC_URL + '/' + OidcConstants.PROFILE_URL)
                    .with(withHttpRequestProcessor())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .header(OAuth20Constants.DPOP, dpopProof.serialize())
                    .header(HttpHeaders.AUTHORIZATION, OAuth20Constants.TOKEN_TYPE_DPOP + ' ' + accessToken))
                .andExpect(status().isOk());
        }
    }

}
