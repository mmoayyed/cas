package org.apereo.cas.support.oauth.trust;

import module java.base;
import org.apereo.cas.configuration.model.support.oauth.OAuthTrustedIssuerProperties;
import org.apereo.cas.util.MockWebServer;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link DefaultOAuth20TrustedIssuersTests}.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Tag("OIDC")
class DefaultOAuth20TrustedIssuersTests {
    private static final Set<JOSEObjectType> JWT_TYPES = jwtTypes();

    private static final String ISSUER = "https://idp.example.org";

    @Test
    void verifyKeysFromSettings() throws Throwable {
        val key = new RSAKeyGenerator(2048).keyID("idp").generate();
        val trustedIssuers = new DefaultOAuth20TrustedIssuers(List.of(new OAuthTrustedIssuerProperties()
            .setIssuer(ISSUER)
            .setJwks("{\"keys\":[" + key.toPublicJWK().toJSONString() + "]}")));
        assertFalse(trustedIssuers.isEmpty());
        val token = sign(new RSASSASigner(key), JWSAlgorithm.RS256, key.getKeyID(), JOSEObjectType.JWT, claims(ISSUER).build());
        assertEquals(Optional.of(ISSUER), trustedIssuers.findIssuer(token));
        assertEquals("casuser", trustedIssuers.verify(token, JWT_TYPES).getSubject());

        assertTrue(trustedIssuers.findIssuer("not-a-jwt").isEmpty());
        assertTrue(trustedIssuers.findIssuer(sign(new RSASSASigner(key), JWSAlgorithm.RS256, key.getKeyID(), JOSEObjectType.JWT,
            claims("https://other.example.org").build())).isEmpty());
        assertThrows(Exception.class, () -> trustedIssuers.verify(token, Set.of(new JOSEObjectType("oauth-id-jag+jwt"))));
        assertThrows(Exception.class, () -> trustedIssuers.verify(sign(new RSASSASigner(key), JWSAlgorithm.RS256, key.getKeyID(),
            JOSEObjectType.JWT, claims(ISSUER).expirationTime(null).build()), JWT_TYPES));
        assertThrows(Exception.class, () -> trustedIssuers.verify(sign(new RSASSASigner(key), JWSAlgorithm.RS256, key.getKeyID(),
            JOSEObjectType.JWT, claims(ISSUER).expirationTime(Date.from(Instant.now().minusSeconds(600))).build()), JWT_TYPES));
        val otherKey = new RSAKeyGenerator(2048).keyID("idp").generate();
        assertThrows(Exception.class, () -> trustedIssuers.verify(sign(new RSASSASigner(otherKey), JWSAlgorithm.RS256, otherKey.getKeyID(),
            JOSEObjectType.JWT, claims(ISSUER).build()), JWT_TYPES));
    }

    @Test
    void verifyOnlyAcceptedAsymmetricAlgorithms() throws Throwable {
        val key = new RSAKeyGenerator(2048).keyID("idp").generate();
        val ecKey = new ECKeyGenerator(Curve.P_256).keyID("idp-ec").generate();
        val properties = new OAuthTrustedIssuerProperties()
            .setIssuer(ISSUER)
            .setJwks("{\"keys\":[" + key.toPublicJWK().toJSONString() + ',' + ecKey.toPublicJWK().toJSONString() + "]}")
            .setSigningAlgorithms(List.of("RS256"));
        val trustedIssuers = new DefaultOAuth20TrustedIssuers(List.of(properties));
        assertDoesNotThrow(() -> trustedIssuers.verify(sign(new RSASSASigner(key), JWSAlgorithm.RS256, key.getKeyID(),
            JOSEObjectType.JWT, claims(ISSUER).build()), JWT_TYPES));
        assertThrows(Exception.class, () -> trustedIssuers.verify(sign(new ECDSASigner(ecKey), JWSAlgorithm.ES256, ecKey.getKeyID(),
            JOSEObjectType.JWT, claims(ISSUER).build()), JWT_TYPES));
        assertThrows(Exception.class, () -> trustedIssuers.verify(sign(new MACSigner(new byte[32]), JWSAlgorithm.HS256, null,
            JOSEObjectType.JWT, claims(ISSUER).build()), JWT_TYPES));

        properties.setSigningAlgorithms(List.of("HS256", "none"));
        assertThrows(IllegalArgumentException.class, () -> trustedIssuers.verify(sign(new RSASSASigner(key), JWSAlgorithm.RS256,
            key.getKeyID(), JOSEObjectType.JWT, claims(ISSUER).build()), JWT_TYPES));
    }

