package org.apereo.cas.support.oauth.validator.token;

import module java.base;

/**
 * Thrown when a token request is refused because the client is not allowed the grant it uses, such as a client whose
 * grant types leave out the JWT bearer grant, reported to the client as {@code unauthorized_client}
 * (RFC 6749, section 5.2).
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
public class OAuth20UnauthorizedClientException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 5126183917324011274L;

    public OAuth20UnauthorizedClientException(final String message) {
        super(message);
    }
}
