package org.apereo.cas.web.flow;

import module java.base;
import org.apereo.cas.web.support.ThemeChangeInterceptor;
import org.apereo.cas.web.theme.ThemeResolver;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link CasFlowHandlerMappingTests}.
 *
 * @author Milan Siebenburger
 * @since 7.0.0
 */
@Tag("WebflowConfig")
@Import(CasFlowHandlerMappingTests.ThemeChangeInterceptorTestConfiguration.class)
class CasFlowHandlerMappingTests extends BaseWebflowConfigurerTests {

    @Autowired
    @Qualifier("loginFlowHandlerMapping")
    protected HandlerMapping casFlowHandlerMapping;

    @Autowired
    @Qualifier("logoutFlowHandlerMapping")
    private HandlerMapping logoutFlowHandlerMapping;

    @Autowired
    @Qualifier("themeChangeInterceptor")
    private HandlerInterceptor themeChangeInterceptor;

    @Test
    void verifyCasFlowHandlerMappingInitialization() throws Throwable {
        assertFalse(casWebflowExecutionPlan.getWebflowConfigurers().isEmpty());
        val interceptors = casWebflowExecutionPlan.getWebflowInterceptors();
        assertEquals(3, interceptors.size());

        val request = new MockHttpServletRequest();
        request.setPathInfo("/login");
        val handlerExecutionChain = casFlowHandlerMapping.getHandler(request);
        assertNotNull(handlerExecutionChain);

        val adaptedInterceptors = handlerExecutionChain.getInterceptorList();
        assertEquals(interceptors.size(), adaptedInterceptors.size());
        assertTrue(adaptedInterceptors.contains(themeChangeInterceptor));
    }

    @Test
    void verifyLogoutFlowHandlerMappingChangesTheme() throws Throwable {
        val request = new MockHttpServletRequest();
        request.setPathInfo("/logout");
        val handlerExecutionChain = logoutFlowHandlerMapping.getHandler(request);
        assertNotNull(handlerExecutionChain);
        assertTrue(handlerExecutionChain.getInterceptorList().contains(themeChangeInterceptor));
    }

    @TestConfiguration(value = "ThemeChangeInterceptorTestConfiguration", proxyBeanMethods = false)
    static class ThemeChangeInterceptorTestConfiguration {
        @Bean
        public HandlerInterceptor themeChangeInterceptor() {
            return new ThemeChangeInterceptor(mock(ThemeResolver.class), ThemeChangeInterceptor.DEFAULT_PARAM_NAME);
        }
    }
}