    @Test
    void verifyKeysFromMetadata() throws Throwable {
        val key = new RSAKeyGenerator(2048).keyID("idp").generate();
        try (val webServer = new MockWebServer(HttpStatus.OK)) {
            webServer.start();
            val issuer = "http://localhost:" + webServer.getPort();
            webServer.responseBody(metadata(issuer, key.toPublicJWK().toJSONString()));
            val trustedIssuers = new DefaultOAuth20TrustedIssuers(List.of(new OAuthTrustedIssuerProperties().setIssuer(issuer)));
            val token = sign(new RSASSASigner(key), JWSAlgorithm.RS256, key.getKeyID(), JOSEObjectType.JWT, claims(issuer).build());
            assertEquals("casuser", trustedIssuers.verify(token, JWT_TYPES).getSubject());

            webServer.responseBody(metadata("https://other.example.org", key.toPublicJWK().toJSONString()));
            val otherIssuers = new DefaultOAuth20TrustedIssuers(List.of(new OAuthTrustedIssuerProperties().setIssuer(issuer)));
            assertThrows(Exception.class, () -> otherIssuers.verify(token, JWT_TYPES));
        }
    }

    /**
     * An issuer that publishes no OpenID Connect discovery document is asked for its authorization server metadata, at
     * the location that puts the well-known suffix between the host and the path of the issuer (RFC 8414, section 3.1).
     */
    @Test
    void verifyKeysFromAuthorizationServerMetadata() throws Throwable {
        val key = new RSAKeyGenerator(2048).keyID("idp").generate();
        try (val webServer = new MockWebServer(HttpStatus.NOT_FOUND)) {
            val issuer = "http://localhost:%s/tenants/idp".formatted(webServer.getPort());
            val documents = Map.of(
                "/.well-known/oauth-authorization-server/tenants/idp", "{\"issuer\": \"%s\", \"jwks_uri\": \"%s/jwks\"}".formatted(issuer, issuer),
                "/tenants/idp/jwks", "{\"keys\":[" + key.toPublicJWK().toJSONString() + "]}");
            val requested = new CopyOnWriteArrayList<String>();
            webServer.requestLineConsumer(requestLine -> {
                val path = StringUtils.split(requestLine, ' ')[1];
                requested.add(path);
                val document = documents.get(path);
                webServer.responseStatus(document == null ? HttpStatus.NOT_FOUND : HttpStatus.OK);
                webServer.responseBody(StringUtils.defaultString(document));
            });
            webServer.start();
            val trustedIssuers = new DefaultOAuth20TrustedIssuers(List.of(new OAuthTrustedIssuerProperties().setIssuer(issuer)));
            val token = sign(new RSASSASigner(key), JWSAlgorithm.RS256, key.getKeyID(), JOSEObjectType.JWT, claims(issuer).build());
            assertEquals("casuser", trustedIssuers.verify(token, JWT_TYPES).getSubject());
            assertEquals(List.of("/tenants/idp/.well-known/openid-configuration",
                "/.well-known/oauth-authorization-server/tenants/idp", "/tenants/idp/jwks"), requested);
        }
    }

    /**
     * Keys older than the settings allow are fetched again; when that fetch fails, the keys fetched before stay in use,
     * and a key rotation is picked up once the issuer answers again. The clock of the trusted issuers is moved past the
     * minute between two fetches rather than waited for.
     */
    @Test
    void verifyKeysStayInUseWhenFetchFails() throws Throwable {
        val key = new RSAKeyGenerator(2048).keyID("idp").generate();
        val rotated = new RSAKeyGenerator(2048).keyID("idp-rotated").generate();
        try (val webServer = new MockWebServer(HttpStatus.OK)) {
            webServer.start();
            val issuer = "http://localhost:" + webServer.getPort();
            webServer.responseBody(metadata(issuer, key.toPublicJWK().toJSONString()));
            val trustedIssuers = new DefaultOAuth20TrustedIssuers(List.of(new OAuthTrustedIssuerProperties()
                .setIssuer(issuer)
                .setKeysCacheExpiration("PT2M")));
            val start = Instant.now();
            trustedIssuers.setClock(Clock.fixed(start, ZoneOffset.UTC));
            val token = sign(new RSASSASigner(key), JWSAlgorithm.RS256, key.getKeyID(), JOSEObjectType.JWT, claims(issuer).build());
            assertEquals("casuser", trustedIssuers.verify(token, JWT_TYPES).getSubject());
            val fetched = webServer.getRequestCount();

            webServer.responseStatus(HttpStatus.INTERNAL_SERVER_ERROR);
            trustedIssuers.setClock(Clock.fixed(start.plus(Duration.ofMinutes(3)), ZoneOffset.UTC));
            assertEquals("casuser", trustedIssuers.verify(token, JWT_TYPES).getSubject());
            assertTrue(webServer.getRequestCount() > fetched);

            webServer.responseStatus(HttpStatus.OK);
            webServer.responseBody(metadata(issuer, rotated.toPublicJWK().toJSONString()));
            trustedIssuers.setClock(Clock.fixed(start.plus(Duration.ofMinutes(6)), ZoneOffset.UTC));
            val rotatedToken = sign(new RSASSASigner(rotated), JWSAlgorithm.RS256, rotated.getKeyID(), JOSEObjectType.JWT, claims(issuer).build());
            assertEquals("casuser", trustedIssuers.verify(rotatedToken, JWT_TYPES).getSubject());
            assertThrows(Exception.class, () -> trustedIssuers.verify(token, JWT_TYPES));
        }
    }

