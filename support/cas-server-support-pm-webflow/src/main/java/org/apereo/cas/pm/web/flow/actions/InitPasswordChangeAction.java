package org.apereo.cas.pm.web.flow.actions;

import module java.base;
import org.apereo.cas.authentication.Credential;
import org.apereo.cas.authentication.credential.UsernamePasswordCredential;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.pm.web.flow.PasswordManagementWebflowUtils;
import org.apereo.cas.web.flow.CasWebflowConfigurer;
import org.apereo.cas.web.flow.actions.BaseCasWebflowAction;
import org.apereo.cas.web.support.WebUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.springframework.webflow.execution.Event;
import org.springframework.webflow.execution.RequestContext;

/**
 * This is {@link InitPasswordChangeAction}, which prepares the password change form and names the account whose
 * password changes. After a successful sign-in, that is the account whose password was typed in this flow: the flow's
 * own credential, accepted only when it carries a password and the authentication of the flow holds a password
 * credential with the same id; otherwise no change is offered. The credential of a failed attempt kept in the
 * conversation names the account only when
 * the sign-in was refused because its password must change. That credential is removed once a sign-in succeeds and set
 * again by every failure, so while it is there the change never follows a successful sign-in, whatever the flow
 * remembers of an earlier one.
 *
 * @author Misagh Moayyed
 * @since 5.0.0
 */
@RequiredArgsConstructor
@Slf4j
public class InitPasswordChangeAction extends BaseCasWebflowAction {
    private final CasConfigurationProperties casProperties;

    @Override
    protected @Nullable Event doExecuteInternal(final RequestContext requestContext) {
        val core = casProperties.getAuthn().getPm().getCore();
        WebUtils.putPasswordPolicyPattern(requestContext, core.getPasswordPolicyPattern());
        requestContext.getFlowScope().put("passwordPolicyCharacterSet", core.getPasswordPolicyCharacterSet());
        requestContext.getFlowScope().put("passwordPolicyPasswordLength", core.getPasswordPolicyPasswordLength());

        val afterLogin = PasswordManagementWebflowUtils.isPasswordChangeAfterLogin(requestContext)
            && !requestContext.getConversationScope().contains(Credential.class.getName());
        val upc = afterLogin ? getAuthenticatedCredential(requestContext) : getCredentialFromWebflow(requestContext);
        if (upc == null && afterLogin) {
            PasswordManagementWebflowUtils.removePasswordResetUsername(requestContext);
        }
        if (upc != null) {
            LOGGER.debug("Restoring credential [{}] for password management", upc);
            WebUtils.putCredential(requestContext, upc);
            PasswordManagementWebflowUtils.putPasswordResetUsername(requestContext, upc.getId());
        }
        return null;
    }

    /**
     * The credential of the account that signed in with a password typed in this flow, whose password serves as the
     * current one. A sign-in without a password (X.509, SPNEGO, delegated authentication), a single sign-on session or
     * a multifactor step-up is offered no password change here: it would set a password without any proof of the
     * current one.
     *
     * @param requestContext the request context
     * @return the credential, or null without a password typed in this flow
     */
    protected @Nullable UsernamePasswordCredential getAuthenticatedCredential(final RequestContext requestContext) {
        val credential = PasswordManagementWebflowUtils.getPasswordSignInCredential(requestContext);
        if (credential == null) {
            LOGGER.warn("The password change after signing in is only offered to an account that typed its password in this flow");
        }
        return credential;
    }

    /**
     * The credential of the sign-in that was refused because its password must change: the one the failure event
     * carries, or the one the conversation kept from the failed attempt. The password reset flow, which verified its
     * account by other means, never takes the conversation's.
     *
     * @param requestContext the request context
     * @return the credential, or null
     */
    protected @Nullable UsernamePasswordCredential getCredentialFromWebflow(final RequestContext requestContext) {
        val attributes = requestContext.getCurrentEvent().getAttributes();
        if (!attributes.isEmpty() && attributes.contains(Credential.class.getName())) {
            return attributes.get(Credential.class.getName(), UsernamePasswordCredential.class);
        }
        if (CasWebflowConfigurer.FLOW_ID_PASSWORD_RESET.equals(requestContext.getActiveFlow().getId())) {
            return null;
        }
        return requestContext.getConversationScope().get(Credential.class.getName(), UsernamePasswordCredential.class);
    }
}
