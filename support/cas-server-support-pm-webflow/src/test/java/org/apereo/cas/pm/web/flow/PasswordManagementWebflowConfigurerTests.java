package org.apereo.cas.pm.web.flow;

import module java.base;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.authentication.Credential;
import org.apereo.cas.authentication.DefaultAuthenticationBuilder;
import org.apereo.cas.authentication.MultifactorAuthenticationProvider;
import org.apereo.cas.authentication.credential.BasicIdentifiableCredential;
import org.apereo.cas.authentication.credential.OneTimeTokenCredential;
import org.apereo.cas.authentication.credential.UsernamePasswordCredential;
import org.apereo.cas.config.CasPasswordManagementAutoConfiguration;
import org.apereo.cas.config.CasPasswordManagementWebflowAutoConfiguration;
import org.apereo.cas.config.CasSimpleMultifactorAuthenticationAutoConfiguration;
import org.apereo.cas.pm.PasswordManagementService;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.throttle.AuthenticationThrottlingExecutionPlanConfigurer;
import org.apereo.cas.throttle.DefaultAuthenticationThrottlingExecutionPlan;
import org.apereo.cas.util.MockRequestContext;
import org.apereo.cas.web.flow.BaseWebflowConfigurerTests;
import org.apereo.cas.web.flow.CasWebflowConfigurer;
import org.apereo.cas.web.flow.CasWebflowConstants;
import org.apereo.cas.web.flow.actions.ConsumerExecutionAction;
import org.apereo.cas.web.flow.configurer.CasMultifactorWebflowCustomizer;
import org.apereo.cas.web.support.ThrottledSubmissionHandlerInterceptor;
import org.apereo.cas.web.support.WebUtils;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.servlet.HandlerAdapter;
import org.springframework.webflow.engine.ActionState;
import org.springframework.webflow.engine.Flow;
import org.springframework.webflow.engine.TransitionableState;
import org.springframework.webflow.execution.Action;
import org.springframework.webflow.mvc.servlet.FlowHandler;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link PasswordManagementWebflowConfigurerTests}.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@Tag("WebflowConfig")
class PasswordManagementWebflowConfigurerTests {

    @TestPropertySource(properties = {
        "cas.authn.pm.reset.security-questions-enabled=false",
        "cas.authn.pm.core.enabled=false"
    })
    @ImportAutoConfiguration({
        CasPasswordManagementAutoConfiguration.class,
        CasPasswordManagementWebflowAutoConfiguration.class
    })
    @Nested
    class DisabledTests extends BaseWebflowConfigurerTests {
        @Autowired
        @Qualifier("passwordResetHandlerAdapter")
        private HandlerAdapter passwordResetHandlerAdapter;

        @Autowired
        @Qualifier(CasWebflowConstants.ACTION_ID_PASSWORD_RESET_VERIFY_SECURITY_QUESTIONS)
        private Action verifySecurityQuestionsAction;

        @Test
        void verifyOperation() throws Throwable {
            assertFalse(casWebflowExecutionPlan.getWebflowConfigurers().isEmpty());
            val flow = (Flow) this.flowDefinitionRegistry.getFlowDefinition(CasWebflowConfigurer.FLOW_ID_LOGIN);
            assertNotNull(flow);
            var state = (TransitionableState) flow.getState(CasWebflowConstants.STATE_ID_AUTHENTICATION_BLOCKED);
            assertNotNull(state);
            state = (TransitionableState) flow.getState(CasWebflowConstants.STATE_ID_INVALID_WORKSTATION);
            assertNotNull(state);
            state = (TransitionableState) flow.getState(CasWebflowConstants.STATE_ID_INVALID_AUTHENTICATION_HOURS);
            assertNotNull(state);
            state = (TransitionableState) flow.getState(CasWebflowConstants.STATE_ID_ACCOUNT_LOCKED);
            assertNotNull(state);
            state = (TransitionableState) flow.getState(CasWebflowConstants.STATE_ID_ACCOUNT_DISABLED);
            assertNotNull(state);
            state = (TransitionableState) flow.getState(CasWebflowConstants.STATE_ID_PASSWORD_UPDATE_SUCCESS);
            assertNotNull(state);

            val handler = mock(FlowHandler.class);
            when(handler.getFlowId()).thenReturn(CasWebflowConfigurer.FLOW_ID_PASSWORD_RESET);
            assertTrue(passwordResetHandlerAdapter.supports(handler));

            val context = MockRequestContext.create(applicationContext);
            assertEquals(CasWebflowConstants.TRANSITION_ID_SUCCESS, verifySecurityQuestionsAction.execute(context).getId());

            state = (TransitionableState) flow.getState(CasWebflowConstants.STATE_ID_EXPIRED_PASSWORD);
            assertNotNull(state);
            state = (TransitionableState) flow.getState(CasWebflowConstants.STATE_ID_MUST_CHANGE_PASSWORD);
            assertNotNull(state);
        }
    }

