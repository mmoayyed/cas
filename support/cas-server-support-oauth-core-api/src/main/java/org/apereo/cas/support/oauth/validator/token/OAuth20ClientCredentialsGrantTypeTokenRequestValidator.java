package org.apereo.cas.support.oauth.validator.token;

import module java.base;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.profile.OAuth20UserProfile;
import org.apereo.cas.support.oauth.util.OAuth20Utils;
import org.apereo.cas.support.oauth.web.endpoints.OAuth20ConfigurationContext;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.ObjectProvider;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link OAuth20ClientCredentialsGrantTypeTokenRequestValidator}. The client credentials grant is for
 * confidential clients only (RFC 6749, section 4.4; OAuth 2.1, section 4.2): a public client proves nothing about itself,
 * since the client secret validator accepts any secret from a client that has none, so it is refused the grant.
 *
 * @author Misagh Moayyed
 * @since 5.3.0
 */
@Slf4j
public class OAuth20ClientCredentialsGrantTypeTokenRequestValidator extends OAuth20PasswordGrantTypeTokenRequestValidator {
    public OAuth20ClientCredentialsGrantTypeTokenRequestValidator(final ObjectProvider<OAuth20ConfigurationContext> configurationContext) {
        super(configurationContext);
    }

    @Override
    public boolean supports(final HttpServletRequest request, final HttpServletResponse response) {
        val requestParameterResolver = getConfigurationContext().getObject().getRequestParameterResolver();
        val grantType = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.GRANT_TYPE)
            .map(String::valueOf).orElse(StringUtils.EMPTY);
        return OAuth20Utils.isGrantType(grantType, OAuth20GrantTypes.CLIENT_CREDENTIALS);
    }

    @Override
    protected OAuth20GrantTypes getGrantType() {
        return OAuth20GrantTypes.CLIENT_CREDENTIALS;
    }

    @Override
    protected boolean validateInternal(final HttpServletRequest request, final HttpServletResponse response, final String grantType,
                                       final OAuth20UserProfile uProfile)
            throws Throwable {
        if (!super.validateInternal(request, response, grantType, uProfile)) {
            return false;
        }
        val configurationContext = getConfigurationContext().getObject();
        val clientId = StringUtils.defaultIfBlank(configurationContext.getRequestParameterResolver().resolveClientIdAndClientSecret(request).getKey(),
            (String) uProfile.getAttribute(OAuth20Constants.CLIENT_ID));
        val registeredService = OAuth20Utils.getRegisteredOAuthServiceByClientId(configurationContext.getServicesManager(), clientId);
        if (registeredService != null && OAuth20Utils.isPublicClient(registeredService)) {
            LOGGER.warn("Public client [{}] cannot use the client credentials grant", clientId);
            return false;
        }
        return true;
    }
}
