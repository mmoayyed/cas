package org.apereo.cas.support.oauth.validator.token;

import module java.base;

/**
 * Thrown when a token request is refused because the client is not authenticated well enough for it, such as a
 * public client redeeming an identity assertion grant that is not bound to its request, reported to the client as
 * {@code invalid_client} (RFC 6749, section 5.2).
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
public class OAuth20InvalidClientException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = -1897736370017636011L;

    public OAuth20InvalidClientException(final String message) {
        super(message);
    }
}
