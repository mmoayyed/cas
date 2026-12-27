package org.apereo.cas.throttle;

import module java.base;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.webflow.execution.FlowExecutionContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link DefaultAuthenticationThrottlingExecutionPlanTests}.
 *
 * @author Misagh Moayyed
 * @since 6.4.0
 */
@Tag("AuthenticationThrottling")
class DefaultAuthenticationThrottlingExecutionPlanTests {

    @Test
    void verifyOperation() {
        val request = new MockHttpServletRequest();
        val response = new MockHttpServletResponse();

        val plan = new DefaultAuthenticationThrottlingExecutionPlan();
        plan.registerAuthenticationThrottleFilter(ThrottledRequestFilter.httpPost());
        assertFalse(plan.getAuthenticationThrottleFilter().supports(request, response));

        request.setMethod(HttpMethod.POST.name());
        assertTrue(plan.getAuthenticationThrottleFilter().supports(request, response));
    }

    /**
     * The filter of the plan names the username the first registered filter names for a request, and none when no
     * filter names one.
     */
    @Test
    void verifyFilterNamesUsernameOfFirstFilterThatNamesOne() {
        val plan = new DefaultAuthenticationThrottlingExecutionPlan();
        val request = new MockHttpServletRequest(HttpMethod.POST.name(), "/cas/ecp");
        request.addHeader(HttpHeaders.AUTHORIZATION, "Basic Y2FzdXNlcjpNZWxsb24=");
        plan.registerAuthenticationThrottleFilter(ThrottledRequestFilter.httpPost());
        assertNull(plan.getAuthenticationThrottleFilter().getUsername(request));
        plan.registerAuthenticationThrottleFilter(ThrottledRequestFilter.httpBasic(candidate -> candidate.getRequestURI().endsWith("/other")));
        plan.registerAuthenticationThrottleFilter(ThrottledRequestFilter.httpBasic(candidate -> candidate.getRequestURI().endsWith("/ecp")));
        assertEquals("casuser", plan.getAuthenticationThrottleFilter().getUsername(request));
        assertTrue(plan.getAuthenticationThrottleFilter().supports(request, new MockHttpServletResponse()));
    }

    /**
     * The filter of the plan tells whether the username it names is an account as the filter that names it does: a
     * filter that names a client id says it is not, while a request whose username no filter names, such as a login
     * form submission, counts as an account.
     */
    @Test
    void verifyFilterTellsAccountOfFilterThatNamesUsername() {
        val plan = new DefaultAuthenticationThrottlingExecutionPlan();
        val clients = new ThrottledRequestFilter() {
            @Override
            public boolean supports(final HttpServletRequest request, final HttpServletResponse response) {
                return request.getRequestURI().endsWith("/authzen");
            }

            @Override
            public @Nullable String getUsername(final HttpServletRequest request) {
                return request.getRequestURI().endsWith("/authzen") ? "client" : null;
            }

            @Override
            public boolean isAccountUsername(final HttpServletRequest request) {
                return false;
            }
        };
        plan.registerAuthenticationThrottleFilter(ThrottledRequestFilter.httpPost()).registerAuthenticationThrottleFilter(clients);
        val form = new MockHttpServletRequest(HttpMethod.POST.name(), "/cas/login");
        form.addParameter("username", "casuser");
        assertTrue(ThrottledRequestFilter.httpPost().isAccountUsername(form));
        assertTrue(plan.getAuthenticationThrottleFilter().isAccountUsername(form));
        val authZen = new MockHttpServletRequest(HttpMethod.POST.name(), "/cas/heimdall/authzen");
        assertEquals("client", plan.getAuthenticationThrottleFilter().getUsername(authZen));
        assertFalse(plan.getAuthenticationThrottleFilter().isAccountUsername(authZen));
    }

    /**
     * Registered username resolvers apply in the order they were registered, each to the result of the one before it,
     * and a resolver that leaves no username keeps the one it was given.
     */
    @Test
    void verifyUsernameResolversApplyInOrder() {
        val plan = new DefaultAuthenticationThrottlingExecutionPlan();
        val request = new MockHttpServletRequest();
        assertEquals("jsmith+casuser", plan.resolveUsername(request, "jsmith+casuser"));
        plan.registerUsernameResolver((_, username) -> StringUtils.substringAfter(username, "+"))
            .registerUsernameResolver((_, username) -> username.toUpperCase(Locale.ROOT));
        assertEquals("CASUSER", plan.resolveUsername(request, "jsmith+casuser"));
        assertEquals("CASUSER", plan.resolveUsername(request, "casuser"));
    }

    /**
     * The account of a step of the login flow is named by the first registered resolver that names one, and by none
     * when no resolver names one.
     */
    @Test
    void verifyLoginFlowStepUsernameOfFirstResolverThatNamesOne() {
        val plan = new DefaultAuthenticationThrottlingExecutionPlan();
        val execution = mock(FlowExecutionContext.class);
        assertNull(plan.resolveLoginFlowStepUsername(execution));
        plan.registerLoginFlowStepUsernameResolver(_ -> null)
            .registerLoginFlowStepUsernameResolver(_ -> " ")
            .registerLoginFlowStepUsernameResolver(_ -> " casuser ")
            .registerLoginFlowStepUsernameResolver(_ -> "other");
        assertEquals("casuser", plan.resolveLoginFlowStepUsername(execution));
    }

    /**
     * The interceptor runs the throttle of the plan the provider resolves for each request, so that a plan rebuilt by a
     * configuration refresh takes over at once, and lets requests through when there is no plan.
     *
     * @throws Exception the exception
     */
    @Test
    @SuppressWarnings("unchecked")
    void verifyInterceptorFollowsCurrentPlan() throws Exception {
        val before = mock(HandlerInterceptor.class);
        val after = mock(HandlerInterceptor.class);
        when(after.preHandle(any(), any(), any())).thenReturn(Boolean.TRUE);
        val plans = new ArrayDeque<AuthenticationThrottlingExecutionPlan>(List.of(
            new DefaultAuthenticationThrottlingExecutionPlan().registerAuthenticationThrottleInterceptor(before),
            new DefaultAuthenticationThrottlingExecutionPlan().registerAuthenticationThrottleInterceptor(after)));
        val provider = (ObjectProvider<AuthenticationThrottlingExecutionPlan>) mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenAnswer(_ -> plans.size() > 1 ? plans.poll() : plans.peek());

        val interceptor = AuthenticationThrottlingExecutionPlan.asHandlerInterceptor(provider);
        val request = new MockHttpServletRequest();
        val response = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(request, response, new Object()));
        assertTrue(interceptor.preHandle(request, response, new Object()));
        verify(before).preHandle(any(), any(), any());
        verify(after).preHandle(any(), any(), any());

        when(provider.getIfAvailable()).thenReturn(null);
        assertTrue(interceptor.preHandle(request, response, new Object()));
    }
}
