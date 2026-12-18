package org.apereo.cas.oidc.web;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.oidc.OidcConstants;
import org.apereo.cas.oidc.discovery.OidcServerDiscoverySettingsFactory;
import org.apereo.cas.oidc.dynareg.OidcClientIdMetadataDocumentResolver;
import org.apereo.cas.oidc.ticket.OidcPushedAuthorizationRequest;
import org.apereo.cas.oidc.ticket.OidcPushedAuthorizationRequestFactory;
import org.apereo.cas.oidc.util.OidcRequestSupport;
import org.apereo.cas.oidc.web.controllers.dynareg.OidcClientRegistrationUtils;
import org.apereo.cas.services.OidcRegisteredService;
import org.apereo.cas.services.RegisteredServiceProperty.RegisteredServiceProperties;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.services.OAuthRegisteredService;
import org.apereo.cas.support.oauth.web.OAuth20RequestParameterResolver;
import org.apereo.cas.support.oauth.web.response.accesstoken.ext.AccessTokenRequestContext;
import org.apereo.cas.support.oauth.web.views.OAuth20ConsentApprovalViewResolver;
import org.apereo.cas.ticket.TicketFactory;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.web.CasSessionStore;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link OidcConsentApprovalViewResolver}.
 *
 * @author Misagh Moayyed
 * @since 5.0.0
 */
@Slf4j
public class OidcConsentApprovalViewResolver extends OAuth20ConsentApprovalViewResolver {
    private final TicketRegistry ticketRegistry;

    private final TicketFactory ticketFactory;
    
    public OidcConsentApprovalViewResolver(final CasConfigurationProperties casProperties,
                                           final CasSessionStore sessionStore,
                                           final TicketRegistry ticketRegistry,
                                           final TicketFactory ticketFactory,
                                           final OAuth20RequestParameterResolver oauthRequestParameterResolver) {
        super(casProperties, sessionStore, oauthRequestParameterResolver);
        this.ticketRegistry = ticketRegistry;
        this.ticketFactory = ticketFactory;
    }

    /**
     * Consent is bypassed for pushed authorization requests. With {@code prompt=consent} the end-user must consent
     * even when the service or CAS bypasses the approval prompt, so only the approval just submitted on the consent
     * view lets the request through; the callback URL of that view still carries {@code prompt=consent}. Clients known
     * from their client ID metadata document always ask, and so do dynamically registered clients unless an administrator
     * set the client itself to bypass the approval prompt: no one reviewed what they registered, so CAS bypassing the
     * approval prompt for all clients does not cover them.
     *
     * @param request  the request
     * @param response the response
     * @param service  the service
     * @return true if consent approval is bypassed
     */
    @Override
    protected boolean isConsentApprovalBypassed(final HttpServletRequest request, final HttpServletResponse response,
                                                final OAuthRegisteredService service) {
        if (service instanceof final OidcRegisteredService oidcService) {
            if (OidcRequestSupport.isRequestForEndpoint(request, OidcConstants.PUSHED_AUTHORIZE_URL)) {
                LOGGER.trace("Consent approval is bypassed for pushed authorization requests");
                return true;
            }
            val prompts = oauthRequestParameterResolver.resolveSupportedPromptValues(request);
            if (prompts.contains(OidcConstants.PROMPT_CONSENT)
                || OidcClientIdMetadataDocumentResolver.isClientIdMetadataDocumentClient(oidcService)
                || (OidcClientRegistrationUtils.isDynamicallyRegistered(oidcService) && !oidcService.isBypassApprovalPrompt())) {
                return isConsentApprovalSubmitted(request, response, service);
            }
        }
        return super.isConsentApprovalBypassed(request, response, service);
    }

    /**
     * A pushed authorization request is answered with JSON, never with a redirect (RFC 9126, sections 2.2 and 2.3), so it
     * cannot carry a denial; the authorization request that refers to it with {@code request_uri} can.
     *
     * @param request  the request
     * @param response the response
     * @param service  the service
     * @return true if consent was denied for this request
     */
    @Override
    public boolean isConsentApprovalDenied(final HttpServletRequest request, final HttpServletResponse response,
                                           final OAuthRegisteredService service) {
        return !OidcRequestSupport.isRequestForEndpoint(request, OidcConstants.PUSHED_AUTHORIZE_URL)
            && super.isConsentApprovalDenied(request, response, service);
    }

    /**
     * Clients known from their client ID metadata document have not been reviewed by anyone, so the consent view names
     * the host of the client id and of the redirect URI, which the client cannot fake, next to the name the client chose,
     * and warns when the redirect URI is on the person's own computer: any local program can claim such an address.
     *
     * @param model             the model
     * @param request           the request
     * @param registeredService the client
     */
    protected void prepareClientIdMetadataDocumentModel(final Map<String, Object> model, final HttpServletRequest request,
                                                        final OidcRegisteredService registeredService) {
        model.put("clientIdMetadataDocument", Boolean.TRUE);
        model.put("clientIdHost", URI.create(registeredService.getClientId()).getHost());
        prepareRedirectHostModel(model, request);
    }