    @Nested
    @TestPropertySource(properties = "cas.authn.pm.core.enabled=true")
    @ImportAutoConfiguration({
        CasSimpleMultifactorAuthenticationAutoConfiguration.class,
        CasPasswordManagementAutoConfiguration.class,
        CasPasswordManagementWebflowAutoConfiguration.class
    })
    class EnabledTests extends BaseWebflowConfigurerTests {
        @Autowired
        @Qualifier("casSimpleMultifactorAuthenticationProvider")
        private MultifactorAuthenticationProvider casSimpleMultifactorAuthenticationProvider;

        @Autowired
        @Qualifier("passwordResetHandlerAdapter")
        private HandlerAdapter passwordResetHandlerAdapter;

        @Autowired
        @Qualifier(CasWebflowConstants.ACTION_ID_PASSWORD_RESET_VERIFY_SECURITY_QUESTIONS)
        private Action verifySecurityQuestionsAction;

        @Autowired
        @Qualifier("passwordManagementMultifactorWebflowCustomizer")
        private CasMultifactorWebflowCustomizer passwordManagementMultifactorWebflowCustomizer;

        @Autowired
        @Qualifier("passwordManagementAuthenticationThrottlingExecutionPlanConfigurer")
        private AuthenticationThrottlingExecutionPlanConfigurer passwordManagementAuthenticationThrottlingExecutionPlanConfigurer;

        /**
         * Authentication throttling keys a submission of the answers to the security questions by the account the reset
         * flow verified, whatever username the submission sends along; other states of the reset flow name no account.
         */
        @Test
        void verifyThrottlingKeysSecurityQuestionsByAccountOfFlow() throws Throwable {
            val plan = new DefaultAuthenticationThrottlingExecutionPlan();
            passwordManagementAuthenticationThrottlingExecutionPlanConfigurer.configureAuthenticationThrottlingExecutionPlan(plan);
            val flow = (Flow) flowDefinitionRegistry.getFlowDefinition(CasWebflowConfigurer.FLOW_ID_PASSWORD_RESET);
            val context = MockRequestContext.create(applicationContext);
            context.setActiveFlow(flow);
            context.setParameter("username", "random-" + UUID.randomUUID());
            val session = context.getMockFlowExecutionContext().getMockActiveSession();
            session.setState(flow.getStateInstance(CasWebflowConstants.STATE_ID_SECURITY_QUESTIONS_VIEW));
            val execution = context.getFlowExecutionContext();
            assertNull(plan.resolveLoginFlowStepUsername(execution));

            PasswordManagementWebflowUtils.putPasswordResetUsername(context, "casuser");
            assertEquals("casuser", plan.resolveLoginFlowStepUsername(execution));
            session.setState(flow.getStateInstance(CasWebflowConstants.STATE_ID_PASSWORD_RESET_ERROR_VIEW));
            assertNull(plan.resolveLoginFlowStepUsername(execution));
        }

        /**
         * A password change asked for at sign-in ({@code doChangePassword=true}) is only offered when a password was
         * typed in this flow by the account the flow authenticated; a certificate, an external identity provider, a
         * single sign-on session or a multifactor step-up proves no current password.
         */
        @Test
        void verifyPasswordChangeAfterLoginOnlyForPasswordSignIn() throws Throwable {
            val flow = (Flow) flowDefinitionRegistry.getFlowDefinition(CasWebflowConfigurer.FLOW_ID_LOGIN);
            val createTgt = (TransitionableState) flow.getState(CasWebflowConstants.STATE_ID_CREATE_TICKET_GRANTING_TICKET);
            val principal = RegisteredServiceTestUtils.getPrincipal("casuser");
            val passwordAuthentication = DefaultAuthenticationBuilder.newInstance(principal)
                .addCredential(new UsernamePasswordCredential("casuser", StringUtils.EMPTY)).build();

            assertFalse(requestsPasswordChange(createTgt, "true", DefaultAuthenticationBuilder.newInstance(principal)
                .addCredential(new BasicIdentifiableCredential("CN=casuser, OU=Example")).build(), null));
            assertFalse(requestsPasswordChange(createTgt, "true", passwordAuthentication, null));
            assertFalse(requestsPasswordChange(createTgt, "true", passwordAuthentication, new OneTimeTokenCredential("123456")));
            assertFalse(requestsPasswordChange(createTgt, "true", passwordAuthentication, new UsernamePasswordCredential("casuser", StringUtils.EMPTY)));
            assertFalse(requestsPasswordChange(createTgt, "true", passwordAuthentication, new UsernamePasswordCredential("someone-else", "P@ssw0rd")));
            assertFalse(requestsPasswordChange(createTgt, "false", passwordAuthentication, new UsernamePasswordCredential("casuser", "P@ssw0rd")));
            assertFalse(requestsPasswordChange(createTgt, null, passwordAuthentication, new UsernamePasswordCredential("casuser", "P@ssw0rd")));
            assertTrue(requestsPasswordChange(createTgt, "true", passwordAuthentication, new UsernamePasswordCredential("casuser", "P@ssw0rd")));
        }

