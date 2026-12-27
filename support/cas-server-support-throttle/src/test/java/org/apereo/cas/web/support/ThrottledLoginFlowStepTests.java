package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.CasProtocolConstants;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.authentication.Credential;
import org.apereo.cas.authentication.DefaultAuthenticationBuilder;
import org.apereo.cas.authentication.DefaultAuthenticationHandlerExecutionResult;
import org.apereo.cas.authentication.credential.BasicIdentifiableCredential;
import org.apereo.cas.authentication.credential.UsernamePasswordCredential;
import org.apereo.cas.authentication.principal.Principal;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.throttle.AuthenticationThrottlingExecutionPlanConfigurer;
import org.apereo.cas.throttle.InProgressLoginFlowAuthentication;
import org.apereo.cas.throttle.ThrottledRequestFilter;
import org.apereo.cas.util.RandomUtils;
import org.apereo.cas.web.flow.CasWebflowConfigurer;
import org.apereo.cas.web.flow.CasWebflowConstants;
import org.apereo.cas.web.flow.executor.CasFlowExecutor;
import lombok.val;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.webflow.core.collection.LocalAttributeMap;
import org.springframework.webflow.definition.FlowDefinition;
import org.springframework.webflow.definition.StateDefinition;
import org.springframework.webflow.execution.FlowExecution;
import org.springframework.webflow.execution.FlowExecutionKey;
import org.springframework.webflow.execution.FlowSession;
import org.springframework.webflow.execution.repository.FlowExecutionRepository;
import org.springframework.webflow.execution.repository.NoSuchFlowExecutionException;
import org.springframework.webflow.executor.FlowExecutor;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Steps of the login flow that follow a sign-in, such as multifactor token submissions, or that follow the user naming
 * their account, such as a passwordless token form, are throttled by the account the flow established, read from the
 * flow execution the request resumes, never by the username the request sends along. The executor of the login flow is
 * replaced by one whose executions the tests register.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Tag("AuthenticationThrottling")
@ExtendWith(CasTestExtension.class)
@SpringBootTest(classes = {
    ThrottledLoginFlowStepTests.LoginFlowTestConfiguration.class,
    BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class
}, properties = {
    "cas.authn.throttle.failure.range-seconds=60",
    "cas.authn.throttle.failure.threshold=3",
    "cas.authn.throttle.failure.address-concurrency-factor=5",
    "cas.authn.throttle.failure.account-threshold=10"
})
@EnableConfigurationProperties(CasConfigurationProperties.class)
class ThrottledLoginFlowStepTests {
    private static final String TOKEN_FORM_STATE_ID = "tokenFormView";

    private static final String SELECTED_ACCOUNT_ATTRIBUTE = "selectedAccount";

    @Autowired
    @Qualifier(ThrottledSubmissionHandlerInterceptor.BEAN_NAME)
    private ThrottledSubmissionHandlerInterceptor throttle;

    @Autowired
    @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
    private ThrottledSubmissionsStore<ThrottledSubmission> store;

    @Autowired
    @Qualifier("loginFlowExecutions")
    private LoginFlowExecutions executions;

    private static String newAddress() {
        return "10.81.%s.%s".formatted(RandomUtils.nextInt(1, 255), RandomUtils.nextInt(1, 255));
    }

    private static MockHttpServletRequest newLoginFlowRequest(final String address, final String execution,
                                                              final @Nullable String username) {
        val request = new MockHttpServletRequest(HttpMethod.POST.name(), "/cas/login");
        request.setServletPath(CasProtocolConstants.ENDPOINT_LOGIN);
        request.setRemoteAddr(address);
        request.addParameter(CasWebflowConstants.PARAMETER_FLOW_EXECUTION_KEY, execution);
        if (username != null) {
            request.addParameter(CasProtocolConstants.PARAMETER_USERNAME, username);
        }
        ClientInfoHolder.setClientInfo(ClientInfo.from(request));
        return request;
    }

    private static String keyOf(final String address, final String username) {
        return address + ';' + ThrottledRequestFilter.foldUsername(Objects.requireNonNull(ThrottledRequestFilter.normalizeUsername(username)));
    }

    private static Authentication newAuthentication(final String principal, final Credential... credentials) {
        return newAuthentication(principal, principal, credentials);
    }

