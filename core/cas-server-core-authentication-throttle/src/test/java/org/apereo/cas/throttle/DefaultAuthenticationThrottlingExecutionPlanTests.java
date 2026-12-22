package org.apereo.cas.throttle;

import module java.base;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;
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