        private boolean requestsPasswordChange(final TransitionableState createTgt, final @Nullable String parameter,
                                               final Authentication authentication, final @Nullable Credential flowCredential)
                throws Exception {
            val context = MockRequestContext.create(applicationContext);
            if (parameter != null) {
                context.setParameter(PasswordManagementService.PARAMETER_DO_CHANGE_PASSWORD, parameter);
            }
            WebUtils.putAuthentication(authentication, context);
            context.getFlowScope().put(CasWebflowConstants.VAR_ID_CREDENTIAL, flowCredential);
            executeConsumerExitActions(createTgt, context);
            return Boolean.TRUE.equals(context.getFlowScope().get(PasswordManagementService.PARAMETER_DO_CHANGE_PASSWORD));
        }

        /**
         * The flow remembers that a password change follows a sign-in only when the sign-in asked for one, and forgets
         * it as soon as it handles a failed sign-in or shows the login form again.
         */
        @Test
        void verifyPasswordChangeAfterLoginIsForgottenOnFailureAndLoginForm() throws Throwable {
            val flow = (Flow) flowDefinitionRegistry.getFlowDefinition(CasWebflowConfigurer.FLOW_ID_LOGIN);
            val check = (TransitionableState) flow.getState(CasWebflowConstants.STATE_ID_CHECK_DO_CHANGE_PASSWORD);
            val context = MockRequestContext.create(applicationContext);
            executeConsumerEntryActions(check, context);
            assertEquals(Boolean.FALSE, context.getFlowScope().get(PasswordManagementWebflowUtils.ATTRIBUTE_PASSWORD_CHANGE_AFTER_LOGIN));
            context.getFlowScope().put(PasswordManagementService.PARAMETER_DO_CHANGE_PASSWORD, Boolean.TRUE);
            executeConsumerEntryActions(check, context);
            assertEquals(Boolean.TRUE, context.getFlowScope().get(PasswordManagementWebflowUtils.ATTRIBUTE_PASSWORD_CHANGE_AFTER_LOGIN));

            for (val stateId : List.of(CasWebflowConstants.STATE_ID_HANDLE_AUTHN_FAILURE,
                CasWebflowConstants.STATE_ID_INIT_LOGIN_FORM, CasWebflowConstants.STATE_ID_VIEW_LOGIN_FORM)) {
                context.getFlowScope().put(PasswordManagementWebflowUtils.ATTRIBUTE_PASSWORD_CHANGE_AFTER_LOGIN, Boolean.TRUE);
                context.getFlowScope().put(PasswordManagementService.PARAMETER_DO_CHANGE_PASSWORD, Boolean.TRUE);
                executeConsumerEntryActions((TransitionableState) flow.getState(stateId), context);
                assertFalse(context.getFlowScope().contains(PasswordManagementWebflowUtils.ATTRIBUTE_PASSWORD_CHANGE_AFTER_LOGIN), stateId);
                assertFalse(context.getFlowScope().contains(PasswordManagementService.PARAMETER_DO_CHANGE_PASSWORD), stateId);
            }
        }

        private static void executeConsumerEntryActions(final TransitionableState state, final MockRequestContext context) throws Exception {
            for (val action : state.getEntryActionList().toArray()) {
                if (action instanceof final ConsumerExecutionAction consumer) {
                    consumer.execute(context);
                }
            }
        }

