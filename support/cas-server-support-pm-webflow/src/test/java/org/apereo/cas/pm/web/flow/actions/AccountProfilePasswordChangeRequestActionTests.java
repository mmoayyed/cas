package org.apereo.cas.pm.web.flow.actions;

import module java.base;
import org.apereo.cas.authentication.AuthenticationManager;
import org.apereo.cas.authentication.DefaultAuthenticationBuilder;
import org.apereo.cas.config.CasCoreWebflowAutoConfiguration;
import org.apereo.cas.mock.MockTicketGrantingTicket;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.ticket.InvalidTicketException;
import org.apereo.cas.ticket.TicketGrantingTicket;
import org.apereo.cas.util.MockRequestContext;
import org.apereo.cas.web.flow.CasWebflowConstants;
import org.apereo.cas.web.support.WebUtils;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.webflow.execution.Action;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link AccountProfilePasswordChangeRequestActionTests}.
 *
 * @author Misagh Moayyed
 * @since 6.6.0
 */
@Tag("WebflowAccountActions")
@TestPropertySource(properties = "CasFeatureModule.AccountManagement.enabled=true")
@ImportAutoConfiguration(CasCoreWebflowAutoConfiguration.class)
class AccountProfilePasswordChangeRequestActionTests extends BasePasswordManagementActionTests {
    @Autowired
    @Qualifier(CasWebflowConstants.ACTION_ID_ACCOUNT_PROFILE_PASSWORD_CHANGE_REQUEST)
    private Action accountProfilePasswordChangeRequestAction;

    @Test
    void verifyOperation() throws Throwable {
        val context = MockRequestContext.create(applicationContext);

        val tgt = new MockTicketGrantingTicket("casuser");
        WebUtils.putTicketGrantingTicketInScopes(context, tgt);
        WebUtils.putTicketGrantingTicket(context, tgt);
        ticketRegistry.addTicket(tgt);

        val result = accountProfilePasswordChangeRequestAction.execute(context);
        assertEquals(CasWebflowConstants.TRANSITION_ID_SUCCESS, result.getId());
        assertNotNull(WebUtils.getServiceRedirectUrl(context));
        assertThrows(InvalidTicketException.class, () -> ticketRegistry.getTicket(tgt.getId(), TicketGrantingTicket.class));
    }

    /**
     * A single sign-on session in which an account acts as another (surrogate authentication) is not sent to reset the
     * password of the impersonated account, and the session is kept.
     */
    @Test
    void verifyImpersonationIsRefused() throws Throwable {
        val context = MockRequestContext.create(applicationContext);
        val authentication = DefaultAuthenticationBuilder.newInstance(RegisteredServiceTestUtils.getPrincipal("impersonated"))
            .addAttribute(AuthenticationManager.AUTHENTICATION_IMPERSONATION_ATTRIBUTE, Boolean.TRUE)
            .build();
        val tgt = new MockTicketGrantingTicket(authentication);
        WebUtils.putTicketGrantingTicketInScopes(context, tgt);
        WebUtils.putTicketGrantingTicket(context, tgt);
        ticketRegistry.addTicket(tgt);

        val result = accountProfilePasswordChangeRequestAction.execute(context);
        assertEquals(CasWebflowConstants.TRANSITION_ID_ERROR, result.getId());
        assertNull(WebUtils.getServiceRedirectUrl(context));
        assertNotNull(ticketRegistry.getTicket(tgt.getId(), TicketGrantingTicket.class));
    }
}
