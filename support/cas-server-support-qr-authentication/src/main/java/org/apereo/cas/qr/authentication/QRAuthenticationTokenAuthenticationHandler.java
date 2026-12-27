package org.apereo.cas.qr.authentication;

import module java.base;
import org.apereo.cas.authentication.AuthenticationHandlerExecutionResult;
import org.apereo.cas.authentication.Credential;
import org.apereo.cas.authentication.handler.support.AbstractPreAndPostProcessingAuthenticationHandler;
import org.apereo.cas.authentication.principal.PrincipalFactory;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.qr.validation.QRAuthenticationTokenValidationRequest;
import org.apereo.cas.qr.validation.QRAuthenticationTokenValidatorService;
import org.apereo.cas.util.LoggingUtils;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;

/**
 * This is {@link QRAuthenticationTokenAuthenticationHandler}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@Slf4j
public class QRAuthenticationTokenAuthenticationHandler extends AbstractPreAndPostProcessingAuthenticationHandler {

    private final QRAuthenticationTokenValidatorService tokenValidatorService;

    public QRAuthenticationTokenAuthenticationHandler(
        final PrincipalFactory principalFactory,
        final QRAuthenticationTokenValidatorService tokenValidatorService) {

        super(StringUtils.EMPTY, principalFactory, 0);
        this.tokenValidatorService = tokenValidatorService;
    }

    @Override
    public boolean supports(final Credential credential) {
        return QRAuthenticationTokenCredential.class.isAssignableFrom(credential.getClass());
    }

    @Override
    public boolean supports(final Class<? extends Credential> clazz) {
        return QRAuthenticationTokenCredential.class.isAssignableFrom(clazz);
    }

    /**
     * Verify the token of the credential for its device. The token is a bearer token, so it is never logged or put in
     * the failure; once it is verified, the credential is identified by the principal it was issued for, as
     * the token authentication handler does.
     *
     * @param credential the credential
     * @param service    the service
     * @return the result
     * @throws GeneralSecurityException when the token cannot be verified
     */
    @Override
    protected AuthenticationHandlerExecutionResult doAuthentication(final Credential credential, final Service service) throws GeneralSecurityException {
        val tokenCredential = (QRAuthenticationTokenCredential) credential;
        try {
            LOGGER.debug("Received token for device [{}]", tokenCredential.getDeviceId());

            val request = QRAuthenticationTokenValidationRequest.builder()
                .token(tokenCredential.getToken())
                .registeredService(Optional.empty())
                .deviceId(tokenCredential.getDeviceId())
                .build();

            val result = tokenValidatorService.validate(request);
            val principal = result.getAuthentication().getPrincipal();
            tokenCredential.setId(principal.getId());
            return createHandlerResult(tokenCredential, principal);
        } catch (final Exception e) {
            LoggingUtils.error(LOGGER, e);
        }
        throw new FailedLoginException("Unable to verify QR code for device " + tokenCredential.getDeviceId());
    }
}

