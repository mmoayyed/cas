package org.apereo.cas.oidc.web.flow;

import module java.base;
import org.apereo.cas.authentication.AuthenticationException;
import org.apereo.cas.authentication.MultifactorAuthenticationProviderAbsentException;
import org.apereo.cas.oidc.OidcConfigurationContext;
import org.apereo.cas.services.RegisteredServiceAccessStrategyUtils;
import org.apereo.cas.services.UnauthorizedServiceException;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20ResponseModeTypes;
import org.apereo.cas.support.oauth.services.OAuthRegisteredService;
import org.apereo.cas.support.oauth.util.OAuth20Utils;
import org.apereo.cas.support.oauth.web.response.callback.OAuth20AuthorizationModelAndViewBuilder;
import org.apereo.cas.support.oauth.web.response.callback.OAuth20ResponseModeFactory;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.web.flow.CasWebflowConstants;
import org.apereo.cas.web.flow.authentication.CasWebflowExceptionHandler;
import org.apereo.cas.web.support.WebUtils;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.hc.core5.net.URIBuilder;
import org.springframework.web.servlet.view.RedirectView;
import org.springframework.webflow.execution.Event;
import org.springframework.webflow.execution.RequestContext;

/**
 * This is {@link OidcUnmetAuthenticationRequirementWebflowExceptionHandler}. It answers the client with the
 * {@code unmet_authentication_requirements} error at its redirect URI, along with the {@code state} of the request when it
 * had one (RFC 6749, section 4.1.2.1), the way a successful answer to the request would be sent: in the response mode the
 * client registers, which is required, else the one the request asked for, else in the fragment when the response type returns a token from the
 * authorization endpoint (OAuth 2.0 Multiple Response Type Encoding Practices, section 5) and the query otherwise, with the {@code iss} parameter of RFC 9207 when CAS sends
 * it, since that applies to error responses as well. A response sent with a form goes through the view that posts it.
 * The client is the one the request names by its {@code client_id}, and the error is sent only to a redirect URI that
 * client registered, a loopback one on any port; otherwise the request is refused as unauthorized.
 *
 * @author Misagh Moayyed
 * @since 7.0.0
 */
@Getter
@Setter
@Slf4j
@RequiredArgsConstructor
public class OidcUnmetAuthenticationRequirementWebflowExceptionHandler implements CasWebflowExceptionHandler<AuthenticationException> {
    private final OidcConfigurationContext context;

    private final OAuth20AuthorizationModelAndViewBuilder authorizationModelAndViewBuilder;

    private int order;

    @Override
    public Event handle(final AuthenticationException exception, final RequestContext requestContext) {
        return FunctionUtils.doUnchecked(() -> {
            val request = WebUtils.getHttpServletRequestFromExternalWebflowContext(requestContext);
            val service = context.getArgumentExtractor().extractService(request);
            val redirectUri = CollectionUtils.firstElement(service.getAttributes().get(OAuth20Constants.REDIRECT_URI)).orElseThrow().toString();
            val clientId = firstAttribute(service.getAttributes(), OAuth20Constants.CLIENT_ID).orElse(StringUtils.EMPTY);
            val registeredService = OAuth20Utils.getRegisteredOAuthServiceByClientId(context.getServicesManager(), clientId);
            RegisteredServiceAccessStrategyUtils.ensureServiceAccessIsAllowed(service, registeredService);
            if (!OAuth20Utils.checkCallbackValid(Objects.requireNonNull(registeredService), redirectUri)) {
                throw UnauthorizedServiceException.denied("Redirect URI %s is not registered for client %s".formatted(redirectUri, clientId));
            }
            val parameters = new LinkedHashMap<String, String>();
            parameters.put(OAuth20Constants.ERROR, OAuth20Constants.UNMET_AUTHENTICATION_REQUIREMENTS);
            firstAttribute(service.getAttributes(), OAuth20Constants.STATE)
                .ifPresent(state -> parameters.put(OAuth20Constants.STATE, state));
            val answer = authorizationModelAndViewBuilder.build(Objects.requireNonNull(registeredService),
                determineResponseMode(registeredService, service.getAttributes()), redirectUri, parameters);
            if (answer.getView() instanceof final RedirectView redirect) {
                val url = answer.getModel().isEmpty() ? redirect.getUrl() : redirectUrlWith(Objects.requireNonNull(redirect.getUrl()), answer.getModel());
                requestContext.getRequestScope().put("url", url);
                LOGGER.debug("Redirecting to [{}]", url);
                return EVENT_FACTORY.event(this, CasWebflowConstants.TRANSITION_ID_REDIRECT);
            }
            answer.getModel().forEach(requestContext.getRequestScope()::put);
            LOGGER.debug("Posting the error to [{}]", redirectUri);
            return EVENT_FACTORY.event(this, CasWebflowConstants.TRANSITION_ID_POST);
        });
    }

    @Override
    public boolean supports(final Exception exception, final RequestContext requestContext) {
        return exception instanceof final AuthenticationException e
               && e.getHandlerErrors().containsKey(MultifactorAuthenticationProviderAbsentException.class.getSimpleName());
    }

    /**
     * The response mode of the authorization request, as {@link OAuth20ResponseModeFactory#determineResponseMode} picks
     * it: the one the client registers, which is required, else the one the request asked for, else the fragment when its
     * response type returns a token or an ID token from the authorization endpoint and the query otherwise; a query mode
     * becomes the fragment for such response types.
     *
     * @param registeredService the registered service of the client
     * @param attributes        the attributes of the service, the parameters of the authorization request
     * @return the response mode
     */
    protected OAuth20ResponseModeTypes determineResponseMode(final OAuthRegisteredService registeredService, final Map<String, ?> attributes) {
        val requested = OAuth20ResponseModeFactory.toResponseMode(firstAttribute(attributes, OAuth20Constants.RESPONSE_MODE).orElse(null));
        val responseType = firstAttribute(attributes, OAuth20Constants.RESPONSE_TYPE).orElse(null);
        return OAuth20ResponseModeFactory.determineResponseMode(registeredService, requested, responseType);
    }

    /**
     * The redirect URL with the parameters of the answer added to its query, as a redirect view sends them.
     *
     * @param redirectUrl the redirect URL
     * @param parameters  the parameters of the answer
     * @return the URL
     * @throws Exception when the URL cannot be built
     */
    private static String redirectUrlWith(final String redirectUrl, final Map<String, Object> parameters) throws Exception {
        val builder = new URIBuilder(redirectUrl);
        parameters.forEach((name, value) -> builder.addParameter(name, String.valueOf(value)));
        return builder.build().toString();
    }

    private static Optional<String> firstAttribute(final Map<String, ?> attributes, final String name) {
        return CollectionUtils.firstElement(attributes.get(name))
            .map(Object::toString)
            .filter(StringUtils::isNotBlank);
    }
}
