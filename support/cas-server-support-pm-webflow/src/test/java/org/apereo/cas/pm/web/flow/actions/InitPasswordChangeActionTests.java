package org.apereo.cas.pm.web.flow.actions;

import module java.base;
import org.apereo.cas.authentication.Credential;
import org.apereo.cas.authentication.DefaultAuthenticationBuilder;
import org.apereo.cas.authentication.credential.BasicIdentifiableCredential;
import org.apereo.cas.authentication.credential.OneTimeTokenCredential;
import org.apereo.cas.authentication.credential.UsernamePasswordCredential;
import org.apereo.cas.pm.web.flow.PasswordManagementWebflowUtils;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.util.MockRequestContext;
import org.apereo.cas.web.flow.CasWebflowConfigurer;
import org.apereo.cas.web.flow.CasWebflowConstants;
import org.apereo.cas.web.support.WebUtils;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.webflow.core.collection.LocalAttributeMap;
import org.springframework.webflow.engine.Flow;
import org.springframework.webflow.execution.Event;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link InitPasswordChangeActionTests}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@Tag("WebflowActions")
class InitPasswordChangeActionTests extends BasePasswordManagementActionTests {
    @Test
    void verifyAction() throws Throwable {
        val context = MockRequestContext.create(applicationContext);
        val attributes = new LocalAttributeMap<Object>(CasWebflowConstants.TRANSITION_ID_ERROR, new FailedLoginException());
        attributes.put(Credential.class.getName(), RegisteredServiceTestUtils.getCredentialsWithSameUsernameAndPassword("casuser"));
        context.setCurrentEvent(new Event(this, "eventId", attributes));
        assertNull(initPasswordChangeAction.execute(context));
        assertNotNull(WebUtils.getPasswordPolicyPattern(context));
        assertNotNull(WebUtils.getCredential(context));
    }

    /**
     * The password change asked for right after signing in acts on the flow's typed credential, with its password as the
     * current one, only when the authentication of the flow holds a password credential with the same id; a flow
     * credential of another account is offered no change. The credential of an earlier failed attempt is gone from the
     * conversation by then: {@code CreateTicketGrantingTicketAction} removes it.
     */
    @Test
    void verifyPasswordChangeAfterLoginActsOnSignedInAccountOnly() throws Throwable {
        val context = MockRequestContext.create(applicationContext);
        val signedIn = new UsernamePasswordCredential("attacker", "Att@ck3r");
        val principal = RegisteredServiceTestUtils.getPrincipal("attacker");
        val authentication = DefaultAuthenticationBuilder.newInstance(principal)
            .addCredential(new UsernamePasswordCredential("attacker", StringUtils.EMPTY))
            .build();
        WebUtils.putAuthentication(authentication, context);
        WebUtils.putCredential(context, signedIn);
        context.getFlowScope().put(PasswordManagementWebflowUtils.ATTRIBUTE_PASSWORD_CHANGE_AFTER_LOGIN, Boolean.TRUE);
        context.setCurrentEvent(new Event(this, CasWebflowConstants.TRANSITION_ID_SUCCESS));

        assertNull(initPasswordChangeAction.execute(context));
        assertEquals("attacker", PasswordManagementWebflowUtils.getPasswordResetUsername(context));
        val credential = Objects.requireNonNull(WebUtils.getCredential(context, UsernamePasswordCredential.class));
        assertEquals("attacker", credential.getId());
        assertEquals("Att@ck3r", credential.toPassword());

        WebUtils.putCredential(context, new UsernamePasswordCredential("victim", "Wr0ng-guess"));
        assertNull(initPasswordChangeAction.execute(context));
        assertNull(PasswordManagementWebflowUtils.getPasswordResetUsername(context));
    }

    /**
     * An authentication that holds a password credential is not enough: a single sign-on session or a multifactor
     * step-up reuses the stored authentication, whose password credential was cleared. Without a password typed in
     * this flow (no flow credential, a one-time code, a password credential without a password), no change is offered.
     */
    @Test
    void verifyNoPasswordChangeAfterLoginWithoutPasswordTypedInFlow() throws Throwable {
        val principal = RegisteredServiceTestUtils.getPrincipal("casuser");
        val authentication = DefaultAuthenticationBuilder.newInstance(principal)
            .addCredential(new UsernamePasswordCredential("casuser", StringUtils.EMPTY))
            .build();
        for (val flowCredential : Arrays.asList(null, new OneTimeTokenCredential("123456"),
            new UsernamePasswordCredential("casuser", StringUtils.EMPTY))) {
            val context = MockRequestContext.create(applicationContext);
            WebUtils.putAuthentication(authentication, context);
            context.getFlowScope().put(CasWebflowConstants.VAR_ID_CREDENTIAL, flowCredential);
            PasswordManagementWebflowUtils.putPasswordResetUsername(context, "casuser");
            context.getFlowScope().put(PasswordManagementWebflowUtils.ATTRIBUTE_PASSWORD_CHANGE_AFTER_LOGIN, Boolean.TRUE);
            context.setCurrentEvent(new Event(this, CasWebflowConstants.TRANSITION_ID_SUCCESS));
            assertNull(initPasswordChangeAction.execute(context));
            assertNull(PasswordManagementWebflowUtils.getPasswordResetUsername(context));
            assertNull(PasswordManagementWebflowUtils.getPasswordSignInCredential(context));
        }
    }

