package org.apereo.cas.web.security.authentication;

import module java.base;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.util.MockRequestContext;
import org.apereo.cas.util.spring.SecurityContextUtils;
import org.apereo.cas.web.CasWebSecurityConfigurer;
import org.apereo.cas.web.flow.CasDefaultFlowUrlHandler;
import org.apereo.cas.web.flow.CasWebflowConstants;
import org.apereo.cas.web.flow.executor.CasFlowExecutor;
import org.apereo.cas.web.flow.executor.ClientFlowExecutionRepository;
import org.apereo.cas.web.security.BaseWebSecurityTests;
import org.apereo.cas.web.security.CasWebflowSecurityContextRepository;
import org.apereo.cas.web.support.WebUtils;
import lombok.val;
import org.apache.commons.lang3.Strings;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.web.context.HttpRequestResponseHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.webflow.context.ExternalContextHolder;
import org.springframework.webflow.core.collection.LocalAttributeMap;
import org.springframework.webflow.execution.FlowExecution;
import org.springframework.webflow.execution.FlowExecutionKey;
import org.springframework.webflow.execution.repository.FlowExecutionRepository;
import org.springframework.webflow.executor.FlowExecutor;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link CasWebflowSecurityContextRepositoryTests}.
 *
 * @author Misagh Moayyed
 * @since 7.1.0
 */
@SpringBootTest(classes = {
    CasWebflowSecurityContextRepositoryTests.WebflowTestConfiguration.class,
    BaseWebSecurityTests.SharedTestConfiguration.class
})
@Tag("Webflow")
@ExtendWith(CasTestExtension.class)
class CasWebflowSecurityContextRepositoryTests {
    private static final String USERNAME = UUID.randomUUID().toString();

    @Autowired
    private ConfigurableApplicationContext applicationContext;

    @Autowired
    @Qualifier("securityContextRepository")
    private SecurityContextRepository securityContextRepository;

    @Test
    void verifyNoContext() throws Exception {
        val requestContext = MockRequestContext.create(applicationContext);
        assertFalse(securityContextRepository.containsContext(requestContext.getHttpServletRequest()));
        val secContext = securityContextRepository.loadDeferredContext(requestContext.getHttpServletRequest());
        assertDoesNotThrow(() -> securityContextRepository.saveContext(secContext.get(),
            requestContext.getHttpServletRequest(), requestContext.getHttpServletResponse()));
    }

    @Test
    void verifyWebflowAuthenticated() throws Exception {
        val requestContext = MockRequestContext.create(applicationContext);
        requestContext.setParameter(CasWebflowConstants.PARAMETER_FLOW_EXECUTION_KEY, UUID.randomUUID().toString());
        requestContext.getHttpServletRequest().setRequestURI("/login-endpoint/register");
        assertTrue(securityContextRepository.containsContext(requestContext.getHttpServletRequest()));
        val secContext = securityContextRepository.loadDeferredContext(requestContext.getHttpServletRequest()).get();
        val principal = (User) secContext.getAuthentication().getPrincipal();
        assertEquals(USERNAME, principal.getUsername());
        assertEquals(USERNAME, secContext.getAuthentication().getName());
        assertTrue(secContext.getAuthentication().getAuthorities().size() > 1);
        assertTrue(secContext.getAuthentication().getAuthorities().stream()
            .anyMatch(auth -> Strings.CI.equals("ROLE_USER", auth.getAuthority())));
    }

    /**
     * The user of a login that is in progress is only known to the endpoints of that login, whether the request names the
     * webflow or belongs to an HTTP session a login page has put the user in. Users who signed in are known everywhere.
     */
    @Test
    void verifyLoginInProgressIsLimitedToLoginEndpoints() throws Exception {
        val webflowRequest = new MockHttpServletRequest("GET", "/actuator/env");
        webflowRequest.setParameter(CasWebflowConstants.PARAMETER_FLOW_EXECUTION_KEY, UUID.randomUUID().toString());
        assertNotAuthenticated(webflowRequest);

        val sessionRequest = new MockHttpServletRequest("GET", "/actuator/env");
        val response = new MockHttpServletResponse();
        val loginContext = SecurityContextUtils.createSecurityContext(
            CoreAuthenticationTestUtils.getPrincipal(USERNAME), sessionRequest);
        securityContextRepository.saveContext(loginContext, sessionRequest, response);
        val session = sessionRequest.getSession();
        assertNotAuthenticated(sessionRequest);

        val loginRequest = new MockHttpServletRequest("GET", "/login-endpoint/register");
        loginRequest.setSession(session);
        assertTrue(securityContextRepository.containsContext(loginRequest));
        assertEquals(USERNAME, securityContextRepository.loadDeferredContext(loginRequest).get().getAuthentication().getName());

        val signedInRequest = new MockHttpServletRequest("GET", "/actuator/env");
        val signedInContext = new SecurityContextImpl(new UsernamePasswordAuthenticationToken("admin", "password", List.of()));
        securityContextRepository.saveContext(signedInContext, signedInRequest, response);
        assertTrue(securityContextRepository.containsContext(signedInRequest));
        assertSame(signedInContext, securityContextRepository.loadDeferredContext(signedInRequest).get());
    }

