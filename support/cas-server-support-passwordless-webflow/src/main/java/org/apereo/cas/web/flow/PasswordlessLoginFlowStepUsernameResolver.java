package org.apereo.cas.web.flow;

import module java.base;
import org.apereo.cas.api.PasswordlessUserAccount;
import org.apereo.cas.throttle.LoginFlowStepUsernameResolver;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.webflow.execution.FlowExecutionContext;

/**
 * This is {@link PasswordlessLoginFlowStepUsernameResolver}, which names, for authentication throttling, the account
 * whose token the passwordless token form checks: the account the user named first and the flow selected and kept in
 * its flow scope, never the username a token submission sends along. Only the token form is such a step; at the form
 * that asks for the user's identifier, the username the user submits is the one to key on.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
public class PasswordlessLoginFlowStepUsernameResolver implements LoginFlowStepUsernameResolver {

    @Override
    public @Nullable String resolve(final FlowExecutionContext execution) {
        val session = execution.getActiveSession();
        if (!CasWebflowConfigurer.FLOW_ID_LOGIN.equals(session.getDefinition().getId())
            || !CasWebflowConstants.STATE_ID_PASSWORDLESS_DISPLAY.equals(session.getState().getId())) {
            return null;
        }
        return Optional.ofNullable(PasswordlessWebflowUtils.getPasswordlessAuthenticationAccount(session, PasswordlessUserAccount.class))
            .map(PasswordlessUserAccount::getUsername)
            .map(StringUtils::trimToNull)
            .orElse(null);
    }
}
