package org.apereo.cas.support.oauth.validator.authorization;

import module java.base;
import org.apereo.cas.audit.AuditableExecution;
import org.apereo.cas.authentication.principal.ServiceFactory;
import org.apereo.cas.authentication.principal.WebApplicationService;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20ResponseModeTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.support.oauth.services.OAuthRegisteredService;
import org.apereo.cas.support.oauth.web.OAuth20RequestParameterResolver;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link OAuth20TokenResponseTypeAuthorizationRequestValidator}.
 *
 * @author Misagh Moayyed
 * @since 5.2.0
 */
@Slf4j
public class OAuth20TokenResponseTypeAuthorizationRequestValidator extends OAuth20AuthorizationCodeResponseTypeAuthorizationRequestValidator {
    private static final Set<OAuth20ResponseTypes> ID_TOKEN_RESPONSE_TYPES =
        EnumSet.of(OAuth20ResponseTypes.ID_TOKEN, OAuth20ResponseTypes.IDTOKEN_TOKEN, OAuth20ResponseTypes.TOKEN_IDTOKEN);

    public OAuth20TokenResponseTypeAuthorizationRequestValidator(
        final ServicesManager servicesManager,
        final ServiceFactory<WebApplicationService> webApplicationServiceServiceFactory,
        final AuditableExecution registeredServiceAccessStrategyEnforcer,
        final OAuth20RequestParameterResolver requestParameterResolver) {
        super(servicesManager, webApplicationServiceServiceFactory,
            registeredServiceAccessStrategyEnforcer, requestParameterResolver);
    }

    /**
     * Besides what an authorization code request must satisfy, a request for tokens from the authorization endpoint must
     * not have them returned in the query, which ends up in browser history and server logs: a {@code query} or
     * {@code query.jwt} response mode, asked for by the request or set for the client, is refused (OAuth 2.0 Multiple
     * Response Type Encoding Practices, section 2.1; JARM, section 2.3.1). A request for an ID token must carry a
     * {@code nonce} (OpenID Connect Core 1.0, section 3.2.2.1), the only binding of the ID token to the request of the
     * client. Either refusal is answered with {@code invalid_request} at the client's redirect URI.
     *
     * @param request  the request
     * @param response the response
     * @return true if the request is valid
     */
    @Override
    public boolean validate(final HttpServletRequest request, final HttpServletResponse response) {
        if (!super.validate(request, response)) {
            return false;
        }
        val clientId = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.CLIENT_ID).orElse(StringUtils.EMPTY);
        val registeredService = getRegisteredServiceByClientId(clientId);
        if (isQueryResponseMode(request, registeredService)) {
            LOGGER.warn("Client [{}] asked for tokens to be returned in the query", clientId);
            setErrorDetails(request, OAuth20Constants.INVALID_REQUEST, "Tokens are never returned in the query", true);
            return false;
        }
        val nonce = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.NONCE).filter(StringUtils::isNotBlank);
        if (getSupportedResponseTypes().stream().anyMatch(ID_TOKEN_RESPONSE_TYPES::contains) && nonce.isEmpty()) {
            LOGGER.warn("Client [{}] asked for an ID token without a nonce", clientId);
            setErrorDetails(request, OAuth20Constants.INVALID_REQUEST, "A nonce is required when an ID token is returned from the authorization endpoint", true);
            return false;
        }
        return true;
    }

    private boolean isQueryResponseMode(final HttpServletRequest request, final OAuthRegisteredService registeredService) {
        val requested = requestParameterResolver.resolveResponseModeType(request);
        val responseMode = requested != OAuth20ResponseModeTypes.NONE
            ? requested.getType()
            : StringUtils.defaultString(registeredService.getResponseMode());
        return Strings.CI.equalsAny(responseMode, OAuth20ResponseModeTypes.QUERY.getType(), OAuth20ResponseModeTypes.QUERY_JWT.getType());
    }

    @Override
    public EnumSet<OAuth20ResponseTypes> getSupportedResponseTypes() {
        return EnumSet.of(OAuth20ResponseTypes.TOKEN);
    }
}
