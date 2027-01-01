package org.apereo.cas.qr.validation;

import module java.base;
import org.apereo.cas.services.RegisteredService;
import lombok.Builder;

/**
 * This is {@link QRAuthenticationTokenValidationRequest}.
 *
 * @author Misagh Moayyed
 * @param token the token read from the QR code
 * @param deviceId the device identifier
 * @param registeredService the registered service; none when left out
 * @since 6.3.0
 */
@Builder
public record QRAuthenticationTokenValidationRequest(String token, String deviceId,
    Optional<RegisteredService> registeredService) implements Serializable {
    @Serial
    private static final long serialVersionUID = -2010576443419962855L;

    public QRAuthenticationTokenValidationRequest {
        registeredService = Objects.requireNonNullElseGet(registeredService, Optional::empty);
    }
}
