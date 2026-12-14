package org.apereo.cas.config;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.util.spring.boot.SpringBootTestAutoConfigurations;
import org.apereo.cas.web.support.CookieThemeResolver;
import lombok.val;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.view.RedirectView;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * This is {@link WiringConfigurationTests}.
 *
 * @author Misagh Moayyed
 * @since 5.0.0
 */
@SpringBootTestAutoConfigurations
@SpringBootTest(classes = {
    CasWebAppAutoConfiguration.class,
    CasCoreWebflowAutoConfiguration.class,
    CasCoreAuthenticationAutoConfiguration.class,
    CasCoreServicesAutoConfiguration.class,
    CasCoreTicketsAutoConfiguration.class,
    CasThemesAutoConfiguration.class,
    CasCoreNotificationsAutoConfiguration.class,
    CasCoreLoggingAutoConfiguration.class,
    CasCoreUtilAutoConfiguration.class,
    CasCoreLogoutAutoConfiguration.class,
    CasCoreCookieAutoConfiguration.class,
    CasCoreWebAutoConfiguration.class,
    CasCoreValidationAutoConfiguration.class,
    CasCoreMultifactorAuthenticationAutoConfiguration.class,
    CasCoreMultifactorAuthenticationWebflowAutoConfiguration.class,
    CasCoreAutoConfiguration.class,
    CasCoreAuditAutoConfiguration.class,
    CasPersonDirectoryAutoConfiguration.class
}, properties = {
    "cas.authn.accept.users=casuser::Mellon",
    "cas.http-web-request.cors.enabled=true",
    "cas.http-web-request.pattern-to-block=.*",
    "cas.http-web-request.header.content-security-policy=policy"
}, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnableConfigurationProperties(CasConfigurationProperties.class)
@Tag("ApacheTomcat")
@ExtendWith(CasTestExtension.class)
class WiringConfigurationTests {
    @Autowired
    @Qualifier("localeResolver")
    private LocaleResolver localeResolver;

    @Autowired
    @Qualifier("themeChangeInterceptor")
    private HandlerInterceptor themeChangeInterceptor;

    @Autowired
    private WebApplicationContext webApplicationContext;

    private MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
    }

    @Test
    void verifyConfigurationClasses() throws Throwable {
        assertTrue(webApplicationContext.getBeanDefinitionCount() > 0);
        val mv = mvc.perform(get("/").queryParam("hello", "world"))
            .andExpect(status().is3xxRedirection())
            .andReturn()
            .getModelAndView();
        val view = (RedirectView) mv.getView();
        assertEquals("/login?hello=world", view.getUrl());
    }

    @Test
    void verifyLocale() {
        var request = new MockHttpServletRequest();
        request.setPreferredLocales(List.of(Locale.ENGLISH));
        assertEquals(Locale.ENGLISH, localeResolver.resolveLocale(request));

        request = new MockHttpServletRequest();
        request.setPreferredLocales(List.of(Locale.ITALIAN));
        assertEquals(Locale.ITALIAN, localeResolver.resolveLocale(request));
    }

    @Test
    void verifyThemeParameterChangesTheme() throws Throwable {
        val request = new MockHttpServletRequest();
        request.setParameter("theme", "cas-theme-custom");
        val response = new MockHttpServletResponse();
        assertTrue(themeChangeInterceptor.preHandle(request, response, new Object()));
        val cookie = response.getCookie(CookieThemeResolver.DEFAULT_COOKIE_NAME);
        assertNotNull(cookie);
        assertEquals("cas-theme-custom", cookie.getValue());

        val refusedRequest = new MockHttpServletRequest();
        refusedRequest.setParameter("theme", "themes/../cas-theme-custom");
        val refused = new MockHttpServletResponse();
        assertTrue(themeChangeInterceptor.preHandle(refusedRequest, refused, new Object()));
        assertNull(refused.getCookie(CookieThemeResolver.DEFAULT_COOKIE_NAME));
    }

}
