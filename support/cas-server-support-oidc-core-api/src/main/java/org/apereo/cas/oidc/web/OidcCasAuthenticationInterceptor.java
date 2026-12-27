package org.apereo.cas.oidc.web;

import module java.base;
import org.apereo.cas.oidc.OidcConstants;
import org.apereo.cas.oidc.util.OidcEmbeddedFreshLogin;
import org.apereo.cas.oidc.util.OidcRequestSupport;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.profile.OAuth20UserProfile;
import org.apereo.cas.support.oauth.web.OAuth20CasAuthenticationInterceptor;
import org.apereo.cas.support.oauth.web.OAuth20CasCallbackUrlResolver;
import org.apereo.cas.support.oauth.web.OAuth20RequestParameterResolver;
import org.apereo.cas.support.oauth.web.response.OAuth20CasClientRedirectActionBuilder;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.web.CasSessionStore;
import org.apereo.cas.web.cookie.CasCookieBuilder;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.springframework.http.HttpMethod;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link OidcCasAuthenticationInterceptor}, which also refuses the profile in the session for an authorization
 * request with {@code prompt=login}, or whose {@code max_age} the authentication behind the profile exceeds
 * (OpenID Connect Core, section 3.1.2.1), so the user signs in again.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@Slf4j
public class OidcCasAuthenticationInterceptor extends OAuth20CasAuthenticationInterceptor {
    public OidcCasAuthenticationInterceptor(final CasSessionStore sessionStore,
                                            final CasCookieBuilder ticketGrantingTicketCookieGenerator,
                                            final TicketRegistry ticketRegistry,
                                            final ServicesManager servicesManager,
                                            final OAuth20RequestParameterResolver requestParameterResolver,
                                            final OAuth20CasCallbackUrlResolver callbackUrlResolver,
                                            final OAuth20CasClientRedirectActionBuilder casClientRedirectActionBuilder) {
        super(sessionStore, ticketGrantingTicketCookieGenerator, ticketRegistry, servicesManager,
            requestParameterResolver, callbackUrlResolver, casClientRedirectActionBuilder);
    }

    /**
     * Record when a request object or pushed authorization request first asked for a fresh login, before the profile in the
     * session is looked at; see {@link #isAuthenticationUsable(HttpServletRequest, OAuth20UserProfile)}. The authorization
     * endpoint removes the record once it answers the request.
     *
     * @param request  the request
     * @param response the response
     * @param handler  the handler
     * @return true or false
     * @throws Exception the exception
     */
    @Override
    public boolean preHandle(final HttpServletRequest request, final HttpServletResponse response, final Object handler) throws Exception {
        if (OidcRequestSupport.isFreshLoginRequestedByEmbeddedRequest(request, requestParameterResolver)) {
            OidcEmbeddedFreshLogin.recordRequested(request, response, sessionStore);
            OidcEmbeddedFreshLogin.getKey(request).ifPresent(key ->
                request.setAttribute(OAuth20Constants.REQUEST_ATTRIBUTE_ANSWERED_SESSION_ATTRIBUTES, List.of(key)));
        }
        return super.preHandle(request, response, handler);
    }

    /**
     * The approval of a backchannel authentication request, a {@code POST} to its verification link
     * ({@code oidcCiba/{clientId}/{requestId}}), never resumes after login: the verification view posts it with a script
     * that cannot follow the login page, carrying its user code and CSRF token, and the view requires the login already.
     * Without a user signed in to CAS it is refused with {@code 401}. Any other request resumes as for OAuth, a
     * {@code POST} to the OpenID Connect authorization endpoint ({@code oidcAuthorize}) with its parameters.
     *
     * @param request the request
     * @return how the request resumes after login
     */
    @Override
    protected LoginResumption getLoginResumption(final HttpServletRequest request) {
        if (!HttpMethod.GET.matches(request.getMethod()) && OidcRequestSupport.isCibaVerificationRequest(request)) {
            return LoginResumption.NONE;
        }
        return super.getLoginResumption(request);
    }

    @Override
    protected boolean isAuthorizationRequest(final HttpServletRequest request) {
        return super.isAuthorizationRequest(request) || isRequestForEndpoint(request, OidcConstants.AUTHORIZE_URL);
    }

    /**
     * The profile in the session is not used when the authorization request asks for a fresh login, or for a login more
     * recent than its {@code max_age}. A {@code prompt} or {@code max_age} of a request object or pushed authorization request
     * replaces the one of the authorize URL. On the authorize URL, {@code prompt=login} and {@code max_age=0} are removed once the
     * end-user logged in again. Those of a request object or a pushed authorization request cannot be removed: they are
     * met by the login that follows the record {@link #preHandle} makes in the session ({@link OidcEmbeddedFreshLogin}),
     * so the request resumes after that login, and on the consent view, without asking again (OpenID Connect Core 1.0,
     * sections 3.1.2.1 and 6.3.3; RFC 9126, section 4).
     *
     * @param request the request
     * @param profile the profile
     * @return true or false
     */
    @Override
    protected boolean isAuthenticationUsable(final HttpServletRequest request, final OAuth20UserProfile profile) {
        val prompts = requestParameterResolver.resolveSupportedPromptValues(request);
        LOGGER.debug("Located OpenID Connect prompts from request as [{}]", prompts);
        val urlMaxAge = !OidcRequestSupport.isEmbeddedRequestParameter(request, requestParameterResolver, OidcConstants.MAX_AGE);
        if (prompts.contains(OidcConstants.PROMPT_LOGIN)
            || (urlMaxAge && (OidcRequestSupport.isZeroMaxAgeAuthorizationRequest(request)
                || OidcRequestSupport.isCasAuthenticationOldForMaxAgeAuthorizationRequest(request, profile)))
            || OidcRequestSupport.isAuthenticationOlderThanEmbeddedMaxAge(request, requestParameterResolver, profile)) {
            LOGGER.debug("Authorization request asks for a fresh login; the profile in the session is not used");
            return false;
        }
        if (OidcRequestSupport.isFreshLoginRequestedByEmbeddedRequest(request, requestParameterResolver)
            && !OidcEmbeddedFreshLogin.isMet(request, sessionStore, profile)) {
            LOGGER.debug("Request object or pushed authorization request asks for a fresh login that has not happened yet");
            return false;
        }
        return super.isAuthenticationUsable(request, profile);
    }
}
