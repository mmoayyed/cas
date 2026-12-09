package org.apereo.cas.support.oauth.trust;

import module java.base;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jwt.JWTClaimsSet;

/**
 * The authorization servers and identity providers outside CAS whose tokens CAS accepts, as the deployment defines them:
 * subject tokens of the token exchange (RFC 8693), when the token exchange policy of the application lists the issuer,
 * and identity assertion grants presented with the JWT bearer grant (OAuth Identity Assertion Authorization Grant,
 * draft 06, section 4.4).
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
public interface OAuth20TrustedIssuers {
    /**
     * Default bean name.
     */
    String BEAN_NAME = "oauthTrustedIssuers";

    /**
     * The trusted issuer a token claims, read from its {@code iss} claim before anything is verified. A token that is
     * not a signed JWT, or whose issuer is not trusted, gives nothing; what it claims is to be verified with
     * {@link #verify(String, Set)}.
     *
     * @param token the token
     * @return the trusted issuer, if the token claims one
     */
    Optional<String> findIssuer(String token);

    /**
     * Verify a JWT of a trusted issuer: signed with one of the keys of that issuer and with one of the algorithms
     * accepted for it, of one of the given types ({@code typ} header; a null type accepts a JWT without one), naming
     * that issuer, a subject and an expiration, and neither expired nor not yet valid.
     *
     * @param token the token
     * @param types the accepted types
     * @return the verified claims
     * @throws Exception when the token is not issued by a trusted issuer or cannot be verified
     */
    JWTClaimsSet verify(String token, Set<JOSEObjectType> types) throws Exception;

    /**
     * The audiences, other than this server, that subject tokens of the issuer may name.
     *
     * @param issuer the issuer
     * @return the audiences
     */
    Set<String> getAudiences(String issuer);

    /**
     * Whether any issuer is trusted.
     *
     * @return true/false
     */
    boolean isEmpty();
}
