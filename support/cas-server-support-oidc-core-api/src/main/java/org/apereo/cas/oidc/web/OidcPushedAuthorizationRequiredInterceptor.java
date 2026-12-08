package org.apereo.cas.oidc.web;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.services.OidcRegisteredService;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.util.OAuth20Utils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.hc.core5.http.HttpStatus;
import org.springframework.web.servlet.HandlerInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link OidcPushedAuthorizationRequiredInterceptor}. When CAS only accepts pushed authorization requests, an
 * OpenID Connect client must not reach the OAuth authorization endpoint outside of the OpenID Connect base path, where
 * pushed requests cannot be redeemed and nothing would require one: such a request is refused with {@code 403}, with
 * a GET or a POST. Clients that are not OpenID Connect clients are left to the OAuth authorization endpoint.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
@RequiredArgsConstructor
public class OidcPushedAuthorizationRequiredInterceptor implements HandlerInterceptor {
    private final CasConfigurationProperties casProperties;

    private final ServicesManager servicesManager;

    @Override
    public boolean preHandle(final HttpServletRequest request, final HttpServletResponse response, final Object handler) {
        if (!casProperties.getAuthn().getOidc().getDiscovery().isRequirePushedAuthorizationRequests()) {
            return true;
        }
        val clientId = request.getParameter(OAuth20Constants.CLIENT_ID);
        if (StringUtils.isNotBlank(clientId)
            && OAuth20Utils.getRegisteredOAuthServiceByClientId(servicesManager, clientId) instanceof OidcRegisteredService) {
            LOGGER.warn("OpenID Connect client [{}] must push its authorization request to the OpenID Connect provider", clientId);
            response.setStatus(HttpStatus.SC_FORBIDDEN);
            return false;
        }
        return true;
    }
}
