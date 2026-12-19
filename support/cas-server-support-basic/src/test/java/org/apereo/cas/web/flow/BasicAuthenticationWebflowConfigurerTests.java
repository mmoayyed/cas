package org.apereo.cas.web.flow;

import module java.base;
import org.apereo.cas.CasProtocolConstants;
import org.apereo.cas.config.CasBasicAuthenticationAutoConfiguration;
import org.apereo.cas.config.CasCoreMultifactorAuthenticationAutoConfiguration;
import org.apereo.cas.config.CasCoreMultifactorAuthenticationWebflowAutoConfiguration;
import org.apereo.cas.throttle.AuthenticationThrottlingExecutionPlanConfigurer;
import org.apereo.cas.throttle.DefaultAuthenticationThrottlingExecutionPlan;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.webflow.engine.Flow;
import org.springframework.webflow.engine.TransitionableState;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link BasicAuthenticationWebflowConfigurerTests}.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@ImportAutoConfiguration({
    CasBasicAuthenticationAutoConfiguration.class,
    CasCoreMultifactorAuthenticationAutoConfiguration.class,
    CasCoreMultifactorAuthenticationWebflowAutoConfiguration.class
})
@Tag("WebflowConfig")
class BasicAuthenticationWebflowConfigurerTests extends BaseWebflowConfigurerTests {
    @Autowired
    @Qualifier("basicAuthenticationThrottlingExecutionPlanConfigurer")
    private AuthenticationThrottlingExecutionPlanConfigurer basicAuthenticationThrottlingExecutionPlanConfigurer;

    @Test
    void verifyOperation() {
        assertFalse(casWebflowExecutionPlan.getWebflowConfigurers().isEmpty());
        val flow = (Flow) this.flowDefinitionRegistry.getFlowDefinition(CasWebflowConfigurer.FLOW_ID_LOGIN);
        assertNotNull(flow);
        assertTrue(flow.containsState(BasicAuthenticationWebflowConfigurer.STATE_ID_BASIC_AUTHENTICATION_CHECK));
        val state = (TransitionableState) flow.getState(BasicAuthenticationWebflowConfigurer.STATE_ID_BASIC_AUTHENTICATION_CHECK);
        assertEquals(CasWebflowConstants.STATE_ID_HANDLE_AUTHN_FAILURE,
            state.getTransition(CasWebflowConstants.TRANSITION_ID_AUTHENTICATION_FAILURE).getTargetStateId());
    }

    @Test
    void verifyBasicLoginIsThrottled() {
        val plan = new DefaultAuthenticationThrottlingExecutionPlan();
        basicAuthenticationThrottlingExecutionPlanConfigurer.configureAuthenticationThrottlingExecutionPlan(plan);
        val request = new MockHttpServletRequest(HttpMethod.GET.name(), "/cas/login");
        request.setServletPath(CasProtocolConstants.ENDPOINT_LOGIN);
        assertFalse(plan.getAuthenticationThrottleFilter().supports(request, new MockHttpServletResponse()));
        request.addHeader(HttpHeaders.AUTHORIZATION, "Basic Y2FzdXNlcjpNZWxsb24=");
        assertTrue(plan.getAuthenticationThrottleFilter().supports(request, new MockHttpServletResponse()));
    }
}