    /**
     * The host of the redirect URI, which the client cannot fake, and whether it is on the person's own computer. The
     * redirect URI is the one the response goes to: of the pushed authorization request when the request refers to one
     * with {@code request_uri} (RFC 9126, section 4), else of the request object, else of the authorize URL.
     *
     * @param model   the model
     * @param request the request
     */
    protected void prepareRedirectHostModel(final Map<String, Object> model, final HttpServletRequest request) {
        resolvePushedAuthorizationRequest(request)
            .map(AccessTokenRequestContext::getRedirectUri)
            .filter(StringUtils::isNotBlank)
            .or(() -> oauthRequestParameterResolver.resolveRequestParameter(request, OAuth20Constants.REDIRECT_URI))
            .map(uri -> FunctionUtils.doAndHandle(() -> URI.create(uri).getHost()))
            .ifPresent(host -> {
                model.put("redirectHost", host);
                model.put("loopbackRedirect", OidcClientIdMetadataDocumentResolver.LOOPBACK_HOSTS.contains(host));
            });
    }

    /**
     * The scopes of an authorization request that refers to a pushed request with {@code request_uri} are the pushed
     * ones (RFC 9126, section 4), so they are part of the approval with the scopes of the authorize URL: otherwise a
     * decision remembered for some scopes would approve a later pushed request for more.
     *
     * @param request the request
     * @param service the service
     * @return the scopes
     */
    @Override
    protected Set<String> resolveSupportedScopes(final HttpServletRequest request, final OAuthRegisteredService service) {
        val supportedScopes = super.resolveSupportedScopes(request, service);
        resolvePushedAuthorizationRequest(request).ifPresent(holder -> holder.getScopes()
            .stream()
            .filter(service.getScopes()::contains)
            .forEach(supportedScopes::add));
        return supportedScopes;
    }

    /**
     * The resources of a pushed authorization request are part of the approval, as are its scopes.
     *
     * @param request the request
     * @return the requested resources
     */
    @Override
    protected Set<String> resolveRequestedResources(final HttpServletRequest request) {
        val resources = super.resolveRequestedResources(request);
        resolvePushedAuthorizationRequest(request).ifPresent(holder -> resources.addAll(holder.getResources()));
        return resources;
    }

    /**
     * The pushed authorization request the request refers to with {@code request_uri}, when it was issued to the client
     * of the request: the pushed request of another client is never part of this client's consent. The request the
     * pushed authorization request validator already read for this request is used when present; the ticket registry
     * is consulted otherwise.
     *
     * @param request the request
     * @return the pushed authorization request
     */
    protected Optional<AccessTokenRequestContext> resolvePushedAuthorizationRequest(final HttpServletRequest request) {
        val clientId = oauthRequestParameterResolver.resolveRequestParameter(request, OAuth20Constants.CLIENT_ID).orElse(StringUtils.EMPTY);
        return Optional.ofNullable(request.getParameter(OidcConstants.REQUEST_URI))
            .filter(StringUtils::isNotBlank)
            .map(uri -> FunctionUtils.doAndHandle(() -> {
                if (request.getAttribute(OidcPushedAuthorizationRequest.class.getName()) instanceof final AccessTokenRequestContext validated) {
                    return validated;
                }
                val authzRequest = ticketRegistry.getTicket(uri, OidcPushedAuthorizationRequest.class);
                val uriFactory = (OidcPushedAuthorizationRequestFactory) ticketFactory.get(OidcPushedAuthorizationRequest.class);
                return uriFactory.toAccessTokenRequest(authzRequest);
            }, e -> {
                LOGGER.debug("Unable to read pushed authorization request [{}]: [{}]", uri, e.getMessage());
                return null;
            }).get())
            .filter(holder -> StringUtils.equals(holder.getClientId(), clientId));
    }

    @Override
    protected String getApprovalViewName() {
        return OidcConstants.CONFIRM_VIEW;
    }

    @Override
    protected void prepareApprovalViewModel(final Map<String, Object> model,
                                            final HttpServletRequest request,
                                            final HttpServletResponse response,
                                            final OAuthRegisteredService service)
            throws Exception {
        super.prepareApprovalViewModel(model, request, response, service);
        if (service instanceof final OidcRegisteredService oidcRegisteredService) {
            if (OidcClientRegistrationUtils.isDynamicallyRegistered(oidcRegisteredService)) {
                model.put("dynamic", Boolean.TRUE);
                model.put("dynamicTime", Optional.ofNullable(oidcRegisteredService.getProperties()
                        .get(RegisteredServiceProperties.OIDC_DYNAMIC_CLIENT_REGISTRATION_DATE.getPropertyName()))
                    .map(property -> property.getValue(String.class))
                    .orElse(StringUtils.EMPTY));
                prepareRedirectHostModel(model, request);
            }
            if (OidcClientIdMetadataDocumentResolver.isClientIdMetadataDocumentClient(oidcRegisteredService)) {
                prepareClientIdMetadataDocumentModel(model, request, oidcRegisteredService);
            }
            val supportedScopes = new HashSet<>(OidcServerDiscoverySettingsFactory.resolveScopesSupported(casProperties));
            supportedScopes.retainAll(oidcRegisteredService.getScopes());

            val requestedScopes = oauthRequestParameterResolver.resolveRequestedScopes(request);
            val userInfoClaims = oauthRequestParameterResolver.resolveUserInfoRequestClaims(request);
            resolvePushedAuthorizationRequest(request).ifPresent(holder -> {
                userInfoClaims.addAll(holder.getClaims().keySet());
                requestedScopes.addAll(holder.getScopes());
                val resources = new TreeSet<>(holder.getResources());
                resources.addAll(resolveRequestedResources(request));
                model.put("resources", resources);
            });
            supportedScopes.retainAll(requestedScopes);
            supportedScopes.add(OidcConstants.StandardScopes.OPENID.getScope());
            model.put("scopes", supportedScopes);
            model.put("userInfoClaims", userInfoClaims);
        }
    }
    
}