    /**
     * The security context of a login in progress reads a client-side execution as a reader ahead of the flow, through
     * the executor of the login flow first and with the request as the flow's external context, so that the execution is
     * decoded once per request for this read, authentication throttling and the flow; it never restores it as the flow.
     */
    @Test
    void verifyClientExecutionIsReadAheadOfFlow() {
        val previous = ExternalContextHolder.getExternalContext();
        val conversationScope = new LocalAttributeMap<>();
        WebUtils.putAuthentication(CoreAuthenticationTestUtils.getAuthentication(USERNAME), conversationScope);
        val flowExecution = mock(FlowExecution.class);
        when(flowExecution.getConversationScope()).thenReturn(conversationScope);
        val requests = new ArrayList<Object>();
        val loginRepository = mock(ClientFlowExecutionRepository.class);
        when(loginRepository.parseFlowExecutionKey(anyString())).thenReturn(mock(FlowExecutionKey.class));
        when(loginRepository.getFlowExecutionAheadOfFlow(any(FlowExecutionKey.class))).thenAnswer(_ -> {
            requests.add(ExternalContextHolder.getExternalContext().getNativeRequest());
            return flowExecution;
        });
        val logoutRepository = mock(ClientFlowExecutionRepository.class);

        val context = new StaticApplicationContext();
        context.getBeanFactory().registerSingleton("logoutFlowExecutor", newFlowExecutor(logoutRepository));
        context.getBeanFactory().registerSingleton("loginFlowExecutor", newFlowExecutor(loginRepository));
        context.refresh();
        val repository = new CasWebflowSecurityContextRepository(context);

        val request = new MockHttpServletRequest("POST", "/cas/login");
        request.setParameter(CasWebflowConstants.PARAMETER_FLOW_EXECUTION_KEY, UUID.randomUUID().toString());
        assertTrue(repository.containsContext(request));
        assertEquals(USERNAME, repository.loadContext(new HttpRequestResponseHolder(request, new MockHttpServletResponse()))
            .getAuthentication().getName());
        assertFalse(requests.isEmpty());
        assertTrue(requests.stream().allMatch(request::equals));
        assertSame(previous, ExternalContextHolder.getExternalContext());
        verify(loginRepository, never()).getFlowExecution(any());
        verifyNoInteractions(logoutRepository);
    }

    private static CasFlowExecutor newFlowExecutor(final FlowExecutionRepository repository) {
        val executor = mock(CasFlowExecutor.class);
        when(executor.getFlowExecutionRepository()).thenReturn(repository);
        when(executor.getFlowUrlHandler()).thenReturn(new CasDefaultFlowUrlHandler(List.of()));
        return executor;
    }

    private void assertNotAuthenticated(final MockHttpServletRequest request) {
        assertFalse(securityContextRepository.containsContext(request));
        val deferredContext = securityContextRepository.loadDeferredContext(request);
        assertNull(deferredContext.get().getAuthentication());
        assertSame(deferredContext.get(), deferredContext.get());
        assertTrue(deferredContext.isGenerated());
        val holder = new HttpRequestResponseHolder(request, new MockHttpServletResponse());
        assertNull(securityContextRepository.loadContext(holder).getAuthentication());
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class WebflowTestConfiguration {
        @Bean
        public CasWebSecurityConfigurer<HttpSecurity> loginEndpointConfigurer() {
            return new CasWebSecurityConfigurer<>() {
                @Override
                public List<String> getLoginEndpoints() {
                    return List.of("/login-endpoint/**");
                }
            };
        }

        @Bean
        public FlowExecutor loginFlowExecutor() {
            val conversationScope = new LocalAttributeMap<>();
            WebUtils.putAuthentication(CoreAuthenticationTestUtils.getAuthentication(USERNAME), conversationScope);
            val flowExecution = mock(FlowExecution.class);
            when(flowExecution.getConversationScope()).thenReturn(conversationScope);
            val executor = mock(CasFlowExecutor.class);
            val repository = mock(FlowExecutionRepository.class);
            when(repository.parseFlowExecutionKey(anyString())).thenReturn(mock(FlowExecutionKey.class));
            when(repository.getFlowExecution(any(FlowExecutionKey.class))).thenReturn(flowExecution);
            when(executor.getFlowExecutionRepository()).thenReturn(repository);
            when(executor.getFlowUrlHandler()).thenReturn(new CasDefaultFlowUrlHandler(List.of()));
            return executor;
        }
    }
}
