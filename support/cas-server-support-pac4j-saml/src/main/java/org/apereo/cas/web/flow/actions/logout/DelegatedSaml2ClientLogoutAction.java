package org.apereo.cas.web.flow.actions.logout;

import module java.base;
import org.apereo.cas.CasProtocolConstants;
import org.apereo.cas.authentication.principal.ClientCredential;
import org.apereo.cas.logout.slo.SingleLogoutRequestExecutor;
import org.apereo.cas.support.pac4j.authentication.DelegatedAuthenticationClientLogoutRequest;
import org.apereo.cas.support.saml.SamlProtocolConstants;
import org.apereo.cas.ticket.InvalidTicketException;
import org.apereo.cas.ticket.Ticket;
import org.apereo.cas.ticket.TicketGrantingTicket;
import org.apereo.cas.ticket.TransientSessionTicket;
import org.apereo.cas.ticket.TransientSessionTicketFactory;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.web.flow.DelegationWebflowUtils;
import org.apereo.cas.web.flow.actions.BaseCasWebflowAction;
import org.apereo.cas.web.support.WebUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.opensaml.saml.saml2.core.LogoutRequest;
import org.opensaml.saml.saml2.core.LogoutResponse;
import org.pac4j.saml.credentials.SAML2Credentials;
import org.springframework.http.HttpMethod;
import org.springframework.webflow.execution.Event;
import org.springframework.webflow.execution.RequestContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link DelegatedSaml2ClientLogoutAction}.
 * <p>
 * The action takes into account the currently used PAC4J client which is stored
 * in the user profile. If the client is found, its logout action is executed.
 * <p>
 * Assumption: The PAC4J user profile should be in the user session during
 * logout, accessible with PAC4J Profile Manager. The Logout web flow should
 * make sure the user profile is present.
 *
 * @author Misagh Moayyed
 * @since 5.1.0
 */
@Slf4j
@RequiredArgsConstructor
public class DelegatedSaml2ClientLogoutAction extends BaseCasWebflowAction {
    private final TicketRegistry ticketRegistry;
    private final SingleLogoutRequestExecutor singleLogoutRequestExecutor;

    private void removeSsoSessionsForSessionIndexes(final HttpServletRequest request,
                                                    final HttpServletResponse response,
                                                    final LogoutRequest logoutRequest) {
        logoutRequest.getSessionIndexes().forEach(sessionIndex -> ticketRegistry
            .getSessionsWithAttributes(Map.of("sessionindex", List.of(Objects.requireNonNull(sessionIndex.getValue()))))
            .filter(Predicate.not(Ticket::isExpired))
            .map(TicketGrantingTicket.class::cast)
            .findFirst()
            .ifPresent(ticket -> singleLogoutRequestExecutor.execute(ticket.getId(), request, response)));
    }

    @Override
    protected @Nullable Event doExecuteInternal(final RequestContext requestContext) throws Throwable {
        val request = WebUtils.getHttpServletRequestFromExternalWebflowContext(requestContext);
        val clientCredential = WebUtils.getCredential(requestContext, ClientCredential.class);

        if (clientCredential != null && clientCredential.getCredentials() instanceof final SAML2Credentials saml2Credentials) {
            val message = saml2Credentials.getContext().getMessageContext().getMessage();
            if (message instanceof final LogoutRequest logoutRequest && isDirectLogoutRequest(request)) {
                val response = WebUtils.getHttpServletResponseFromExternalWebflowContext(requestContext);
                removeSsoSessionsForSessionIndexes(request, response, logoutRequest);
            }
            if (message instanceof final LogoutResponse logoutResponse) {
                handleLogoutResponse(requestContext, logoutResponse);
            }
        }
        
        return success();
    }

    /**
     * Handle the logout response of the identity provider. The ticket named by the response, which the identity provider
     * chooses, is used and deleted only when it is the ticket CAS stored for its logout request, the one that carries that
     * request; any other ticket is left alone.
     *
     * @param requestContext the request context
     * @param logoutResponse the logout response
     * @throws Exception when the ticket cannot be deleted
     */
    private void handleLogoutResponse(final RequestContext requestContext, final LogoutResponse logoutResponse) throws Exception {
        val logoutRequestTicketId = TransientSessionTicketFactory.normalizeTicketId(logoutResponse.getInResponseTo());
        try {
            val logoutRequestTicket = ticketRegistry.getTicket(logoutRequestTicketId, TransientSessionTicket.class);
            if (logoutRequestTicket != null && logoutRequestTicket.getProperties().get(DelegatedAuthenticationClientLogoutRequest.class.getName())
                instanceof final DelegatedAuthenticationClientLogoutRequest delegatedAuthLogoutRequest) {
                if (!logoutRequestTicket.isExpired()) {
                    DelegationWebflowUtils.putDelegatedAuthenticationLogoutRequest(requestContext, delegatedAuthLogoutRequest);
                }
                ticketRegistry.deleteTicket(logoutRequestTicket);
            } else {
                LOGGER.warn("Ticket [{}] is not a delegated authentication logout request and is left alone", logoutRequestTicketId);
            }
        } catch (final InvalidTicketException e) {
            LOGGER.info("Delegated authentication logout request ticket [{}] is not found", logoutRequestTicketId);
            LOGGER.debug(e.getMessage(), e);
        } finally {
            DelegationWebflowUtils.putDelegatedAuthenticationLogoutRequestTicket(requestContext, null);
        }
    }

    protected boolean isDirectLogoutRequest(final HttpServletRequest request) {
        return HttpMethod.POST.matches(request.getMethod())
            || request.getParameter(CasProtocolConstants.PARAMETER_LOGOUT_REQUEST) != null
            || request.getParameter(SamlProtocolConstants.PARAMETER_SAML_REQUEST) != null;
    }
}
