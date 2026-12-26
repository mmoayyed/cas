package org.apereo.cas.support.oauth.web.response.callback;

import module java.base;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.util.OAuth20Utils;
import org.apereo.cas.support.oauth.web.OAuth20RequestParameterResolver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.springframework.web.servlet.ModelAndView;
import jakarta.servlet.http.HttpServletRequest;

/**
 * This is {@link OAuth20InvalidAuthorizationResponseBuilder}.
 *
 * @author Julien Huon
 * @since 6.4.0
 */
@Slf4j
@RequiredArgsConstructor
public class OAuth20InvalidAuthorizationResponseBuilder {
    private final ServicesManager servicesManager;

    private final OAuth20RequestParameterResolver requestParameterResolver;

    private final OAuth20AuthorizationModelAndViewBuilder authorizationModelAndViewBuilder;


    /**
     * Build the error response sent to the redirect URI of the request. Its {@code state} is the one of the request
     * object, or of the pushed authorization request, when there is one, as the redirect URI is read from the request
     * object first (RFC 9101, section 6.3), and otherwise the one of the URL or form, as it was sent.
     *
     * @param request the request
     * @return the view response
     * @throws Exception the exception
     */
    public ModelAndView build(final HttpServletRequest request) throws Exception {
        val errorWithCallBack = Boolean.TRUE.equals(request.getAttribute(OAuth20Constants.ERROR_WITH_CALLBACK));
        if (!errorWithCallBack) {
            return OAuth20Utils.produceUnauthorizedErrorView();
        }

        val error = Optional.ofNullable(request.getAttribute(OAuth20Constants.ERROR))
            .orElseThrow()
            .toString();
        val errorDescription = Optional.ofNullable(request.getAttribute(OAuth20Constants.ERROR_DESCRIPTION))
            .orElse(StringUtils.EMPTY)
            .toString();
        val clientId = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.CLIENT_ID).orElse(StringUtils.EMPTY);
        val redirectUri = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.REDIRECT_URI).orElse(StringUtils.EMPTY);
        val state = requestParameterResolver.resolveEmbeddedRequestParameter(request, OAuth20Constants.STATE)
            .or(() -> Optional.ofNullable(request.getParameter(OAuth20Constants.STATE)))
            .orElse(StringUtils.EMPTY);

        val params = new LinkedHashMap<String, String>();
        params.put(OAuth20Constants.ERROR, error);
        if (StringUtils.isNotBlank(errorDescription)) {
            params.put(OAuth20Constants.ERROR_DESCRIPTION, errorDescription);
        }
        if (StringUtils.isNotBlank(state)) {
            params.put(OAuth20Constants.STATE, state);
        }

        return buildResponseModelAndView(request, servicesManager, clientId, redirectUri, params);
    }

    /**
     * Build response model and view. The error is sent the way a successful authorization response would be, through the
     * authorization model and view builder, so that it carries the same response parameters, such as the {@code iss}
     * parameter an OpenID Connect provider adds (RFC 9207, section 2, which applies to error responses too), and in the
     * same place: the response mode the application registers, which is required, else the one the request asks for,
     * else the fragment for response types that return tokens from the authorization endpoint and the query otherwise,
     * tokens never going in the query
     * ({@link OAuth20ResponseModeFactory#determineResponseMode}). Each response mode encodes the parameters as values, so
     * a {@code state} carrying {@code &}, {@code #} or {@code =} comes back to the client as it was sent.
     *
     * @param request         the request
     * @param servicesManager the services manager
     * @param clientId        the client id
     * @param redirectUrl     the redirect url
     * @param parameters      the parameters
     * @return the model and view
     */
    public ModelAndView buildResponseModelAndView(final HttpServletRequest request,
                                                  final ServicesManager servicesManager,
                                                  final String clientId,
                                                  final String redirectUrl,
                                                  final Map<String, String> parameters)
            throws Exception {
        val registeredService = OAuth20Utils.getRegisteredOAuthServiceByClientId(servicesManager, clientId);
        if (registeredService == null || !OAuth20Utils.checkCallbackValid(registeredService, redirectUrl)) {
            return OAuth20Utils.produceUnauthorizedErrorView();
        }
        LOGGER.debug("Redirecting to URL [{}] with params [{}] for clientId [{}]", redirectUrl, parameters.keySet(), clientId);
        val responseType = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.RESPONSE_TYPE).orElse(StringUtils.EMPTY);
        val responseMode = OAuth20ResponseModeFactory.determineResponseMode(registeredService,
            requestParameterResolver.resolveResponseModeType(request), responseType);
        return authorizationModelAndViewBuilder.build(registeredService, responseMode, redirectUrl, parameters);
    }

    /**
     * Determines whether this builder supports the request.
     *
     * @param request the request
     * @return true/false
     */
    public boolean supports(final HttpServletRequest request) {
        return request.getAttribute(OAuth20Constants.ERROR) != null;
    }
}
