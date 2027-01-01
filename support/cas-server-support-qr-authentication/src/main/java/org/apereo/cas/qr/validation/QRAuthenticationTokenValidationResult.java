package org.apereo.cas.qr.validation;

import module java.base;
import org.apereo.cas.authentication.Authentication;
import lombok.Builder;

/**
 * This is {@link QRAuthenticationTokenValidationResult}.
 *
 * @author Misagh Moayyed
 * @param authentication the authentication linked to the token
 * @since 6.3.0
 */
@Builder
public record QRAuthenticationTokenValidationResult(Authentication authentication) implements Serializable {
    @Serial
    private static final long serialVersionUID = -2010576443419962855L;
}
