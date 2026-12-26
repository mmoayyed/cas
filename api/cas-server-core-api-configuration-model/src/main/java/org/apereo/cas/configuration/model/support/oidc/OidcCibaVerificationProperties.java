package org.apereo.cas.configuration.model.support.oidc;

import module java.base;
import org.apereo.cas.configuration.model.support.email.EmailProperties;
import org.apereo.cas.configuration.support.DurationCapable;
import org.apereo.cas.configuration.support.RequiresModule;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;
import org.springframework.boot.context.properties.NestedConfigurationProperty;

/**
 * This is {@link OidcCibaVerificationProperties}.
 *
 * @author Misagh Moayyed
 * @since 7.1.0
 */
@RequiresModule(name = "cas-server-support-oidc")
@Getter
@Setter
@Accessors(chain = true)
public class OidcCibaVerificationProperties implements Serializable {

    @Serial
    private static final long serialVersionUID = 546628615694269276L;

    /**
     * Email settings for verification.
     */
    @NestedConfigurationProperty
    private EmailProperties mail = new EmailProperties();

    /**
     * Number of seconds to pause and wait before sending out the verification notification
     * to the user. Essentially, this controls how long the user must wait before the
     * notification message is received via email, etc.
     */
    @DurationCapable
    private String delay = "PT5S";

    /**
     * Attributes of the signed-in user that may name the user a backchannel authentication request
     * was issued for. Only that user, signed in to CAS, may approve the request from the verification link:
     * the identifier of the signed-in user must be the principal identifier of the request, as CAS resolved it
     * from the hint of the request, or one of the values of the attributes listed here must be equal to it,
     * case included. With the default, a request whose {@code login_hint} is the email address of the user
     * is approved by that user signing in with their username. A request whose {@code id_token_hint}
     * names the user by a pairwise or attribute-based subject cannot be approved, unless that subject is the value
     * of one of these attributes.
     */
    private List<String> principalAttributes = Stream.of("email").toList();
}
