package org.apereo.cas.oidc.jwks;

import module java.base;
import org.apereo.cas.oidc.AbstractOidcTests;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.val;
import org.jose4j.jwk.EcJwkGenerator;
import org.jose4j.jwk.JsonWebKey;
import org.jose4j.jwk.JsonWebKeySet;
import org.jose4j.keys.EllipticCurves;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link OidcServiceJsonWebKeystoreCacheExpirationPolicyTests}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@Tag("OIDCServices")
class OidcServiceJsonWebKeystoreCacheExpirationPolicyTests extends AbstractOidcTests {

    @Test
    void verifyOperation() {
        val service = getOidcRegisteredService();
        service.setJwksCacheDuration("PT0.005S");
        val policy = new OidcServiceJsonWebKeystoreCacheExpirationPolicy(casProperties);
        assertEquals(5_000_000, policy.expireAfterUpdate(new OidcJsonWebKeyCacheKey(service, OidcJsonWebKeyUsage.SIGNING),
            Optional.empty(), 1000, 1000));
    }

    @Test
    void verifyReadsDoNotDelayKeyRotation(@TempDir final Path directory) throws Exception {
        val jwks = directory.resolve("client.jwks");
        val originalKey = writeSigningKey(jwks);
        val service = getOidcRegisteredService();
        service.setJwks(jwks.toUri().toString());
        service.setJwksCacheDuration("PT4M");
        val cacheKey = new OidcJsonWebKeyCacheKey(service, OidcJsonWebKeyUsage.SIGNING);
        val ticker = new AtomicLong();
        val cache = Caffeine.newBuilder()
            .ticker(ticker::get)
            .expireAfter(new OidcServiceJsonWebKeystoreCacheExpirationPolicy(casProperties))
            .build(new OidcRegisteredServiceJsonWebKeystoreCacheLoader(applicationContext));

        val originalKeys = cache.get(cacheKey).orElseThrow();
        assertEquals(List.of(originalKey), originalKeys.getJsonWebKeys().stream().map(JsonWebKey::getKey).toList());
        val replacementKey = writeSigningKey(jwks);
        for (var minute = 1; minute < 4; minute++) {
            ticker.set(Duration.ofMinutes(minute).toNanos());
            assertSame(originalKeys, cache.get(cacheKey).orElseThrow());
        }
        ticker.set(Duration.ofMinutes(4).toNanos());
        val replacementKeys = cache.get(cacheKey).orElseThrow();
        assertEquals(List.of(replacementKey), replacementKeys.getJsonWebKeys().stream().map(JsonWebKey::getKey).toList());
    }

    private static PublicKey writeSigningKey(final Path jwks) throws Exception {
        val key = EcJwkGenerator.generateJwk(EllipticCurves.P256);
        OidcJsonWebKeyUsage.SIGNING.assignTo(key);
        Files.writeString(jwks, new JsonWebKeySet(key).toJson());
        return key.getPublicKey();
    }

}