        private static void executeConsumerExitActions(final TransitionableState state, final MockRequestContext context) throws Exception {
            for (val action : state.getExitActionList().toArray()) {
                if (action instanceof final ConsumerExecutionAction consumer) {
                    consumer.execute(context);
                }
            }
        }

        @Test
        void verifyOperation() throws Throwable {
            assertFalse(casWebflowExecutionPlan.getWebflowConfigurers().isEmpty());
            val flow = (Flow) flowDefinitionRegistry.getFlowDefinition(CasWebflowConfigurer.FLOW_ID_LOGIN);
            assertNotNull(flow);
            var state = (TransitionableState) flow.getState(CasWebflowConstants.STATE_ID_AUTHENTICATION_BLOCKED);
            assertNotNull(state);
            state = (TransitionableState) flow.getState(CasWebflowConstants.STATE_ID_INVALID_WORKSTATION);
            assertNotNull(state);
            state = (TransitionableState) flow.getState(CasWebflowConstants.STATE_ID_INVALID_AUTHENTICATION_HOURS);
            assertNotNull(state);
            state = (TransitionableState) flow.getState(CasWebflowConstants.STATE_ID_ACCOUNT_LOCKED);
            assertNotNull(state);
            state = (TransitionableState) flow.getState(CasWebflowConstants.STATE_ID_ACCOUNT_DISABLED);
            assertNotNull(state);
            state = (TransitionableState) flow.getState(CasWebflowConstants.STATE_ID_PASSWORD_UPDATE_SUCCESS);
            assertNotNull(state);

            val webflowAttributeMappings = passwordManagementMultifactorWebflowCustomizer.getWebflowAttributeMappings();
            assertTrue(webflowAttributeMappings.contains(CasWebflowConstants.ATTRIBUTE_PASSWORD_MANAGEMENT_QUERY));
            assertTrue(webflowAttributeMappings.contains(CasWebflowConstants.ATTRIBUTE_PASSWORD_MANAGEMENT_REQUEST));
            assertTrue(webflowAttributeMappings.contains(CasWebflowConstants.ATTRIBUTE_AUTHENTICATION));
            assertTrue(webflowAttributeMappings.contains(CasWebflowConstants.ATTRIBUTE_AUTHENTICATION_RESULT_BUILDER));

            val handler = mock(FlowHandler.class);
            when(handler.getFlowId()).thenReturn(CasWebflowConfigurer.FLOW_ID_PASSWORD_RESET);
            assertTrue(passwordResetHandlerAdapter.supports(handler));

            val startState = (ActionState) flow.getStartState();
            assertEquals(CasWebflowConstants.STATE_ID_PASSWORD_RESET_SUBFLOW,
                startState.getTransition(CasWebflowConstants.TRANSITION_ID_RESUME_RESET_PASSWORD).getTargetStateId());

            val context = MockRequestContext.create(applicationContext);
            assertEquals(CasWebflowConstants.TRANSITION_ID_ERROR, verifySecurityQuestionsAction.execute(context).getId());
            assertTrue(ThrottledSubmissionHandlerInterceptor.getAuthenticatedUsernames(context.getHttpServletRequest()).isEmpty());

            state = (TransitionableState) flow.getState(CasWebflowConstants.STATE_ID_EXPIRED_PASSWORD);
            assertNotNull(state);
            state = (TransitionableState) flow.getState(CasWebflowConstants.STATE_ID_MUST_CHANGE_PASSWORD);
            assertNotNull(state);

            state = (TransitionableState) flow.getState(CasWebflowConstants.STATE_ID_PASSWORD_CHANGE);
            assertNotNull(state);

            val event = StreamSupport.stream(flow.getStartActionList().spliterator(), false)
                .filter(ConsumerExecutionAction.class::isInstance)
                .findFirst()
                .orElseThrow()
                .execute(context);
            assertNull(event);
            assertTrue(WebUtils.isPasswordManagementEnabled(context));
            assertTrue(WebUtils.isForgotUsernameEnabled(context));

            val passwordResetFlow = (Flow) flowDefinitionRegistry.getFlowDefinition(CasWebflowConfigurer.FLOW_ID_PASSWORD_RESET);
            val sendAcct = (TransitionableState) passwordResetFlow.getState(CasWebflowConstants.STATE_ID_INIT_PASSWORD_RESET);
            assertEquals(sendAcct.getTransition(casSimpleMultifactorAuthenticationProvider.getId()).getTargetStateId(),
                casSimpleMultifactorAuthenticationProvider.getId());
        }
    }
}

