package org.apereo.cas.qr.web.flow;

import module java.base;
import org.apereo.cas.qr.BaseQRAuthenticationTokenValidatorServiceTests;
import org.apereo.cas.qr.QRAuthenticationConstants;
import org.apereo.cas.qr.authentication.QRAuthenticationTokenCredential;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.ticket.TicketFactory;
import org.apereo.cas.ticket.TransientSessionTicket;
import org.apereo.cas.ticket.TransientSessionTicketFactory;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.token.TokenConstants;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.MockRequestContext;
import org.apereo.cas.web.flow.CasWebflowConstants;
import org.apereo.cas.web.support.WebUtils;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.webflow.execution.Action;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link QRAuthenticationValidateTokenActionTests}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@Tag("WebflowAuthenticationActions")
@ExtendWith(CasTestExtension.class)
@SpringBootTest(classes = BaseQRAuthenticationTokenValidatorServiceTests.SharedTestConfiguration.class)
class QRAuthenticationValidateTokenActionTests {

    @Autowired
    @Qualifier(CasWebflowConstants.ACTION_ID_QR_AUTHENTICATION_VALIDATE_CHANNEL)
    private Action qrAuthenticationValidateWebSocketChannelAction;

    @Autowired
    private ConfigurableApplicationContext applicationContext;

    @Autowired
    @Qualifier(TicketRegistry.BEAN_NAME)
    private TicketRegistry ticketRegistry;

    @Autowired
    @Qualifier(TicketFactory.BEAN_NAME)
    private TicketFactory ticketFactory;

    @Test
    void verifyTicketIsUsedOnceByItsOwnChannel() throws Throwable {
        val channelId = UUID.randomUUID().toString();
        val ticketId = createTicket(channelId);

        val otherAttempt = createContext(UUID.randomUUID().toString(), ticketId);
        assertEquals(CasWebflowConstants.TRANSITION_ID_ERROR, qrAuthenticationValidateWebSocketChannelAction.execute(otherAttempt).getId());
        assertNull(WebUtils.getCredential(otherAttempt));

        val context = createContext(channelId, ticketId);
        assertEquals(CasWebflowConstants.TRANSITION_ID_FINALIZE, qrAuthenticationValidateWebSocketChannelAction.execute(context).getId());
        val credential = (QRAuthenticationTokenCredential) WebUtils.getCredential(context);
        assertEquals("token", credential.getToken());
        assertEquals("abcdefgh987654321", credential.getDeviceId());

        val secondAttempt = createContext(channelId, ticketId);
        assertEquals(CasWebflowConstants.TRANSITION_ID_ERROR, qrAuthenticationValidateWebSocketChannelAction.execute(secondAttempt).getId());
    }

    @Test
    void verifyTokenOfDeviceIsNotAccepted() throws Throwable {
        val context = createContext(UUID.randomUUID().toString(), "token");
        context.setParameter("deviceId", "abcdefgh987654321");
        assertEquals(CasWebflowConstants.TRANSITION_ID_ERROR, qrAuthenticationValidateWebSocketChannelAction.execute(context).getId());

        val withoutTicket = MockRequestContext.create(applicationContext);
        assertEquals(CasWebflowConstants.TRANSITION_ID_ERROR, qrAuthenticationValidateWebSocketChannelAction.execute(withoutTicket).getId());
    }

    private MockRequestContext createContext(final String channelId, final String ticketId) throws Exception {
        val context = MockRequestContext.create(applicationContext);
        context.getFlowScope().put("qrChannel", channelId);
        context.setParameter(TokenConstants.PARAMETER_NAME_TOKEN, ticketId);
        return context;
    }

    private String createTicket(final String channelId) throws Throwable {
        val factory = (TransientSessionTicketFactory<TransientSessionTicket>) ticketFactory.get(TransientSessionTicket.class);
        val ticket = factory.create(CollectionUtils.<String, Serializable>wrap(
            QRAuthenticationConstants.QR_AUTHENTICATION_CHANNEL_ID, channelId,
            QRAuthenticationConstants.QR_AUTHENTICATION_DEVICE_ID, "abcdefgh987654321",
            TokenConstants.PARAMETER_NAME_TOKEN, "token"));
        return ticketRegistry.addTicket(ticket).getId();
    }
}
