package org.apereo.cas.configuration.model.support.oauth;

import module java.base;
import org.apereo.cas.configuration.support.DurationCapable;
import org.apereo.cas.configuration.support.ExpressionLanguageCapable;
import org.apereo.cas.configuration.support.RequiredProperty;
import org.apereo.cas.configuration.support.RequiresModule;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;

/**
 * This is {@link OAuthTrustedIssuerProperties}.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@RequiresModule(name = "cas-server-support-oauth")
@Getter
@Setter
@Accessors(chain = true)
public class OAuthTrustedIssuerProperties implements Serializable {

    @Serial
    private static final long serialVersionUID = -3517862391062183627L;

    /**
     * The issuer identifier of the trusted authorization server or identity provider, compared exactly with the
     * {@code iss} claim of the tokens it issues.
     */
    @RequiredProperty
    private String issuer;

    /**
     * The public keys of the issuer, obtained out of band, as a JSON web key set: a resource such as a file or a URL,
     * or the JSON document itself. Private key members are ignored. When undefined, the keys are fetched from the
     * {@code jwks_uri} of the metadata the issuer publishes at its well-known location, whose {@code issuer} must be
     * the issuer itself.
     */
    @ExpressionLanguageCapable
    private String jwks;

    /**
     * The signing algorithms accepted in tokens of this issuer. Only asymmetric algorithms are accepted; others listed
     * here are ignored.
     */
    private List<String> signingAlgorithms = Stream.of("RS256", "RS384", "RS512", "PS256", "PS384", "PS512",
        "ES256", "ES384", "ES512", "EdDSA", "Ed25519").collect(Collectors.toCollection(ArrayList::new));

    /**
     * Audiences, other than this server, that a subject token of this issuer presented to the token exchange may name,
     * such as the client id an application has at the issuer, which the issuer puts in the ID tokens it issues to it.
     */
    private List<String> audiences = new ArrayList<>();

    /**
     * How long the keys of the issuer are kept before they are fetched again. Keys are also fetched again, at most once
     * a minute, when a token names a key that is not among them.
     */
    @DurationCapable
    private String keysCacheExpiration = "PT1H";
}
