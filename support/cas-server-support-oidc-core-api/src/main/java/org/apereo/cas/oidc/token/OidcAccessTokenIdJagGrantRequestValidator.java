package org.apereo.cas.oidc.token;

import module java.base;
import org.apereo.cas.audit.AuditableContext;
import org.apereo.cas.oidc.OidcConfigurationContext;
import org.apereo.cas.services.OidcRegisteredService;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.profile.OAuth20UserProfile;
import org.apereo.cas.support.oauth.util.OAuth20Utils;
import org.apereo.cas.support.oauth.validator.token.BaseOAuth20TokenRequestValidator;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.ObjectProvider;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Validates a JWT bearer grant request that presents an Identity Assertion JWT Authorization Grant (OAuth Identity
 * Assertion Authorization Grant, draft 06, section 4.4): the client must have authenticated, as any client of CAS
 * redeeming one does, be allowed by its access strategy, and support the JWT bearer grant. The grant itself is verified
 * by {@link OidcAccessTokenIdJagGrantRequestExtractor}, so that a grant that cannot be redeemed is {@code invalid_grant}.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
public class OidcAccessTokenIdJagGrantRequestValidator extends BaseOAuth20TokenRequestValidator<OidcConfigurationContext> {
    public OidcAccessTokenIdJagGrantRequestValidator(final ObjectProvider<OidcConfigurationContext> configurationContext) {
        super(configurationContext);
    }

    @Override
    protected boolean validateInternal(final HttpServletRequest request, final HttpServletResponse response,
                                       final String grantType, final OAuth20UserProfile userProfile)
            throws Throwable {
        val configurationContext = getConfigurationContext().getObject();
        val clientId = Objects.requireNonNullElseGet(OAuth20Utils.getClientIdFromAuthenticatedProfile(userProfile), userProfile::getId);
        val registeredService = OAuth20Utils.getRegisteredOAuthServiceByClientId(
            configurationContext.getServicesManager(), clientId, OidcRegisteredService.class);
        if (registeredService == null) {
            LOGGER.warn("Client [{}] is not a registered OpenID Connect application", clientId);
            return false;
        }
        val audit = AuditableContext.builder().registeredService(registeredService).build();
        configurationContext.getRegisteredServiceAccessStrategyEnforcer().execute(audit).throwExceptionIfNeeded();
        if (!isGrantTypeSupportedBy(registeredService, getGrantType().getType(), true)) {
            LOGGER.warn("Requested grant type [{}] is not authorized by service definition [{}]", grantType, registeredService.getServiceId());
            return false;
        }
        return true;
    }

    @Override
    public boolean supports(final HttpServletRequest request, final HttpServletResponse response) {
        val assertion = getConfigurationContext().getObject().getRequestParameterResolver()
            .resolveRequestParameter(request, OAuth20Constants.ASSERTION).orElse(StringUtils.EMPTY);
        return super.supports(request, response) && OidcAccessTokenIdJagGrantRequestExtractor.isIdJagAssertion(assertion);
    }

    @Override
    protected OAuth20GrantTypes getGrantType() {
        return OAuth20GrantTypes.JWT_BEARER;
    }
}
