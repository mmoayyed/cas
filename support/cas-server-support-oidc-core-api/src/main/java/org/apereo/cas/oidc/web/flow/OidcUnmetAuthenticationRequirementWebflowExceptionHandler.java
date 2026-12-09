package org.apereo.cas.oidc.web.flow;

import module java.base;
import org.apereo.cas.authentication.AuthenticationException;
import org.apereo.cas.authentication.MultifactorAuthenticationProviderAbsentException;
import org.apereo.cas.oidc.OidcConfigurationContext;
import org.apereo.cas.oidc.OidcConstants;
import org.apereo.cas.services.OidcRegisteredService;
import org.apereo.cas.services.RegisteredServiceAccessStrategyUtils;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.util.OAuth20Utils;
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
import org.springframework.webflow.execution.Event;
import org.springframework.webflow.execution.RequestContext;

/**
 * This is {@link OidcUnmetAuthenticationRequirementWebflowExceptionHandler}. It answers the client with the
 * {@code unmet_authentication_requirements} error at its redirect URI, along with the {@code state} of the request when it
 * had one (RFC 6749, section 4.1.2.1) and the {@code iss} parameter of RFC 9207 when CAS sends it, since that applies to
 * error responses as well.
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

    private int order;

    @Override
    public Event handle(final AuthenticationException exception, final RequestContext requestContext) {
        return FunctionUtils.doUnchecked(() -> {
            val request = WebUtils.getHttpServletRequestFromExternalWebflowContext(requestContext);
            val service = context.getArgumentExtractor().extractService(request);
            val redirectUri = CollectionUtils.firstElement(service.getAttributes().get(OAuth20Constants.REDIRECT_URI)).orElseThrow().toString();
            val registeredService = OAuth20Utils.getRegisteredOAuthServiceByRedirectUri(context.getServicesManager(), redirectUri);
            RegisteredServiceAccessStrategyUtils.ensureServiceAccessIsAllowed(service, registeredService);
            val builder = new URIBuilder(redirectUri).addParameter(OAuth20Constants.ERROR, OAuth20Constants.UNMET_AUTHENTICATION_REQUIREMENTS);
            CollectionUtils.firstElement(service.getAttributes().get(OAuth20Constants.STATE))
                .map(Object::toString)
                .filter(StringUtils::isNotBlank)
                .ifPresent(state -> builder.addParameter(OAuth20Constants.STATE, state));
            if (registeredService instanceof final OidcRegisteredService oidcService
                && context.getCasProperties().getAuthn().getOidc().getDiscovery().isAuthorizationResponseIssuerParameterSupported()) {
                builder.addParameter(OidcConstants.ISS, context.getIssuerService().determineIssuer(Optional.of(oidcService)));
            }
            val url = builder.build();
            requestContext.getRequestScope().put("url", url);
            LOGGER.debug("Redirecting to [{}]", url);
            return EVENT_FACTORY.event(this, CasWebflowConstants.TRANSITION_ID_REDIRECT);
        });
    }

    @Override
    public boolean supports(final Exception exception, final RequestContext requestContext) {
        return exception instanceof final AuthenticationException e
               && e.getHandlerErrors().containsKey(MultifactorAuthenticationProviderAbsentException.class.getSimpleName());
    }
}
