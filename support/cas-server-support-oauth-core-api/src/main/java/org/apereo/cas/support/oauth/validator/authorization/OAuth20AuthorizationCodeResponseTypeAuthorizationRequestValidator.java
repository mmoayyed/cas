package org.apereo.cas.support.oauth.validator.authorization;

import module java.base;
import org.apereo.cas.audit.AuditableExecution;
import org.apereo.cas.authentication.principal.ServiceFactory;
import org.apereo.cas.authentication.principal.WebApplicationService;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.support.oauth.services.OAuthRegisteredService;
import org.apereo.cas.support.oauth.util.OAuth20Utils;
import org.apereo.cas.support.oauth.web.OAuth20RequestParameterResolver;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.springframework.core.Ordered;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link OAuth20AuthorizationCodeResponseTypeAuthorizationRequestValidator}.
 *
 * @author Misagh Moayyed
 * @since 5.2.0
 */
@Slf4j
@Getter
@Setter
public class OAuth20AuthorizationCodeResponseTypeAuthorizationRequestValidator extends BaseOAuth20AuthorizationRequestValidator {
    private static final String CODE_CHALLENGE_METHOD_PLAIN = "plain";

    private int order = Ordered.LOWEST_PRECEDENCE;

    public OAuth20AuthorizationCodeResponseTypeAuthorizationRequestValidator(
        final ServicesManager servicesManager,
        final ServiceFactory<WebApplicationService> webApplicationServiceServiceFactory,
        final AuditableExecution registeredServiceAccessStrategyEnforcer,
        final OAuth20RequestParameterResolver requestParameterResolver) {
        super(servicesManager, webApplicationServiceServiceFactory,
            registeredServiceAccessStrategyEnforcer, requestParameterResolver);
    }

    /**
     * The client must be allowed the response type. A request for an authorization code that names a code challenge
     * method CAS does not support is refused (RFC 7636, section 4.4.1), rather than bound to the code as {@code plain};
     * a challenge without a method asks for {@code plain} (RFC 7636, section 4.3), and is refused the same way when CAS
     * does not support {@code plain}. A public client that asks for an authorization code must send a code challenge
     * made with {@code S256} (OAuth 2.1, section 4.1.1). Either refusal is answered with {@code invalid_request} at the
     * client's redirect URI.
     *
     * @param request  the request
     * @param response the response
     * @return true if the request is valid
     */
    @Override
    public boolean validate(final HttpServletRequest request, final HttpServletResponse response) {
        val clientIdResult = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.CLIENT_ID);
        return clientIdResult
            .map(this::getRegisteredServiceByClientId)
            .filter(Objects::nonNull)
            .map(registeredService -> {
                if (!requestParameterResolver.isAuthorizedResponseTypeForService(request, registeredService)) {
                    val responseTypeResult = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.RESPONSE_TYPE);
                    val msg = String.format("Client is not allowed to use the [%s] response type", responseTypeResult.orElse("unknown"));
                    LOGGER.warn(msg);
                    setErrorDetails(request, OAuth20Constants.UNAUTHORIZED_CLIENT, msg, true);
                    return false;
                }
                val codeChallengeMethod = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.CODE_CHALLENGE_METHOD)
                    .filter(StringUtils::isNotBlank)
                    .or(() -> requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.CODE_CHALLENGE)
                        .filter(StringUtils::isNotBlank)
                        .map(_ -> CODE_CHALLENGE_METHOD_PLAIN));
                if (getSupportedResponseTypes().contains(OAuth20ResponseTypes.CODE) && codeChallengeMethod.isPresent()
                    && !requestParameterResolver.resolveSupportedCodeChallengeMethods().contains(codeChallengeMethod.get())) {
                    LOGGER.warn("Client [{}] asked for an authorization code with the unsupported code challenge method [{}]",
                        registeredService.getClientId(), codeChallengeMethod.get());
                    setErrorDetails(request, OAuth20Constants.INVALID_REQUEST, "Code challenge method is not supported", true);
                    return false;
                }
                if (getSupportedResponseTypes().contains(OAuth20ResponseTypes.CODE) && !isProofKeyForCodeExchangeAcceptable(request, registeredService)) {
                    LOGGER.warn("Public client [{}] asked for an authorization code without an S256 code challenge", registeredService.getClientId());
                    setErrorDetails(request, OAuth20Constants.INVALID_REQUEST, "Public clients must send a code challenge made with S256", true);
                    return false;
                }
                return true;
            })
            .orElse(false);
    }

    private boolean isProofKeyForCodeExchangeAcceptable(final HttpServletRequest request, final OAuthRegisteredService registeredService) {
        val codeChallenge = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.CODE_CHALLENGE).orElse(null);
        val codeChallengeMethod = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.CODE_CHALLENGE_METHOD).orElse(null);
        return OAuth20Utils.isProofKeyForCodeExchangeAcceptable(registeredService, codeChallenge, codeChallengeMethod);
    }

    @Override
    public boolean supports(final HttpServletRequest request, final HttpServletResponse response) throws Throwable {
        if (preValidate(request)) {
            val responseType = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.RESPONSE_TYPE)
                .map(String::valueOf)
                .orElse(StringUtils.EMPTY);
            LOGGER.debug("Requested response type is [{}]", responseType);
            return getSupportedResponseTypes()
                .stream()
                .anyMatch(allowedType -> OAuth20Utils.isResponseType(responseType, allowedType));
        }
        return false;
    }

    /**
     * Gets response type.
     *
     * @return the response type
     */
    public EnumSet<OAuth20ResponseTypes> getSupportedResponseTypes() {
        return EnumSet.of(OAuth20ResponseTypes.CODE);
    }
}
