package org.apereo.cas.support.oauth.validator.token;

import module java.base;

/**
 * Thrown when a token request presents a valid grant but the user or the client is not authorized for what it asks,
 * such as none of the resources it names being ones the client may ask for, reported to the client as
 * {@code access_denied}.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
public class OAuth20AccessDeniedException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 726823181209787525L;

    public OAuth20AccessDeniedException(final String message) {
        super(message);
    }
}
