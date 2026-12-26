package org.apereo.cas.qr.web.flow;

import module java.base;
import org.apereo.cas.qr.QRAuthenticationConstants;
import org.apereo.cas.qr.authentication.QRAuthenticationTokenCredential;
import org.apereo.cas.ticket.TransientSessionTicket;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.token.TokenConstants;
import org.apereo.cas.util.LoggingUtils;
import org.apereo.cas.web.flow.CasWebflowConstants;
import org.apereo.cas.web.flow.actions.BaseCasWebflowAction;
import org.apereo.cas.web.support.WebUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;
import org.springframework.webflow.execution.Event;
import org.springframework.webflow.execution.RequestContext;

/**
 * This is {@link QRAuthenticationValidateTokenAction}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@RequiredArgsConstructor
@Slf4j
public class QRAuthenticationValidateTokenAction extends BaseCasWebflowAction {
    private final TicketRegistry ticketRegistry;

    /**
     * Turn the ticket the channel received, once the mobile device was accepted, into the credential of the device. The
     * ticket is only good for the login attempt whose channel it was issued for, which the flow itself remembers,
     * and is removed once it is used.
     *
     * @param requestContext the request context
     * @return the event
     */
    @Override
    protected @Nullable Event doExecuteInternal(final RequestContext requestContext) {
        try {
            val request = WebUtils.getHttpServletRequestFromExternalWebflowContext(requestContext);
            val ticketId = Objects.requireNonNull(request.getParameter(TokenConstants.PARAMETER_NAME_TOKEN), "QR ticket is missing");
            val ticket = ticketRegistry.getTicket(ticketId, TransientSessionTicket.class);
            val channelId = ticket.getProperty(QRAuthenticationConstants.QR_AUTHENTICATION_CHANNEL_ID, String.class);
            Assert.isTrue(StringUtils.isNotBlank(channelId)
                && channelId.equals(requestContext.getFlowScope().getString("qrChannel")), "QR ticket is not issued for this login attempt");
            ticketRegistry.deleteTicket(ticket);
            val token = Objects.requireNonNull(ticket.getProperty(TokenConstants.PARAMETER_NAME_TOKEN, String.class));
            val deviceId = Objects.requireNonNull(ticket.getProperty(QRAuthenticationConstants.QR_AUTHENTICATION_DEVICE_ID, String.class));
            WebUtils.putCredential(requestContext, new QRAuthenticationTokenCredential(token, deviceId));
            return eventFactory.event(this, CasWebflowConstants.TRANSITION_ID_FINALIZE);
        } catch (final Exception e) {
            LoggingUtils.warn(LOGGER, e);
            WebUtils.addErrorMessageToContext(requestContext, "cas.authn.qr.fail");
            return error();
        }
    }
}
