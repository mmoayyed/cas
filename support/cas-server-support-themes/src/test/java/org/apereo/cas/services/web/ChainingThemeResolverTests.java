package org.apereo.cas.services.web;

import module java.base;
import org.apereo.cas.BaseThemeTests;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.util.MockRequestContext;
import org.apereo.cas.util.MockWebServer;
import org.apereo.cas.web.support.CookieThemeResolver;
import org.apereo.cas.web.support.ThemeChangeInterceptor;
import org.apereo.cas.web.support.WebUtils;
import org.apereo.cas.web.theme.SessionThemeResolver;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import jakarta.servlet.http.Cookie;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link ChainingThemeResolverTests}.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@Tag("Web")
class ChainingThemeResolverTests {

    @SpringBootTest(classes = BaseThemeTests.SharedTestConfiguration.class,
        properties = "cas.theme.default-theme-name=example")
    @Nested
    @ExtendWith(CasTestExtension.class)
    class ThemeDefinitionTests extends BaseThemeTests {

        @Test
        void verifyDefinedThemeFromRequestHeader() throws Throwable {
            val context = registerServiceWithTheme(null).addHeader("theme", "custom-theme");
            assertEquals("custom-theme", themeResolver.resolveThemeName(context.getHttpServletRequest()));
        }

        @Test
        void verifyUndefinedThemeFromRequestHeaderIsIgnored() throws Throwable {
            val context = registerServiceWithTheme(null).addHeader("theme", UUID.randomUUID().toString());
            assertEquals("example", themeResolver.resolveThemeName(context.getHttpServletRequest()));
        }

        @Test
        void verifyTraversingThemeFromRequestHeaderIsIgnored() throws Throwable {
            val context = registerServiceWithTheme(null).addHeader("theme", "../../../../etc/cas/config");
            assertEquals("example", themeResolver.resolveThemeName(context.getHttpServletRequest()));
        }

        @ParameterizedTest
        @ValueSource(strings = {"ext-templates/my-theme", "./custom-theme", "${invalid}"})
        void verifyInvalidHeaderYieldsToRegisteredService(final String name) throws Throwable {
            val context = registerServiceWithTheme("custom-theme").addHeader("theme", name);
            assertEquals("custom-theme", themeResolver.resolveThemeName(context.getHttpServletRequest()));
        }

        @ParameterizedTest
        @ValueSource(strings = {"ext-templates/my-theme", "./custom-theme", "${invalid}"})
        void verifyInvalidCookieYieldsToHeader(final String name) throws Throwable {
            val context = registerServiceWithTheme(null)
                .setHttpRequestCookies(new Cookie(CookieThemeResolver.DEFAULT_COOKIE_NAME, name))
                .addHeader("theme", "custom-theme");
            assertEquals("custom-theme", themeResolver.resolveThemeName(context.getHttpServletRequest()));
        }

        @Test
        void verifyUndefinedThemeFromRequestHeaderYieldsToRegisteredService() throws Throwable {
            val context = registerServiceWithTheme("custom-theme").addHeader("theme", UUID.randomUUID().toString());
            assertEquals("custom-theme", themeResolver.resolveThemeName(context.getHttpServletRequest()));
        }

        @Test
        void verifyUndefinedThemeFromRestEndpointIsIgnored() throws Throwable {
            try (val webServer = new MockWebServer(UUID.randomUUID().toString())) {
                webServer.start();
                val context = registerServiceWithTheme("http://localhost:%s".formatted(webServer.getPort()));
                assertEquals("example", themeResolver.resolveThemeName(context.getHttpServletRequest()));
            }
        }

        @Test
        void verifyThemeParameterIsRememberedForLaterRequests() throws Throwable {
            val context = registerServiceWithTheme(null).setParameter(ThemeChangeInterceptor.DEFAULT_PARAM_NAME, "custom-theme");
            val interceptor = new ThemeChangeInterceptor(themeResolver, ThemeChangeInterceptor.DEFAULT_PARAM_NAME);
            assertTrue(interceptor.preHandle(context.getHttpServletRequest(), context.getHttpServletResponse(), new Object()));
            assertEquals("custom-theme", themeResolver.resolveThemeName(context.getHttpServletRequest()));
            assertEquals("custom-theme", context.getSessionAttribute(SessionThemeResolver.THEME_SESSION_ATTRIBUTE_NAME));
            val cookie = context.getHttpServletResponse().getCookie(CookieThemeResolver.DEFAULT_COOKIE_NAME);
            assertNotNull(cookie);
            assertEquals("custom-theme", cookie.getValue());

            val next = registerServiceWithTheme(null).setHttpRequestCookies(cookie);
            assertEquals("custom-theme", themeResolver.resolveThemeName(next.getHttpServletRequest()));
        }

        @ParameterizedTest
        @ValueSource(strings = {"../custom-theme", "themes/../custom-theme", "./custom-theme", "${invalid}", "no-such-theme"})
        void verifyInvalidOrUndefinedThemeParameterChangesNothing(final String name) throws Throwable {
            val context = registerServiceWithTheme(null)
                .setHttpRequestCookies(new Cookie(CookieThemeResolver.DEFAULT_COOKIE_NAME, "some-theme"))
                .setParameter(ThemeChangeInterceptor.DEFAULT_PARAM_NAME, name);
            val interceptor = new ThemeChangeInterceptor(themeResolver, ThemeChangeInterceptor.DEFAULT_PARAM_NAME);
            assertTrue(interceptor.preHandle(context.getHttpServletRequest(), context.getHttpServletResponse(), new Object()));
            assertNull(context.getHttpServletResponse().getCookie(CookieThemeResolver.DEFAULT_COOKIE_NAME));
            assertNull(context.getSessionAttribute(SessionThemeResolver.THEME_SESSION_ATTRIBUTE_NAME));
            assertEquals("some-theme", themeResolver.resolveThemeName(context.getHttpServletRequest()));
        }

        @Test
        void verifyBlankThemeParameterResetsRememberedTheme() throws Throwable {
            val context = registerServiceWithTheme(null)
                .setHttpRequestCookies(new Cookie(CookieThemeResolver.DEFAULT_COOKIE_NAME, "some-theme"))
                .setSessionAttribute(SessionThemeResolver.THEME_SESSION_ATTRIBUTE_NAME, "some-theme")
                .setParameter(ThemeChangeInterceptor.DEFAULT_PARAM_NAME, StringUtils.EMPTY);
            val interceptor = new ThemeChangeInterceptor(themeResolver, ThemeChangeInterceptor.DEFAULT_PARAM_NAME);
            assertTrue(interceptor.preHandle(context.getHttpServletRequest(), context.getHttpServletResponse(), new Object()));
            val cookie = context.getHttpServletResponse().getCookie(CookieThemeResolver.DEFAULT_COOKIE_NAME);
            assertNotNull(cookie);
            assertEquals(0, cookie.getMaxAge());
            assertNull(context.getSessionAttribute(SessionThemeResolver.THEME_SESSION_ATTRIBUTE_NAME));
            assertEquals("example", themeResolver.resolveThemeName(context.getHttpServletRequest()));
        }

        private MockRequestContext registerServiceWithTheme(final String theme) throws Exception {
            val context = MockRequestContext.create(applicationContext);
            val registeredService = RegisteredServiceTestUtils.getRegisteredService(UUID.randomUUID().toString());
            registeredService.setTheme(theme);
            servicesManager.save(registeredService);
            val service = RegisteredServiceTestUtils.getService(registeredService.getServiceId());
            WebUtils.putServiceIntoFlowScope(context, service);
            return context;
        }
    }
}