    /**
     * An authentication of the given principal whose username and password credentials a handler checked as a copy with
     * the username trimmed and in lower case, as handlers transform usernames, establishing the handler principal.
     */
    private static Authentication newAuthentication(final String principal, final String handlerPrincipal, final Credential... credentials) {
        val builder = new DefaultAuthenticationBuilder(CoreAuthenticationTestUtils.getPrincipal(principal));
        Arrays.stream(credentials).forEach(credential -> {
            builder.addCredential(credential);
            if (credential instanceof final UsernamePasswordCredential submitted) {
                val checked = new UsernamePasswordCredential(submitted.getUsername().trim().toLowerCase(Locale.ROOT), "Mellon");
                checked.setCredentialMetadata(submitted.getCredentialMetadata());
                builder.addSuccess("handler-" + UUID.randomUUID(), new DefaultAuthenticationHandlerExecutionResult("handler", checked,
                    CoreAuthenticationTestUtils.getPrincipal(handlerPrincipal), new ArrayList<>()));
            }
        });
        return builder.build();
    }

    private static MockHttpServletResponse newResponse(final int status) {
        val response = new MockHttpServletResponse();
        response.setStatus(status);
        return response;
    }

    /**
     * Multifactor token guesses sent together, each with a username of its own, count for the user who signed in: no
     * more of them get through than the threshold, their failures count for that user at the address and from every
     * address, and none count under the usernames sent along.
     */
    @Test
    void verifyTokenGuessesCountForSignedInUser() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val address = newAddress();
            val principal = "victim-" + UUID.randomUUID();
            val execution = executions.add("mfa-simple", "casSimpleMfaLoginView",
                newAuthentication(principal, new BasicIdentifiableCredential("x509-" + principal)));
            val started = new ArrayList<MockHttpServletRequest>();
            for (var guess = 0; guess < 15; guess++) {
                val request = newLoginFlowRequest(address, execution, "random-" + UUID.randomUUID());
                if (throttle.preHandle(request, new MockHttpServletResponse(), throttle)) {
                    started.add(request);
                }
            }
            assertEquals(3, started.size());
            started.forEach(request -> {
                ClientInfoHolder.setClientInfo(ClientInfo.from(request));
                throttle.afterCompletion(request, newResponse(401), throttle, null);
            });
            assertEquals(3, Objects.requireNonNull(store.get(keyOf(address, principal))).getFailures());
            assertEquals(3, Objects.requireNonNull(store.get(ThrottledSubmission.ACCOUNT_KEY_PREFIX
                + ThrottledRequestFilter.foldUsername(principal))).getFailures());
            assertNull(store.get(ThrottledSubmission.UNCONFIRMED_KEY_PREFIX + address));
            assertTrue(store.find(null, address).allMatch(record -> keyOf(address, principal).equals(record.getKey())));
            val refused = new MockHttpServletResponse();
            assertFalse(throttle.preHandle(newLoginFlowRequest(address, execution, "random-" + UUID.randomUUID()), refused, throttle));
            assertEquals(429, refused.getStatus());
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * The primary sign-in keeps the username it names: at the login form, even of a user who is signed in already and
     * signs in again; with an execution the login flow cannot restore, as a forged one, which selects no principal; and
     * at a later step whose flow carries no authentication. A later step whose authentication names no principal is
     * throttled by its client address alone.
     */
    @Test
    void verifyPrimarySignInKeepsUsername() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val address = newAddress();
            val signedIn = CoreAuthenticationTestUtils.getAuthentication("alice-" + UUID.randomUUID());
            assertReservedFor(newLoginFlowRequest(address,
                executions.add(CasWebflowConfigurer.FLOW_ID_LOGIN, CasWebflowConstants.STATE_ID_VIEW_LOGIN_FORM, signedIn), "bob"),
                keyOf(address, "bob"));
            assertReservedFor(newLoginFlowRequest(address, "forged-" + UUID.randomUUID(), "carol"), keyOf(address, "carol"));
            assertReservedFor(newLoginFlowRequest(address, executions.add("mfa-simple", "casSimpleMfaLoginView", null), "dave"),
                keyOf(address, "dave"));

