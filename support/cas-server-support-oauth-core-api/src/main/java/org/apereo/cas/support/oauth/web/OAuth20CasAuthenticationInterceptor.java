package org.apereo.cas.support.oauth.web;

import module java.base;
import org.apereo.cas.authentication.principal.Principal;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.profile.OAuth20UserProfile;
import org.apereo.cas.support.oauth.util.OAuth20Utils;
import org.apereo.cas.support.oauth.web.response.OAuth20CasClientRedirectActionBuilder;
import org.apereo.cas.ticket.TicketGrantingTicket;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.util.http.HttpRequestUtils;
import org.apereo.cas.web.CasSessionStore;
import org.apereo.cas.web.cookie.CasCookieBuilder;
import org.apereo.cas.web.support.CookieUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.hc.core5.net.URIBuilder;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.UrlPathHelper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Requires a user signed in to CAS for authorization and device approval requests. The profile that the login handshake
 * keeps in the session is used when it was established for the client of the request and the single sign-on session
 * behind it is still alive (or the authentication was stateless). Otherwise the request is saved in the session and the
 * browser is sent to the CAS login, with the callback endpoint as the service; the callback validates the ticket, keeps
 * the profile and resumes the saved request. How a request resumes after login, if at all, is decided in one place,
 * {@link #getLoginResumption(HttpServletRequest)}: a {@code GET} request and an authorization request resume with their
 * parameters, any other request resumes at its own address without them, and a request made with
 * {@code XMLHttpRequest} is refused with {@code 401}. The parameters of a request never carry a client secret, a client
 * assertion or a PKCE code verifier into the saved request or into the service of the login.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@Slf4j
@RequiredArgsConstructor
public class OAuth20CasAuthenticationInterceptor implements HandlerInterceptor {
    private static final String AJAX_HEADER_VALUE = "XMLHttpRequest";

    private static final String AJAX_HEADER_NAME = "X-Requested-With";

    private static final String AJAX_AUTHENTICATION_CHALLENGE = "Bearer realm=\"CAS\"";

    private static final Set<String> SECRET_PARAMETERS = Set.of(
        OAuth20Constants.CLIENT_SECRET, OAuth20Constants.CLIENT_ASSERTION, OAuth20Constants.CODE_VERIFIER);

    protected final CasSessionStore sessionStore;

    protected final CasCookieBuilder ticketGrantingTicketCookieGenerator;

    protected final TicketRegistry ticketRegistry;

    protected final ServicesManager servicesManager;

    protected final OAuth20RequestParameterResolver requestParameterResolver;

    protected final OAuth20CasCallbackUrlResolver callbackUrlResolver;

    protected final OAuth20CasClientRedirectActionBuilder casClientRedirectActionBuilder;

    @Override
    public boolean preHandle(final HttpServletRequest request, final HttpServletResponse response, final Object handler) throws Exception {
        OAuth20Utils.addSecurityHeaders(request, response);
        val profile = findAuthenticatedProfile(request);
        if (profile.isPresent()) {
            LOGGER.trace("Request to [{}] is authenticated as [{}]", request.getRequestURI(), profile.get().getId());
            request.setAttribute(OAuth20Constants.REQUEST_ATTRIBUTE_AUTHENTICATED_PROFILE, profile.get());
            return true;
        }
        val resumption = getLoginResumption(request);
        if (resumption == LoginResumption.NONE) {
            LOGGER.debug("Request to [{}] is not authenticated and cannot be redirected to log in", request.getRequestURI());
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, AJAX_AUTHENTICATION_CHALLENGE);
            response.sendError(HttpStatus.UNAUTHORIZED.value());
            return false;
        }
        val resumedRequest = new ResumedRequest(request, resumption);
        val requestedUrl = buildRequestedUrl(resumedRequest);
        sessionStore.set(request, response, OAuth20Constants.SESSION_ATTRIBUTE_REQUESTED_URL, requestedUrl);
        val serviceUrl = callbackUrlResolver.compute(resumedRequest);
        val loginUrl = casClientRedirectActionBuilder.build(resumedRequest, serviceUrl);
        LOGGER.debug("Request to [{}] is not authenticated; redirecting to [{}]", requestedUrl, loginUrl);
        response.setStatus(HttpStatus.FOUND.value());
        response.setHeader(HttpHeaders.LOCATION, loginUrl);
        return false;
    }

    /**
     * How a request that is not authenticated resumes after the CAS login, if at all. This is the one rule for every
     * endpoint behind this interceptor:
     * <ul>
     *     <li>a request made with {@code XMLHttpRequest} cannot follow the redirect to the login page and is refused with
     *     {@code 401} ({@link LoginResumption#NONE});</li>
     *     <li>a {@code GET} request, such as an authorization request, the consent decisions of its consent view or the
     *     device approval form, resumes as it was sent ({@link LoginResumption#WITH_PARAMETERS});</li>
     *     <li>a {@code POST} authorization request, which OpenID Connect Core 1.0 (section 3.1.2.1) allows, resumes as the
     *     {@code GET} request with the same parameters, which the authorization endpoint accepts as well
     *     ({@link LoginResumption#WITH_PARAMETERS}; see {@link #isAuthorizationRequest(HttpServletRequest)});</li>
     *     <li>any other request, such as the {@code POST} of the device approval form with its user code and approval
     *     token, resumes at its own address without its parameters, so the user starts that form again
     *     ({@link LoginResumption#WITHOUT_PARAMETERS}): its body is never put into a URL, the browser history or logs.</li>
     * </ul>
     *
     * @param request the request
     * @return how the request resumes after login
     */
    protected LoginResumption getLoginResumption(final HttpServletRequest request) {
        if (isAjaxRequest(request)) {
            return LoginResumption.NONE;
        }
        if (HttpMethod.GET.matches(request.getMethod()) || isAuthorizationRequest(request)) {
            return LoginResumption.WITH_PARAMETERS;
        }
        return LoginResumption.WITHOUT_PARAMETERS;
    }

    /**
     * Whether the request is sent to an authorization endpoint, {@code authorize}, judged by its path within the
     * application as handler mappings see it (decoded, without path parameters or a trailing slash).
     *
     * @param request the request
     * @return true or false
     */
    protected boolean isAuthorizationRequest(final HttpServletRequest request) {
        return isRequestForEndpoint(request, OAuth20Constants.AUTHORIZE_URL);
    }

    /**
     * Whether the path of the request within the application, as handler mappings see it, ends with the endpoint.
     *
     * @param request  the request
     * @param endpoint the endpoint
     * @return true or false
     */
    protected static boolean isRequestForEndpoint(final HttpServletRequest request, final String endpoint) {
        val path = StringUtils.removeEnd(UrlPathHelper.defaultInstance.getPathWithinApplication(request), "/");
        return Strings.CS.endsWith(path, '/' + endpoint);
    }

    /**
     * Whether the request is made by a script that cannot follow a redirect to the login page: it carries the
     * {@code X-Requested-With: XMLHttpRequest} header.
     *
     * @param request the request
     * @return true or false
     */
    protected boolean isAjaxRequest(final HttpServletRequest request) {
        return Strings.CI.equals(AJAX_HEADER_VALUE, request.getHeader(AJAX_HEADER_NAME));
    }

    /**
     * The profile that the login handshake keeps in the session, when it may be used for this request.
     *
     * @param request the request
     * @return the profile
     */
    protected Optional<OAuth20UserProfile> findAuthenticatedProfile(final HttpServletRequest request) {
        return sessionStore.get(request, OAuth20Constants.SESSION_ATTRIBUTE_AUTHENTICATED_PROFILE)
            .filter(OAuth20UserProfile.class::isInstance)
            .map(OAuth20UserProfile.class::cast)
            .filter(profile -> isAuthenticatedForClient(request, profile))
            .filter(profile -> isAuthenticationUsable(request, profile));
    }

    /**
     * Whether the profile was established for the client of the request, compared as client identifiers are looked up,
     * with case; a request that names no client accepts any.
     *
     * @param request the request
     * @param profile the profile
     * @return true or false
     */
    protected boolean isAuthenticatedForClient(final HttpServletRequest request, final OAuth20UserProfile profile) {
        val clientId = OAuth20Utils.resolveClientIdFromRequest(request, servicesManager, requestParameterResolver);
        return StringUtils.isBlank(clientId)
            || Strings.CS.equals(String.valueOf(profile.getAttribute(OAuth20Constants.PROFILE_ATTRIBUTE_CLIENT_ID)), clientId);
    }

    /**
     * A stateful profile requires its original single sign-on session. A stateless profile can be used without
     * a session cookie, but any live session must belong to the same principal.
     *
     * @param request the request
     * @param profile the profile
     * @return true or false
     */
    protected boolean isAuthenticationUsable(final HttpServletRequest request, final OAuth20UserProfile profile) {
        val ticketGrantingTicket = CookieUtils.getTicketGrantingTicketFromRequest(ticketGrantingTicketCookieGenerator, ticketRegistry, request);
        if (OAuth20Utils.isStatelessAuthentication(profile)) {
            if (ticketGrantingTicket == null) {
                return true;
            }
            val authentication = ticketGrantingTicket.getAuthentication();
            return authentication != null && Objects.equals(authentication.getPrincipal().getId(), profile.getAttribute(Principal.class.getName()));
        }
        return ticketGrantingTicket != null
            && Objects.equals(ticketGrantingTicket.getId(), profile.getAttribute(TicketGrantingTicket.class.getName()));
    }

    /**
     * The URL of the request, to resume after login: the full URL of a {@code GET} request, or else the URL with the
     * parameters of the request. The request is the one {@link #getLoginResumption(HttpServletRequest)} decided on: its
     * parameters leave out client secrets, client assertions and PKCE code verifiers, and it has none when the request
     * resumes without them.
     *
     * @param request the request
     * @return the requested url
     */
    protected String buildRequestedUrl(final HttpServletRequest request) {
        if (HttpMethod.GET.matches(request.getMethod())) {
            return HttpRequestUtils.getFullRequestUrl(request);
        }
        return FunctionUtils.doUnchecked(() -> {
            val builder = new URIBuilder(request.getRequestURL().toString());
            request.getParameterMap().forEach((name, values) -> Arrays.stream(values).forEach(value -> builder.addParameter(name, value)));
            return builder.build().toString();
        });
    }

    /**
     * How a request that is not authenticated resumes after the CAS login.
     */
    public enum LoginResumption {
        /**
         * The request is saved with its parameters, less client secrets, client assertions and PKCE code verifiers, and
         * resumed after login; a request that is not a {@code GET} resumes as the {@code GET} with those parameters.
         */
        WITH_PARAMETERS,
        /**
         * The request resumes after login as a {@code GET} of its own address, without its query or its parameters.
         */
        WITHOUT_PARAMETERS,
        /**
         * The request is refused with {@code 401} and is not saved.
         */
        NONE
    }

    /**
     * The request as it resumes after login: its parameters, less those that are secrets, or none at all, and for a
     * request that resumes without parameters, a {@code GET} without a query.
     */
    private static final class ResumedRequest extends HttpServletRequestWrapper {
        private final LoginResumption resumption;

        private final Map<String, String[]> parameters;

        ResumedRequest(final HttpServletRequest request, final LoginResumption resumption) {
            super(request);
            this.resumption = resumption;
            this.parameters = resumption == LoginResumption.WITHOUT_PARAMETERS
                ? new LinkedHashMap<>()
                : request.getParameterMap()
                    .entrySet()
                    .stream()
                    .filter(entry -> !SECRET_PARAMETERS.contains(entry.getKey()))
                    .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (first, _) -> first, LinkedHashMap::new));
        }

        @Override
        public String getMethod() {
            return resumption == LoginResumption.WITHOUT_PARAMETERS ? HttpMethod.GET.name() : super.getMethod();
        }

        @Override
        public @Nullable String getQueryString() {
            if (resumption == LoginResumption.WITHOUT_PARAMETERS) {
                return null;
            }
            val query = super.getQueryString();
            if (query == null) {
                return null;
            }
            val filtered = Arrays.stream(query.split("&"))
                .filter(parameter -> !isSecretParameter(parameter))
                .collect(Collectors.joining("&"));
            return filtered.isEmpty() ? null : filtered;
        }

        private static boolean isSecretParameter(final String parameter) {
            val name = StringUtils.substringBefore(parameter, "=");
            val decodedName = FunctionUtils.doAndHandle(() -> URLDecoder.decode(name, StandardCharsets.UTF_8), _ -> name).get();
            return SECRET_PARAMETERS.contains(name) || SECRET_PARAMETERS.contains(decodedName);
        }

        @Override
        public @Nullable String getParameter(final String name) {
            val values = parameters.get(name);
            return values == null || values.length == 0 ? null : values[0];
        }

        @Override
        public String @Nullable [] getParameterValues(final String name) {
            return parameters.get(name);
        }

        @Override
        public Map<String, String[]> getParameterMap() {
            return parameters;
        }

        @Override
        public Enumeration<String> getParameterNames() {
            return Collections.enumeration(parameters.keySet());
        }
    }
}
