package org.apereo.cas.mfa.simple;

import module java.base;
import org.apereo.cas.authentication.AuthenticationHandlerExecutionResult;
import org.apereo.cas.authentication.Credential;
import org.apereo.cas.authentication.MultifactorAuthenticationFailedException;
import org.apereo.cas.authentication.MultifactorAuthenticationHandler;
import org.apereo.cas.authentication.MultifactorAuthenticationProvider;
import org.apereo.cas.authentication.handler.support.AbstractPreAndPostProcessingAuthenticationHandler;
import org.apereo.cas.authentication.principal.Principal;
import org.apereo.cas.authentication.principal.PrincipalFactory;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.bucket4j.consumer.BucketConsumer;
import org.apereo.cas.configuration.model.support.mfa.simple.CasSimpleMultifactorAuthenticationProperties;
import org.apereo.cas.mfa.simple.validation.CasSimpleMultifactorAuthenticationService;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.web.support.WebUtils;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ConfigurableApplicationContext;
import javax.security.auth.login.FailedLoginException;

/**
 * This is {@link CasSimpleMultifactorAuthenticationHandler}.
 *
 * @author Misagh Moayyed
 * @since 6.0.0
 */
@Slf4j
@Getter
public class CasSimpleMultifactorAuthenticationHandler extends AbstractPreAndPostProcessingAuthenticationHandler
    implements MultifactorAuthenticationHandler {
    private final CasSimpleMultifactorAuthenticationService multifactorAuthenticationService;

    private final ObjectProvider<MultifactorAuthenticationProvider> multifactorAuthenticationProvider;

    private final ConfigurableApplicationContext applicationContext;

    private final BucketConsumer bucketConsumer;

    public CasSimpleMultifactorAuthenticationHandler(
        final CasSimpleMultifactorAuthenticationProperties properties,
        final ConfigurableApplicationContext applicationContext,

        final PrincipalFactory principalFactory,
        final CasSimpleMultifactorAuthenticationService mfaService,
        final ObjectProvider<MultifactorAuthenticationProvider> multifactorAuthenticationProvider,
        final BucketConsumer bucketConsumer) {
        super(properties.getName(), principalFactory, properties.getOrder());
        this.multifactorAuthenticationService = mfaService;
        this.multifactorAuthenticationProvider = multifactorAuthenticationProvider;
        this.applicationContext = applicationContext;
        this.bucketConsumer = bucketConsumer;
    }

    @Override
    public boolean supports(final Credential credential) {
        return CasSimpleMultifactorTokenCredential.class.isAssignableFrom(credential.getClass());
    }

    @Override
    public boolean supports(final Class<? extends Credential> clazz) {
        return CasSimpleMultifactorTokenCredential.class.isAssignableFrom(clazz);
    }

    @Override
    protected AuthenticationHandlerExecutionResult doAuthentication(final Credential credential,
                                                                    final Service service)
            throws Exception {
        return FunctionUtils.doAndThrow(() -> {
            val tokenCredential = (CasSimpleMultifactorTokenCredential) credential;
            val activePrincipal = findActivePrincipal();
            ensureAttemptIsAllowed(activePrincipal);
            val credentialPrincipal = multifactorAuthenticationService.fetch(tokenCredential);
            val resolvedPrincipal = resolvePrincipal(applicationContext, credentialPrincipal);
            val principal = multifactorAuthenticationService.validate(resolvedPrincipal, tokenCredential);
            if (!principal.equals(activePrincipal)) {
                LOGGER.warn("Credential principal [{}] does not match authentication principal [{}]",
                    principal.getId(), activePrincipal.getId());
                throw new MultifactorAuthenticationFailedException("Failed to authenticate code for " + activePrincipal.getId());
            }
            tokenCredential.setId(principal.getId());
            return createHandlerResult(tokenCredential, principal);
        }, MultifactorAuthenticationFailedException::new);
    }

    /**
     * Count the attempt towards the rate limit of the user who is signing in, before the code is looked up, so that wrong
     * codes count as well as right ones, and codes of other users never count towards the limit of those users.
     *
     * @param principal the user who is signing in
     * @throws FailedLoginException when the user has no attempts left for now
     */
    private void ensureAttemptIsAllowed(final Principal principal) throws FailedLoginException {
        if (!bucketConsumer.consume(principal.getId()).isConsumed()) {
            throw new FailedLoginException("Validation attempt for principal " + principal.getId() + " is throttled");
        }
    }

    protected Principal findActivePrincipal() {
        val authentication = Objects.requireNonNull(WebUtils.getInProgressAuthentication());
        val principal = authentication.getPrincipal();
        return principal.getOwner();
    }
}