            val nobody = mock(Authentication.class);
            val principal = mock(Principal.class);
            when(principal.getId()).thenReturn(" ");
            when(nobody.getPrincipal()).thenReturn(principal);
            assertReservedFor(newLoginFlowRequest(address, executions.add("mfa-simple", "casSimpleMfaLoginView", nobody), "erin"), address);
            assertNull(store.get(keyOf(address, "erin")));
            assertNull(InProgressLoginFlowAuthentication.resolve(mock(ApplicationContext.class),
                new CasConfigurationProperties(), null, new MockHttpServletRequest()));
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * A step that proves a credential for an account the user named before any authentication exists, such as a
     * passwordless token form, is keyed by the account a resolver of the throttling plan names from the flow, whatever
     * username each submission sends along and whatever authentication the conversation carries: no more guesses get
     * through than the threshold, and their failures count for that account at the address and from every address.
     */
    @Test
    void verifyTokenGuessesCountForAccountSelectedByFlow() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val address = newAddress();
            val account = "named-" + UUID.randomUUID();
            val execution = executions.add(CasWebflowConfigurer.FLOW_ID_LOGIN, TOKEN_FORM_STATE_ID,
                CoreAuthenticationTestUtils.getAuthentication("someone-else"), Map.of(SELECTED_ACCOUNT_ATTRIBUTE, account));
            val started = new ArrayList<MockHttpServletRequest>();
            for (var guess = 0; guess < 15; guess++) {
                val request = newLoginFlowRequest(address, execution, "random-" + UUID.randomUUID());
                if (throttle.preHandle(request, new MockHttpServletResponse(), throttle)) {
                    started.add(request);
                }
            }
            assertEquals(3, started.size());
            started.forEach(request -> {
                ClientInfoHolder.setClientInfo(ClientInfo.from(request));
                throttle.afterCompletion(request, newResponse(401), throttle, null);
            });
            assertEquals(3, Objects.requireNonNull(store.get(keyOf(address, account))).getFailures());
            assertEquals(3, Objects.requireNonNull(store.get(ThrottledSubmission.ACCOUNT_KEY_PREFIX
                + ThrottledRequestFilter.foldUsername(account))).getFailures());
            assertTrue(store.find(null, address).allMatch(record -> keyOf(address, account).equals(record.getKey())));

            assertReservedFor(newLoginFlowRequest(address, executions.add(CasWebflowConfigurer.FLOW_ID_LOGIN, "otherView",
                null, Map.of(SELECTED_ACCOUNT_ATTRIBUTE, account)), "frank"), keyOf(address, "frank"));
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * The failures of a later step count under the username the user submitted with the password of the flow's
     * authentication, normalized as a username parameter is, so that failures of the password and of the second factor
     * of one sign-in land on the same keys, and under its principal id too, which differs here; the success of the second
     * factor, which names the principal, clears both.
     */
    @Test
    void verifyStepFailuresCountUnderSubmittedUsername() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val address = newAddress();
            val principal = "jdoe-" + UUID.randomUUID();
            val submitted = principal + "@example.org";
            val password = newLoginFlowRequest(address, "forged-" + UUID.randomUUID(), submitted);
            assertTrue(throttle.preHandle(password, new MockHttpServletResponse(), throttle));
            ThrottledSubmissionHandlerInterceptor.markFailedUsernames(password, List.of(submitted));
            throttle.afterCompletion(password, newResponse(401), throttle, null);

            val authentication = newAuthentication(principal, new BasicIdentifiableCredential("x509-" + principal),
                new UsernamePasswordCredential("  " + submitted.toUpperCase(Locale.ROOT) + ' ', "Mellon"));
            val execution = executions.add("mfa-simple", "casSimpleMfaLoginView", authentication);
            val token = newLoginFlowRequest(address, execution, principal);
            assertTrue(throttle.preHandle(token, new MockHttpServletResponse(), throttle));
            throttle.afterCompletion(token, newResponse(401), throttle, null);

            assertEquals(2, Objects.requireNonNull(store.get(keyOf(address, submitted))).getFailures());
            val accountKey = ThrottledSubmission.ACCOUNT_KEY_PREFIX + ThrottledRequestFilter.foldUsername(submitted);
            assertEquals(2, Objects.requireNonNull(store.get(accountKey)).getFailures());
            val principalAccountKey = ThrottledSubmission.ACCOUNT_KEY_PREFIX + ThrottledRequestFilter.foldUsername(principal);
            assertEquals(1, Objects.requireNonNull(store.get(keyOf(address, principal))).getFailures());
            assertEquals(1, Objects.requireNonNull(store.get(principalAccountKey)).getFailures());

