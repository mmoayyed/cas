package org.apereo.cas.authentication;

import module java.base;
import lombok.Builder;

/**
 * This is {@link MultifactorAuthenticationContextValidationResult}.
 *
 * @author Misagh Moayyed
 * @param success whether the authentication satisfies the requested context
 * @param provider the multifactor provider that was requested; none when it is not recognized
 * @since 6.4.0
 */
@Builder
public record MultifactorAuthenticationContextValidationResult(boolean success, Optional<MultifactorAuthenticationProvider> provider) {
    public MultifactorAuthenticationContextValidationResult {
        provider = Objects.requireNonNullElseGet(provider, Optional::empty);
    }
}
