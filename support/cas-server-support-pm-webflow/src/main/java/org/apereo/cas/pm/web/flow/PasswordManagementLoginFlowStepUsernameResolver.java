package org.apereo.cas.pm.web.flow;

import module java.base;
import org.apereo.cas.throttle.LoginFlowStepUsernameResolver;
import org.apereo.cas.web.flow.CasWebflowConfigurer;
import org.apereo.cas.web.flow.CasWebflowConstants;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.webflow.execution.FlowExecutionContext;

/**
 * This is {@link PasswordManagementLoginFlowStepUsernameResolver}, which names, for authentication throttling, the
 * account whose security questions the password reset flow asks: the account of the reset request the flow verified and
 * kept in its flow scope, never the username a submission of the answers sends along.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
public class PasswordManagementLoginFlowStepUsernameResolver implements LoginFlowStepUsernameResolver {

    @Override
    public @Nullable String resolve(final FlowExecutionContext execution) {
        val session = execution.getActiveSession();
        if (!CasWebflowConfigurer.FLOW_ID_PASSWORD_RESET.equals(session.getDefinition().getId())
            || !CasWebflowConstants.STATE_ID_SECURITY_QUESTIONS_VIEW.equals(session.getState().getId())) {
            return null;
        }
        return StringUtils.trimToNull(PasswordManagementWebflowUtils.getPasswordResetUsername(session));
    }
}