            val success = newLoginFlowRequest(address, execution, "random-" + UUID.randomUUID());
            assertTrue(throttle.preHandle(success, new MockHttpServletResponse(), throttle));
            ThrottledSubmissionHandlerInterceptor.markAuthenticationSuccess(success, List.of("123456", principal));
            throttle.afterCompletion(success, newResponse(200), throttle, null);
            assertNull(store.get(keyOf(address, submitted)));
            assertNull(store.get(accountKey));
            assertNull(store.get(keyOf(address, principal)));
            assertNull(store.get(principalAccountKey));
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * The password reset flow, which the executor of the login flow also runs at a path of its own, is throttled as the
     * login flow is: a request to that path resuming a step whose account a resolver names, such as the security
     * questions of a reset, is keyed by that account, whatever username it sends along; a failure its action marks on a
     * response other than a 401 counts for the account, and a success marked for the account clears it.
     */
    @Test
    void verifyPasswordResetPathIsKeyedByAccountOfFlow() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val address = newAddress();
            val account = "reset-" + UUID.randomUUID();
            val execution = executions.add(CasWebflowConfigurer.FLOW_ID_PASSWORD_RESET, TOKEN_FORM_STATE_ID, null,
                Map.of(SELECTED_ACCOUNT_ATTRIBUTE, account));
            val accountKey = ThrottledSubmission.ACCOUNT_KEY_PREFIX + ThrottledRequestFilter.foldUsername(account);

            val failed = newPasswordResetRequest(address, execution);
            assertTrue(throttle.preHandle(failed, new MockHttpServletResponse(), throttle));
            ThrottledSubmissionHandlerInterceptor.markFailedUsernames(failed, List.of(account));
            ThrottledSubmissionHandlerInterceptor.markAuthenticationFailure(failed);
            throttle.afterCompletion(failed, newResponse(200), throttle, null);
            assertEquals(1, Objects.requireNonNull(store.get(keyOf(address, account))).getFailures());
            assertEquals(1, Objects.requireNonNull(store.get(accountKey)).getFailures());

            val answered = newPasswordResetRequest(address, execution);
            assertTrue(throttle.preHandle(answered, new MockHttpServletResponse(), throttle));
            ThrottledSubmissionHandlerInterceptor.markAuthenticationSuccess(answered, List.of(account));
            throttle.afterCompletion(answered, newResponse(200), throttle, null);
            assertNull(store.get(keyOf(address, account)));
            assertNull(store.get(accountKey));
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    private static MockHttpServletRequest newPasswordResetRequest(final String address, final String execution) {
        val request = newLoginFlowRequest(address, execution, "random-" + UUID.randomUUID());
        request.setRequestURI("/cas/" + CasWebflowConfigurer.FLOW_ID_PASSWORD_RESET);
        request.setServletPath('/' + CasWebflowConfigurer.FLOW_ID_PASSWORD_RESET);
        return request;
    }

    /**
     * Usernames that a directory matches to one principal, such as a user id and an email address, share the count of a
     * later step through the principal: guesses spread over sign-ins with either alias get no more through than the
     * threshold, and every failure counts for the principal at the address and from every address. A step whose
     * submitted username is the principal, as throttling compares usernames, counts once.
     */
    @Test
    void verifyAliasesOfOnePrincipalShareStepCount() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val address = newAddress();
            val principal = "jdoe-" + UUID.randomUUID();
            val aliases = List.of(principal + "@example.org", "alias-" + principal);
            val executionsByAlias = aliases.stream()
                .map(alias -> executions.add("mfa-simple", "casSimpleMfaLoginView",
                    newAuthentication(principal, new UsernamePasswordCredential(alias, "Mellon"))))
                .toList();
            val started = new ArrayList<MockHttpServletRequest>();
            for (var guess = 0; guess < 12; guess++) {
                val request = newLoginFlowRequest(address, executionsByAlias.get(guess % 2), "random-" + UUID.randomUUID());
                if (throttle.preHandle(request, new MockHttpServletResponse(), throttle)) {
                    started.add(request);
                }
            }
            assertEquals(3, started.size());
            started.forEach(request -> {
                ClientInfoHolder.setClientInfo(ClientInfo.from(request));
                throttle.afterCompletion(request, newResponse(401), throttle, null);
            });
            assertEquals(3, Objects.requireNonNull(store.get(keyOf(address, principal))).getFailures());
            assertEquals(3, Objects.requireNonNull(store.get(ThrottledSubmission.ACCOUNT_KEY_PREFIX
                + ThrottledRequestFilter.foldUsername(principal))).getFailures());
            assertEquals(3, aliases.stream()
                .map(alias -> store.get(keyOf(address, alias)))
                .filter(Objects::nonNull)
                .mapToInt(ThrottledSubmission::getFailures)
                .sum());
            val refused = new MockHttpServletResponse();
            assertFalse(throttle.preHandle(newLoginFlowRequest(address, executionsByAlias.getFirst(), null), refused, throttle));
            assertEquals(429, refused.getStatus());

