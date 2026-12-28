package org.apereo.cas.pm.web.flow.actions;

import module java.base;
import org.apereo.cas.pm.PasswordResetUrlBuilder;
import org.apereo.cas.pm.web.flow.PasswordManagementWebflowUtils;
import org.apereo.cas.ticket.AuthenticationAwareTicket;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.web.flow.actions.BaseCasWebflowAction;
import org.apereo.cas.web.support.WebUtils;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.springframework.webflow.execution.Event;
import org.springframework.webflow.execution.RequestContext;

/**
 * This is {@link AccountProfilePasswordChangeRequestAction}, which ends the single sign-on session and sends the user to
 * reset the password of its account. A session in which an account acts as another (surrogate authentication) is
 * refused and kept: its principal is the impersonated account, whose password the impersonator never proved.
 *
 * @author Misagh Moayyed
 * @since 6.6.0
 */
@Slf4j
@RequiredArgsConstructor
@Getter
public class AccountProfilePasswordChangeRequestAction extends BaseCasWebflowAction {
    private final TicketRegistry ticketRegistry;

    private final PasswordResetUrlBuilder passwordResetUrlBuilder;

    @Override
    protected @Nullable Event doExecuteInternal(final RequestContext requestContext) throws Throwable {
        val tgt = WebUtils.getTicketGrantingTicket(requestContext);
        if (tgt instanceof final AuthenticationAwareTicket aat && PasswordManagementWebflowUtils.isImpersonation(aat.getAuthentication())) {
            LOGGER.warn("A single sign-on session that impersonates [{}] cannot change its password", aat.getAuthentication().getPrincipal().getId());
            WebUtils.addErrorMessageToContext(requestContext, "screen.account.password.change.impersonation",
                "The password of an account that is impersonated cannot be changed.");
            return error();
        }
        try {
            if (tgt instanceof final AuthenticationAwareTicket aat) {
                val principal = aat.getAuthentication().getPrincipal();
                val url = passwordResetUrlBuilder.build(principal.getId()).toExternalForm();
                LOGGER.debug("Redirecting password reset flow to [{}]", url);
                WebUtils.putServiceRedirectUrl(requestContext, url);
                return success(url);
            }
        } finally {
            ticketRegistry.deleteTicket(tgt);
        }
        return null;
    }
}