    @Test
    void verifyKeysAreFetchedAtMostOnceAMinute() throws Throwable {
        val key = new RSAKeyGenerator(2048).keyID("idp").generate();
        try (val webServer = new MockWebServer(HttpStatus.INTERNAL_SERVER_ERROR)) {
            webServer.start();
            val issuer = "http://localhost:" + webServer.getPort();
            val trustedIssuers = new DefaultOAuth20TrustedIssuers(List.of(new OAuthTrustedIssuerProperties().setIssuer(issuer)));
            val token = sign(new RSASSASigner(key), JWSAlgorithm.RS256, key.getKeyID(), JOSEObjectType.JWT, claims(issuer).build());
            assertThrows(Exception.class, () -> trustedIssuers.verify(token, JWT_TYPES));
            webServer.responseStatus(HttpStatus.OK);
            webServer.responseBody(metadata(issuer, key.toPublicJWK().toJSONString()));
            assertThrows(Exception.class, () -> trustedIssuers.verify(token, JWT_TYPES));
        }
        val rotated = new RSAKeyGenerator(2048).keyID("idp-rotated").generate();
        try (val webServer = new MockWebServer(HttpStatus.OK)) {
            webServer.start();
            val issuer = "http://localhost:" + webServer.getPort();
            webServer.responseBody(metadata(issuer, key.toPublicJWK().toJSONString()));
            val trustedIssuers = new DefaultOAuth20TrustedIssuers(List.of(new OAuthTrustedIssuerProperties().setIssuer(issuer)));
            val token = sign(new RSASSASigner(key), JWSAlgorithm.RS256, key.getKeyID(), JOSEObjectType.JWT, claims(issuer).build());
            assertEquals("casuser", trustedIssuers.verify(token, JWT_TYPES).getSubject());
            webServer.responseBody(metadata(issuer, rotated.toPublicJWK().toJSONString()));
            assertThrows(Exception.class, () -> trustedIssuers.verify(sign(new RSASSASigner(rotated), JWSAlgorithm.RS256,
                rotated.getKeyID(), JOSEObjectType.JWT, claims(issuer).build()), JWT_TYPES));
            assertEquals("casuser", trustedIssuers.verify(token, JWT_TYPES).getSubject());
        }
    }

    private static Set<JOSEObjectType> jwtTypes() {
        val types = new HashSet<JOSEObjectType>();
        types.add(null);
        types.add(JOSEObjectType.JWT);
        return types;
    }

    private static String metadata(final String issuer, final String key) {
        return """
            {"issuer": "%s", "jwks_uri": "%s/jwks", "keys": [%s]}
            """.formatted(issuer, issuer, key);
    }

    private static JWTClaimsSet.Builder claims(final String issuer) {
        return new JWTClaimsSet.Builder()
            .issuer(issuer)
            .subject("casuser")
            .audience("https://sso.example.org/cas/oidc")
            .issueTime(new Date())
            .expirationTime(Date.from(Instant.now().plusSeconds(120)));
    }

    private static String sign(final JWSSigner signer, final JWSAlgorithm algorithm, final String keyId,
                               final JOSEObjectType type, final JWTClaimsSet claims)
            throws Exception {
        val jwt = new SignedJWT(new JWSHeader.Builder(algorithm).type(type).keyID(keyId).build(), claims);
        jwt.sign(signer);
        return jwt.serialize();
    }
}