            val single = "solo-" + UUID.randomUUID();
            val sameAddress = newAddress();
            val sameExecution = executions.add("mfa-simple", "casSimpleMfaLoginView",
                newAuthentication(single, new UsernamePasswordCredential(' ' + single.toUpperCase(Locale.ROOT), "Mellon")));
            val request = newLoginFlowRequest(sameAddress, sameExecution, "random-" + UUID.randomUUID());
            assertTrue(throttle.preHandle(request, new MockHttpServletResponse(), throttle));
            throttle.afterCompletion(request, newResponse(401), throttle, null);
            assertEquals(1, Objects.requireNonNull(store.get(keyOf(sameAddress, single))).getFailures());
            assertEquals(1, Objects.requireNonNull(store.get(ThrottledSubmission.ACCOUNT_KEY_PREFIX
                + ThrottledRequestFilter.foldUsername(single))).getFailures());
            assertTrue(store.find(null, sameAddress).allMatch(record -> keyOf(sameAddress, single).equals(record.getKey())));
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * A surrogate sign-in establishes the impersonated user as the principal of its authentication, while the handler
     * that checked the password established the primary user: a later step counts for the primary user only, whose
     * success clears it, and the impersonated user's own failures are neither added to, nor cleared, nor do they refuse
     * the primary user.
     */
    @Test
    void verifySurrogateStepCountsForPrimaryOnly() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val address = newAddress();
            val primary = "casuser-" + UUID.randomUUID();
            val impersonated = "user3-" + UUID.randomUUID();
            val impersonatedAccountKey = ThrottledSubmission.ACCOUNT_KEY_PREFIX + ThrottledRequestFilter.foldUsername(impersonated);
            val primaryAccountKey = ThrottledSubmission.ACCOUNT_KEY_PREFIX + ThrottledRequestFilter.foldUsername(primary);
            for (var attempt = 0; attempt < 3; attempt++) {
                val password = newLoginFlowRequest(address, "forged-" + UUID.randomUUID(), impersonated);
                assertTrue(throttle.preHandle(password, new MockHttpServletResponse(), throttle));
                ThrottledSubmissionHandlerInterceptor.markFailedUsernames(password, List.of(impersonated));
                throttle.afterCompletion(password, newResponse(401), throttle, null);
            }
            assertEquals(3, Objects.requireNonNull(store.get(keyOf(address, impersonated))).getFailures());

            val execution = executions.add("mfa-simple", "casSimpleMfaLoginView",
                newAuthentication(impersonated, primary, new UsernamePasswordCredential(primary, "Mellon")));
            for (var guess = 0; guess < 2; guess++) {
                val token = newLoginFlowRequest(address, execution, "random-" + UUID.randomUUID());
                assertTrue(throttle.preHandle(token, new MockHttpServletResponse(), throttle));
                throttle.afterCompletion(token, newResponse(401), throttle, null);
            }
            assertEquals(2, Objects.requireNonNull(store.get(keyOf(address, primary))).getFailures());
            assertEquals(2, Objects.requireNonNull(store.get(primaryAccountKey)).getFailures());
            assertEquals(3, Objects.requireNonNull(store.get(keyOf(address, impersonated))).getFailures());
            assertEquals(3, Objects.requireNonNull(store.get(impersonatedAccountKey)).getFailures());

            val impersonatedOnly = newLoginFlowRequest(address, execution, "random-" + UUID.randomUUID());
            assertTrue(throttle.preHandle(impersonatedOnly, new MockHttpServletResponse(), throttle));
            ThrottledSubmissionHandlerInterceptor.markAuthenticationSuccess(impersonatedOnly, List.of("123456", impersonated));
            throttle.afterCompletion(impersonatedOnly, newResponse(200), throttle, null);
            assertEquals(2, Objects.requireNonNull(store.get(keyOf(address, primary))).getFailures());

