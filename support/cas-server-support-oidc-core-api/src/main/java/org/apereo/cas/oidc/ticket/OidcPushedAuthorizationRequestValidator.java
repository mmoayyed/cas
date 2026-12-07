package org.apereo.cas.oidc.ticket;

import module java.base;
import org.apereo.cas.audit.AuditableExecution;
import org.apereo.cas.authentication.principal.ServiceFactory;
import org.apereo.cas.authentication.principal.WebApplicationService;
import org.apereo.cas.oidc.OidcConstants;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.validator.authorization.BaseOAuth20AuthorizationRequestValidator;
import org.apereo.cas.support.oauth.web.OAuth20RequestParameterResolver;
import org.apereo.cas.ticket.TicketFactory;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.util.function.FunctionUtils;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link OidcPushedAuthorizationRequestValidator}.
 *
 * @author Misagh Moayyed
 * @since 6.5.0
 */
@Slf4j
public class OidcPushedAuthorizationRequestValidator extends BaseOAuth20AuthorizationRequestValidator {
    private final TicketRegistry ticketRegistry;
    private final TicketFactory ticketFactory;

    public OidcPushedAuthorizationRequestValidator(
        final ServicesManager servicesManager,
        final ServiceFactory<WebApplicationService> webApplicationServiceServiceFactory,
        final AuditableExecution registeredServiceAccessStrategyEnforcer,
        final TicketRegistry ticketRegistry,
        final TicketFactory ticketFactory,
        final OAuth20RequestParameterResolver requestParameterResolver) {
        super(servicesManager, webApplicationServiceServiceFactory,
            registeredServiceAccessStrategyEnforcer, requestParameterResolver);
        this.ticketRegistry = ticketRegistry;
        this.ticketFactory = ticketFactory;
    }

    /**
     * The pushed authorization request must exist and must have been issued to the client of the authorization request
     * (RFC 9126, section 4); otherwise the request is refused with {@code invalid_request} and nothing is sent to either
     * client's redirect URI, so a client cannot have its own pushed request answered under the consent and access
     * strategy of another client.
     *
     * @param request  the request
     * @param response the response
     * @return true if the request is valid
     */
    @Override
    public boolean validate(final HttpServletRequest request, final HttpServletResponse response) {
        return FunctionUtils.doAndHandle(() -> {
            val requestUri = Optional.ofNullable(request.getParameter(OidcConstants.REQUEST_URI)).orElseThrow();
            val uriToken = ticketRegistry.getTicket(requestUri, OidcPushedAuthorizationRequest.class);
            val uriFactory = (OidcPushedAuthorizationRequestFactory) ticketFactory.get(OidcPushedAuthorizationRequest.class);
            val holder = uriFactory.toAccessTokenRequest(uriToken);
            val givenClientId = getClientIdFromRequest(request);
            if (!givenClientId.equals(holder.getClientId())) {
                LOGGER.warn("Pushed authorization request of client [{}] is refused for another client", holder.getClientId());
                setErrorDetails(request, OAuth20Constants.INVALID_REQUEST, "The request_uri was not issued to the client", false);
                return false;
            }
            request.setAttribute(OidcPushedAuthorizationRequest.class.getName(), holder);
            return verifyRegisteredServiceByClientId(request, holder.getClientId()) != null;
        }, _ -> {
            setErrorDetails(request, OAuth20Constants.INVALID_REQUEST, "The request_uri is unknown or expired", false);
            return false;
        }).get();
    }

    @Override
    public boolean supports(final HttpServletRequest request, final HttpServletResponse response) {
        return request.getParameter(OAuth20Constants.CLIENT_ID) != null
               && request.getParameter(OidcConstants.REQUEST_URI) != null;
    }

    @Override
    public int getOrder() {
        return 0;
    }
}
