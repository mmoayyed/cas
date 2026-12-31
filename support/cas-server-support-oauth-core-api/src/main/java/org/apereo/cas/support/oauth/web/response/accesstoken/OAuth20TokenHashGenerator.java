package org.apereo.cas.support.oauth.web.response.accesstoken;

import module java.base;
import org.apereo.cas.services.RegisteredService;
import org.apereo.cas.util.DigestUtils;
import org.apereo.cas.util.EncodingUtils;
import lombok.Getter;
import lombok.SuperBuilder;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.codec.digest.MessageDigestAlgorithms;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jose4j.jws.AlgorithmIdentifiers;

/**
 * This is {@link OAuth20TokenHashGenerator}.
 *
 * @author Misagh Moayyed
 * @since 6.1.0
 */
@SuperBuilder
@Getter
@Slf4j
public class OAuth20TokenHashGenerator {
    private final String token;

    private final String algorithm;

    private final RegisteredService registeredService;

    /**
     * Generate string.
     *
     * @return the string
     */
    public String generate() {
        val tokenBytes = token.getBytes(StandardCharsets.UTF_8);
        if (Strings.CI.equals(AlgorithmIdentifiers.NONE, this.algorithm)) {
            LOGGER.debug("Signing algorithm specified by service [{}] is unspecified/none", registeredService.getServiceId());
            return EncodingUtils.encodeUrlSafeBase64(tokenBytes);
        }
        val alg = determineSigningHashAlgorithm();
        LOGGER.debug("Digesting access token hash via algorithm [{}]", alg);
        val digested = DigestUtils.rawDigest(alg, tokenBytes);
        val hashBytesLeftHalf = Arrays.copyOf(digested, digested.length / 2);
        return EncodingUtils.encodeUrlSafeBase64(hashBytesLeftHalf);
    }

    /**
     * Gets signing hash algorithm.
     *
     * @return the signing hash algorithm
     */
    protected String determineSigningHashAlgorithm() {
        LOGGER.debug("Signing algorithm specified is [{}]", this.algorithm);
        return switch (StringUtils.upperCase(this.algorithm, Locale.ENGLISH)) {
            case AlgorithmIdentifiers.HMAC_SHA512,
                 AlgorithmIdentifiers.RSA_USING_SHA512,
                 AlgorithmIdentifiers.RSA_PSS_USING_SHA512,
                 AlgorithmIdentifiers.ECDSA_USING_P521_CURVE_AND_SHA512 -> MessageDigestAlgorithms.SHA_512;
            case AlgorithmIdentifiers.HMAC_SHA384,
                 AlgorithmIdentifiers.RSA_USING_SHA384,
                 AlgorithmIdentifiers.RSA_PSS_USING_SHA384,
                 AlgorithmIdentifiers.ECDSA_USING_P384_CURVE_AND_SHA384 -> MessageDigestAlgorithms.SHA_384;
            case AlgorithmIdentifiers.HMAC_SHA256,
                 AlgorithmIdentifiers.RSA_USING_SHA256,
                 AlgorithmIdentifiers.RSA_PSS_USING_SHA256,
                 AlgorithmIdentifiers.ECDSA_USING_P256_CURVE_AND_SHA256 -> MessageDigestAlgorithms.SHA_256;
            case null, default -> throw new IllegalArgumentException("Could not determine the hash algorithm for token");
        };
    }
}
