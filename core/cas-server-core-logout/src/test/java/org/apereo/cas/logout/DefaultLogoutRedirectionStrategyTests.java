package org.apereo.cas.logout;

import module java.base;
import org.apereo.cas.CasProtocolConstants;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.authentication.principal.ServiceFactory;
import org.apereo.cas.authentication.principal.WebApplicationService;
import org.apereo.cas.config.CasCoreAuthenticationAutoConfiguration;
import org.apereo.cas.config.CasCoreAutoConfiguration;
import org.apereo.cas.config.CasCoreLogoutAutoConfiguration;
import org.apereo.cas.config.CasCoreNotificationsAutoConfiguration;
import org.apereo.cas.config.CasCoreServicesAutoConfiguration;
import org.apereo.cas.config.CasCoreTicketsAutoConfiguration;
import org.apereo.cas.config.CasCoreWebAutoConfiguration;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.logout.slo.ChainingSingleLogoutServiceLogoutUrlBuilder;
import org.apereo.cas.logout.slo.DefaultSingleLogoutServiceLogoutUrlBuilder;
import org.apereo.cas.logout.slo.SingleLogoutServiceLogoutUrlBuilder;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.util.MockRequestContext;
import org.apereo.cas.util.RandomUtils;
import org.apereo.cas.util.http.HttpRequestUtils;
import org.apereo.cas.util.spring.boot.SpringBootTestAutoConfigurations;
import org.apereo.cas.web.UrlValidator;
import org.apereo.cas.web.support.ArgumentExtractor;
import org.apereo.cas.web.support.WebUtils;
import lombok.val;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link DefaultLogoutRedirectionStrategyTests}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@Tag("Logout")
@ExtendWith(CasTestExtension.class)
class DefaultLogoutRedirectionStrategyTests {

    private static MockRequestContext getMockRequestContext() throws Exception {
        val context = MockRequestContext.create();
        context.setRequestURI(CasProtocolConstants.ENDPOINT_LOGOUT);
        return context;
    }

    @SpringBootTestAutoConfigurations
    @SpringBootTest(classes = {
        CasCoreLogoutAutoConfiguration.class,
        CasCoreTicketsAutoConfiguration.class,
        CasCoreServicesAutoConfiguration.class,
        CasCoreWebAutoConfiguration.class,
        CasCoreAuthenticationAutoConfiguration.class,
        CasCoreNotificationsAutoConfiguration.class,
        CasCoreAutoConfiguration.class
    })
    @EnableConfigurationProperties(CasConfigurationProperties.class)
    static class BaseTests {
        @Autowired
        @Qualifier("defaultLogoutRedirectionStrategy")
        protected LogoutRedirectionStrategy defaultLogoutRedirectionStrategy;

        @Autowired
        @Qualifier(ServicesManager.BEAN_NAME)
        protected ServicesManager servicesManager;

        @Autowired
        @Qualifier(ArgumentExtractor.BEAN_NAME)
        protected ArgumentExtractor argumentExtractor;

        @Autowired
        @Qualifier(WebApplicationService.BEAN_NAME_FACTORY)
        protected ServiceFactory<WebApplicationService> webApplicationServiceFactory;

        @Autowired
        @Qualifier("singleLogoutServiceLogoutUrlBuilder")
        protected SingleLogoutServiceLogoutUrlBuilder singleLogoutServiceLogoutUrlBuilder;

        @Autowired
        @Qualifier(UrlValidator.BEAN_NAME)
        protected UrlValidator urlValidator;

        @Autowired
        protected CasConfigurationProperties casProperties;
    }

    @Nested
    class FollowServiceRedirectsDisabledTests extends BaseTests {
        @Test
        void verifyServiceIsNotLookedUp() throws Throwable {
            val serviceId = "https://%s.example.org".formatted(UUID.randomUUID());
            servicesManager.save(RegisteredServiceTestUtils.getRegisteredService(serviceId));
            val context = getMockRequestContext();
            context.setParameter(CasProtocolConstants.PARAMETER_SERVICE, serviceId);

            val response = defaultLogoutRedirectionStrategy.handle(context.getHttpServletRequest(), context.getHttpServletResponse());
            assertTrue(response.getService().isEmpty());
            assertTrue(response.getLogoutRedirectUrl().isEmpty());

            val mockServicesManager = mock(ServicesManager.class);
            val strategy = new DefaultLogoutRedirectionStrategy(argumentExtractor, casProperties,
                singleLogoutServiceLogoutUrlBuilder, webApplicationServiceFactory, mockServicesManager);
            assertTrue(strategy.handle(context.getHttpServletRequest(), context.getHttpServletResponse()).getService().isEmpty());
            verifyNoInteractions(mockServicesManager);
        }
    }