    /**
     * A sign-in refused because its password must change names the account through the credential the conversation
     * kept from that attempt.
     */
    @Test
    void verifyMustChangePasswordUsesFailedCredential() throws Throwable {
        val context = MockRequestContext.create(applicationContext);
        context.getConversationScope().put(Credential.class.getName(), new UsernamePasswordCredential("mustchange", "0ldP@ss"));
        context.setCurrentEvent(new Event(this, "AccountPasswordMustChangeException"));
        assertNull(initPasswordChangeAction.execute(context));
        assertEquals("mustchange", PasswordManagementWebflowUtils.getPasswordResetUsername(context));
        assertEquals("0ldP@ss", Objects.requireNonNull(WebUtils.getCredential(context, UsernamePasswordCredential.class)).toPassword());
    }

    /**
     * The password reset flow verified its account by the reset link or the single sign-on session; a credential the
     * conversation kept from a failed sign-in does not replace it.
     */
    @Test
    void verifyPasswordResetFlowIgnoresFailedCredential() throws Throwable {
        val context = MockRequestContext.create(applicationContext);
        val flow = new Flow(CasWebflowConfigurer.FLOW_ID_PASSWORD_RESET);
        flow.setApplicationContext(applicationContext);
        context.setActiveFlow(flow);
        context.getConversationScope().put(Credential.class.getName(), new UsernamePasswordCredential("victim", "Wr0ng-guess"));
        PasswordManagementWebflowUtils.putPasswordResetUsername(context, "casuser");
        val credential = new UsernamePasswordCredential();
        credential.setUsername("casuser");
        WebUtils.putCredential(context, credential);
        context.setCurrentEvent(new Event(this, CasWebflowConstants.TRANSITION_ID_SUCCESS));
        assertNull(initPasswordChangeAction.execute(context));
        assertEquals("casuser", PasswordManagementWebflowUtils.getPasswordResetUsername(context));
        assertEquals("casuser", Objects.requireNonNull(WebUtils.getCredential(context)).getId());
    }

    /**
     * A sign-in without a password (a certificate, SPNEGO, an external identity provider) is offered no password
     * change after signing in: it would set a password without any proof of the current one.
     */
    @Test
    void verifyNoPasswordChangeAfterLoginWithoutPassword() throws Throwable {
        val context = MockRequestContext.create(applicationContext);
        val principal = RegisteredServiceTestUtils.getPrincipal("casuser");
        val authentication = DefaultAuthenticationBuilder.newInstance(principal)
            .addCredential(new BasicIdentifiableCredential("CN=casuser, OU=Example"))
            .build();
        WebUtils.putAuthentication(authentication, context);
        PasswordManagementWebflowUtils.putPasswordResetUsername(context, "casuser");
        context.getFlowScope().put(PasswordManagementWebflowUtils.ATTRIBUTE_PASSWORD_CHANGE_AFTER_LOGIN, Boolean.TRUE);
        context.setCurrentEvent(new Event(this, CasWebflowConstants.TRANSITION_ID_SUCCESS));

        assertNull(initPasswordChangeAction.execute(context));
        assertNull(PasswordManagementWebflowUtils.getPasswordResetUsername(context));
        assertNull(WebUtils.getCredential(context));
    }

    /**
     * One flow: an account signs in but is refused the service and the login form comes back, then another account
     * signs in with a password that must change. The change names the account that just failed, never the one whose
     * authentication the flow still remembers.
     */
    @Test
    void verifyMustChangePasswordAfterEarlierSignInOfSameFlow() throws Throwable {
        val context = MockRequestContext.create(applicationContext);
        val principal = RegisteredServiceTestUtils.getPrincipal("first-account");
        WebUtils.putAuthentication(DefaultAuthenticationBuilder.newInstance(principal)
            .addCredential(new UsernamePasswordCredential("first-account", StringUtils.EMPTY))
            .build(), context);
        context.getFlowScope().put(PasswordManagementWebflowUtils.ATTRIBUTE_PASSWORD_CHANGE_AFTER_LOGIN, Boolean.TRUE);
        context.getConversationScope().put(Credential.class.getName(), new UsernamePasswordCredential("mustchange", "0ldP@ss"));
        context.setCurrentEvent(new Event(this, "AccountPasswordMustChangeException"));

        assertNull(initPasswordChangeAction.execute(context));
        assertEquals("mustchange", PasswordManagementWebflowUtils.getPasswordResetUsername(context));
        val credential = Objects.requireNonNull(WebUtils.getCredential(context, UsernamePasswordCredential.class));
        assertEquals("mustchange", credential.getId());
        assertEquals("0ldP@ss", credential.toPassword());
    }
}