            val success = newLoginFlowRequest(address, execution, "random-" + UUID.randomUUID());
            assertTrue(throttle.preHandle(success, new MockHttpServletResponse(), throttle));
            ThrottledSubmissionHandlerInterceptor.markAuthenticationSuccess(success, List.of("123456", primary));
            throttle.afterCompletion(success, newResponse(200), throttle, null);
            assertNull(store.get(keyOf(address, primary)));
            assertNull(store.get(primaryAccountKey));
            assertEquals(3, Objects.requireNonNull(store.get(keyOf(address, impersonated))).getFailures());
            assertEquals(3, Objects.requireNonNull(store.get(impersonatedAccountKey)).getFailures());
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    private void assertReservedFor(final MockHttpServletRequest request, final String key) {
        assertTrue(throttle.preHandle(request, new MockHttpServletResponse(), throttle));
        assertEquals(1, Objects.requireNonNull(store.get(key), () -> "No record for " + key).getPending());
        throttle.afterCompletion(request, newResponse(200), throttle, null);
        assertNull(store.get(key));
    }

    /**
     * Executions of the login flow that the tests register, restored by the replaced executor by their keys; any other
     * key is refused as the flow refuses an execution it cannot restore.
     */
    static class LoginFlowExecutions {
        private final Map<String, FlowExecutionKey> keys = new ConcurrentHashMap<>();

        private final Map<FlowExecutionKey, FlowExecution> executions = new ConcurrentHashMap<>();

        String add(final String flowId, final String stateId, final @Nullable Authentication authentication) {
            return add(flowId, stateId, authentication, Map.of());
        }

        String add(final String flowId, final String stateId, final @Nullable Authentication authentication,
                   final Map<String, Object> flowScope) {
            val encoded = "e1s1-" + UUID.randomUUID();
            val key = mock(FlowExecutionKey.class);
            val definition = mock(FlowDefinition.class);
            when(definition.getId()).thenReturn(flowId);
            val state = mock(StateDefinition.class);
            when(state.getId()).thenReturn(stateId);
            val session = mock(FlowSession.class);
            when(session.getDefinition()).thenReturn(definition);
            when(session.getState()).thenReturn(state);
            when(session.getScope()).thenReturn(new LocalAttributeMap<>(flowScope));
            val conversation = new LocalAttributeMap<Object>();
            if (authentication != null) {
                conversation.put(CasWebflowConstants.ATTRIBUTE_AUTHENTICATION, authentication);
            }
            val execution = mock(FlowExecution.class);
            when(execution.getActiveSession()).thenReturn(session);
            when(execution.getConversationScope()).thenReturn(conversation);
            keys.put(encoded, key);
            executions.put(key, execution);
            return encoded;
        }

        FlowExecutionKey parse(final String encoded) {
            return Optional.ofNullable(keys.get(encoded)).orElseThrow(() -> new NoSuchFlowExecutionException(null, null));
        }

        FlowExecution get(final FlowExecutionKey key) {
            return Optional.ofNullable(executions.get(key)).orElseThrow(() -> new NoSuchFlowExecutionException(key, null));
        }
    }

    @TestConfiguration(value = "LoginFlowTestConfiguration", proxyBeanMethods = false)
    static class LoginFlowTestConfiguration {
        @Bean
        public LoginFlowExecutions loginFlowExecutions() {
            return new LoginFlowExecutions();
        }

        @Bean
        public FlowExecutor loginFlowExecutor(
            @Qualifier("loginFlowExecutions")
            final LoginFlowExecutions loginFlowExecutions) {
            val repository = mock(FlowExecutionRepository.class);
            when(repository.parseFlowExecutionKey(anyString())).thenAnswer(invocation -> loginFlowExecutions.parse(invocation.getArgument(0)));
            when(repository.getFlowExecution(any())).thenAnswer(invocation -> loginFlowExecutions.get(invocation.getArgument(0)));
            val executor = mock(CasFlowExecutor.class);
            when(executor.getFlowExecutionRepository()).thenReturn(repository);
            return executor;
        }

        @Bean
        public AuthenticationThrottlingExecutionPlanConfigurer selectedAccountThrottlingExecutionPlanConfigurer() {
            return plan -> plan.registerLoginFlowStepUsernameResolver(execution ->
                TOKEN_FORM_STATE_ID.equals(execution.getActiveSession().getState().getId())
                    ? (String) execution.getActiveSession().getScope().get(SELECTED_ACCOUNT_ATTRIBUTE)
                    : null);
        }
    }
}