    @Nested
    @TestPropertySource(properties = "cas.logout.follow-service-redirects=true")
    class NoRedirectTests extends BaseTests {
        @Test
        void verifyNoRedirect() throws Throwable {
            val context = getMockRequestContext();
            assertTrue(defaultLogoutRedirectionStrategy.supports(context.getHttpServletRequest(), context.getHttpServletResponse()));
            var response = defaultLogoutRedirectionStrategy.handle(context.getHttpServletRequest(), context.getHttpServletResponse());
            assertTrue(response.getLogoutRedirectUrl().isEmpty());

            WebUtils.putLogoutRedirectUrl(context.getHttpServletRequest(), "https://github.com/apereo/cas");
            response = defaultLogoutRedirectionStrategy.handle(context.getHttpServletRequest(), context.getHttpServletResponse());
            assertFalse(response.getLogoutRedirectUrl().isEmpty());
            assertEquals("https://github.com/apereo/cas", response.getLogoutRedirectUrl().get());
        }
    }

    @Nested
    @TestPropertySource(properties = "cas.logout.follow-service-redirects=true")
    class RedirectTests extends BaseTests {
        @Test
        void verifyRedirectToTrustedUrl() throws Throwable {
            val context = getMockRequestContext();
            WebUtils.putLogoutRedirectUrl(context.getHttpServletRequest(), "https://github.com/apereo/cas");
            var response = defaultLogoutRedirectionStrategy.handle(context.getHttpServletRequest(), context.getHttpServletResponse());
            assertFalse(response.getLogoutRedirectUrl().isEmpty());
            assertEquals("https://github.com/apereo/cas", response.getLogoutRedirectUrl().get());
        }
    }

    @Nested
    @TestPropertySource(properties = {
        "cas.logout.follow-service-redirects=true",
        "cas.logout.redirect-parameter=targetParam"
    })
    class RedirectToServiceTests extends BaseTests {
        @Test
        void verifyRedirectToService() throws Throwable {
            val context = getMockRequestContext();
            context.setParameter("targetParam", "https://github.com/apereo/cas");

            var response = defaultLogoutRedirectionStrategy.handle(context.getHttpServletRequest(), context.getHttpServletResponse());
            assertTrue(response.getLogoutRedirectUrl().isEmpty());

            servicesManager.save(RegisteredServiceTestUtils.getRegisteredService("https://github.com/apereo/cas"));
            response = defaultLogoutRedirectionStrategy.handle(context.getHttpServletRequest(), context.getHttpServletResponse());
            assertFalse(response.getLogoutRedirectUrl().isEmpty());
            assertEquals("https://github.com/apereo/cas", response.getLogoutRedirectUrl().get());
        }

        @Test
        void verifyServiceIsLookedUpOnce() throws Throwable {
            val serviceId = "https://%s.example.org".formatted(UUID.randomUUID());
            val mockServicesManager = mock(ServicesManager.class);
            when(mockServicesManager.findServiceBy(any(Service.class))).thenReturn(RegisteredServiceTestUtils.getRegisteredService(serviceId));
            val builder = new ChainingSingleLogoutServiceLogoutUrlBuilder(
                List.of(new DefaultSingleLogoutServiceLogoutUrlBuilder(mockServicesManager, urlValidator)));
            val strategy = new DefaultLogoutRedirectionStrategy(argumentExtractor, casProperties,
                builder, webApplicationServiceFactory, mockServicesManager);

            val context = getMockRequestContext();
            context.setParameter("targetParam", serviceId);
            val response = strategy.handle(context.getHttpServletRequest(), context.getHttpServletResponse());
            assertEquals(serviceId, response.getLogoutRedirectUrl().orElseThrow());
            assertEquals(serviceId, response.getService().orElseThrow().getId());
            verify(mockServicesManager).findServiceBy(any(Service.class));
        }

        /**
         * The browser is sent after logout to a registered service whose URL names a scheme that leaves the page, such as
         * the custom scheme of a native application or {@code https}, but never to one that runs or loads content in the
         * CAS origin or reads local resources, however the scheme is written: in another case, or with the control
         * characters and whitespace that browsers drop from it. A URL without a scheme is refused too. A refused URL is
         * not looked up.
         */
        @Test
        void verifyRedirectOnlyToNavigableUrls() throws Throwable {
            val mockServicesManager = mock(ServicesManager.class);
            val builder = new ChainingSingleLogoutServiceLogoutUrlBuilder(
                List.of(new DefaultSingleLogoutServiceLogoutUrlBuilder(mockServicesManager, urlValidator)));
            val strategy = new DefaultLogoutRedirectionStrategy(argumentExtractor, casProperties,
                builder, webApplicationServiceFactory, mockServicesManager);
            val refused = List.of(
                "javascript:alert(document.domain)", "JavaScript:alert(1)", " javascript:alert(1)", "java\tscript:alert(1)",
                "java\nscript:alert(1)", "\u0000javascript:alert(1)", "javascript\u200b:alert(1)", "j a v a s c r i p t:alert(1)",
                "data:text/html,logout", "DATA:text/html;base64,PHNjcmlwdD4=", "vbscript:msgbox(1)", "VBScript:msgbox(1)",
                "blob:https://app.example.org/6b8b4567", "file:///etc/passwd", "FILE://server/share", "about:blank",
                "//evil.example.org/logout", "/cas/login", "evil.example.org/logout", ":myapp", "1app://callback");
            for (val serviceId : refused) {
                val context = getMockRequestContext();
                context.setParameter("targetParam", serviceId);
                val response = strategy.handle(context.getHttpServletRequest(), context.getHttpServletResponse());
                assertTrue(response.getLogoutRedirectUrl().isEmpty(), serviceId);
                assertTrue(response.getService().isEmpty(), serviceId);
                assertFalse(HttpRequestUtils.isNavigableUrl(serviceId), serviceId);
            }
            verifyNoInteractions(mockServicesManager);

            when(mockServicesManager.findServiceBy(any(Service.class))).thenReturn(RegisteredServiceTestUtils.getRegisteredService(".+"));
            for (val serviceId : List.of("myapp://callback", "com.example.app:/oauth/logout", "MyApp+X.v2://logout?done=true",
                "HTTPS://%s.example.org/logout".formatted(UUID.randomUUID()), "https://app.example.org/logout#javascript:x")) {
                val context = getMockRequestContext();
                context.setParameter("targetParam", serviceId);
                val response = strategy.handle(context.getHttpServletRequest(), context.getHttpServletResponse());
                assertEquals(serviceId, response.getLogoutRedirectUrl().orElseThrow(), serviceId);
                assertEquals(serviceId, response.getService().orElseThrow().getOriginalUrl(), serviceId);
            }
        }

        /**
         * A custom scheme is followed only for a registered service that accepts it.
         */
        @Test
        void verifyRedirectToRegisteredCustomScheme() throws Throwable {
            val serviceId = "app%s://callback".formatted(RandomUtils.randomAlphabetic(8).toLowerCase(Locale.ENGLISH));
            val context = getMockRequestContext();
            context.setParameter("targetParam", serviceId);
            assertTrue(defaultLogoutRedirectionStrategy.handle(context.getHttpServletRequest(), context.getHttpServletResponse())
                .getLogoutRedirectUrl().isEmpty());

            servicesManager.save(RegisteredServiceTestUtils.getRegisteredService(serviceId));
            assertEquals(serviceId, defaultLogoutRedirectionStrategy.handle(context.getHttpServletRequest(), context.getHttpServletResponse())
                .getLogoutRedirectUrl().orElseThrow());
        }
    }

    @Nested
    @TestPropertySource(properties = {
        "cas.logout.follow-service-redirects=true",
        "cas.view.default-redirect-url=https://google.com"
    })
    class DefaultServiceTests extends BaseTests {
        @Test
        void verifyRedirectToDefaultServiceInConfig() throws Throwable {
            val context = getMockRequestContext();
            servicesManager.save(RegisteredServiceTestUtils.getRegisteredService("https://google.com"));
            val response = defaultLogoutRedirectionStrategy.handle(context.getHttpServletRequest(), context.getHttpServletResponse());
            assertFalse(response.getLogoutRedirectUrl().isEmpty());
            assertEquals("https://google.com", response.getLogoutRedirectUrl().get());
        }

        @Test
        void verifyRedirectToNonDefaultUrl() throws Throwable {
            val context = getMockRequestContext();
            servicesManager.save(RegisteredServiceTestUtils.getRegisteredService("https://google.com"));
            WebUtils.putLogoutRedirectUrl(context.getHttpServletRequest(), "https://google.com/search");
            val response = defaultLogoutRedirectionStrategy.handle(context.getHttpServletRequest(),
                    context.getHttpServletResponse());
            assertFalse(response.getLogoutRedirectUrl().isEmpty());
            assertEquals("https://google.com/search", response.getLogoutRedirectUrl().get());
        }
    }
}
