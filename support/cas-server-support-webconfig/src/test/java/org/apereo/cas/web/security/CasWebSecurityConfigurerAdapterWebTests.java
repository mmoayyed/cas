package org.apereo.cas.web.security;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.throttle.AuthenticationThrottlingMetrics;
import org.apereo.cas.throttle.ClientAddressThrottle;
import org.apereo.cas.throttle.ConcurrentThrottledSubmissionsStore;
import org.apereo.cas.web.CasWebSecurityConfigurer;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.io.FileUtils;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * This is {@link CasWebSecurityConfigurerAdapterWebTests}.
 *
 * @author Misagh Moayyed
 * @since 6.1.0
 */
@SpringBootTest(
    classes = {
        CasWebSecurityConfigurerAdapterWebTests.WebTestConfiguration.class,
        BaseWebSecurityTests.SharedTestConfiguration.class
    },
    properties = {
        "spring.security.user.name=casuser",
        "spring.security.user.password=Mellon",
        "spring.web.resources.static-locations=file:${java.io.tmpdir}/static",

        "management.endpoints.access.default=UNRESTRICTED",
        "management.endpoints.web.exposure.include=*",

        "cas.monitor.endpoints.endpoint.beans.access=ANONYMOUS",
        "cas.monitor.endpoints.endpoint.info.access=DENY",
        "cas.monitor.endpoints.endpoint.env.access=AUTHENTICATED",
        "cas.monitor.endpoints.endpoint.conditions.access=PERMIT",

        "cas.audit.engine.alternate-client-addr-header-name=X-Forwarded-For",
        "cas.monitor.endpoints.endpoint.health.access=IP_ADDRESS",
        "cas.monitor.endpoints.endpoint.health.required-ip-addresses[0]=196.+",
        "cas.monitor.endpoints.endpoint.health.required-ip-addresses[1]=10.0.0.0/24",
        "cas.monitor.endpoints.endpoint.health.required-ip-addresses[2]=172.16.0.0/16",
        "cas.monitor.endpoints.endpoint.health.required-ip-addresses[3]=200\\\\.0\\\\.0\\\\....",
        "cas.monitor.endpoints.form-login-enabled=true",
        "cas.authn.throttle.failure.threshold=2",
        "cas.authn.throttle.failure.range-seconds=60"
    }, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnableConfigurationProperties(CasConfigurationProperties.class)
@Tag("ApacheTomcat")
@ExtendWith(CasTestExtension.class)
@Slf4j
class CasWebSecurityConfigurerAdapterWebTests {
    @Autowired
    private WebApplicationContext webApplicationContext;

    private MockMvc mvc;

    @BeforeAll
    public static void beforeAll() throws Exception {
        val parent = new File(System.getProperty("java.io.tmpdir"), "static");
        if (!parent.exists()) {
            assertTrue(parent.mkdirs());
        }
        val root = new File(parent, "hello");
        if (!root.exists()) {
            assertTrue(root.mkdirs());
        }
        val data = new File(root, "data.txt");
        FileUtils.writeStringToFile(data, "Hello, World!", StandardCharsets.UTF_8);
        LOGGER.info("Writing static data file to [{}]", data);
    }

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders
            .webAppContextSetup(webApplicationContext)
            .apply(springSecurity())
            .defaultRequest(get("/")
                .contextPath("/cas")
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_PLAIN)
                .contentType(MediaType.APPLICATION_JSON))
            .build();
    }

    @Test
    void verifyCasLoginBasicAuth() throws Throwable {
        mvc.perform(post("/cas/login")
                .with(httpBasic("clientid", "clientsecret")))
            .andExpect(status().isOk());
    }

    @Test
    void verifyAccessToEndpoints() throws Throwable {
        mvc.perform(get("/cas/actuator/beans")).andExpect(status().isOk());
        mvc.perform(get("/cas/actuator/conditions")).andExpect(status().isOk());

        mvc.perform(get("/cas/actuator/info")
                .with(httpBasic("casuser", "Mellon")))
            .andExpect(status().isForbidden());
        mvc.perform(get("/cas/actuator/info"))
            .andExpect(status().isUnauthorized());
        mvc.perform(get("/cas/actuator/env")
                .with(httpBasic("casuser", "Mellon")))
            .andExpect(status().isOk());
        mvc.perform(get("/cas/actuator/health")
                .header("X-Forwarded-For", "196.1.1.0"))
            .andExpect(status().isOk());
        mvc.perform(get("/cas/actuator/health").header("X-Forwarded-For", "10.0.0.9"))
            .andExpect(status().isOk());
        mvc.perform(get("/cas/actuator/health").header("X-Forwarded-For", "172.16.55.9"))
            .andExpect(status().isOk());
        mvc.perform(get("/cas/actuator/health").header("X-Forwarded-For", "200.0.0.123"))
            .andExpect(status().isOk());
        mvc.perform(get("/cas/actuator/health").header("X-Forwarded-For", "192.168.0.1"))
            .andExpect(status().isUnauthorized());

        mvc.perform(get("/cas/actuator/health")).andExpect(status().isUnauthorized());
        mvc.perform(get("/cas/custom")).andExpect(status().isUnauthorized());
    }

    /**
     * Failed logins to the administrative endpoints, by HTTP Basic or by the administrative login form, are throttled per
     * client address by the rules of failure throttling: once the threshold is reached, even the right credentials are
     * answered with {@code 429} and a {@code Retry-After} header, while other addresses are not affected. Requests
     * without credentials, and failed logins to endpoints that throttle them on their own, are not counted. Failures and
     * refused logins are counted by the metrics of authentication throttling.
     */
    @Test
    void verifyFailedAdministrativeLoginsAreThrottled() throws Throwable {
        val previous = ClientInfoHolder.getClientInfo();
        val meterRegistry = webApplicationContext.getBean(MeterRegistry.class);
        val failuresBefore = meterRegistry.counter(AuthenticationThrottlingMetrics.FAILURES, "kind", "admin").count();
        val refusedBefore = meterRegistry.counter(AuthenticationThrottlingMetrics.REFUSED, "cause", "failures").count();
        try {
            ClientInfoHolder.setClientInfo(new ClientInfo("10.77.0.1", "10.77.0.1", "Firefox", "London"));
            mvc.perform(get("/cas/actuator/env")).andExpect(status().isUnauthorized());
            mvc.perform(get("/cas/actuator/env")).andExpect(status().isUnauthorized());
            mvc.perform(get("/cas/actuator/env").with(httpBasic("casuser", "Mellon"))).andExpect(status().isOk());
            mvc.perform(get("/cas/actuator/env").with(httpBasic("casuser", "BadPassword"))).andExpect(status().isUnauthorized());
            mvc.perform(post("/cas/adminlogin").param("username", "casuser").param("password", "BadPassword"))
                .andExpect(status().is3xxRedirection());
            mvc.perform(get("/cas/actuator/env").with(httpBasic("casuser", "Mellon")))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
            assertTrue(meterRegistry.counter(AuthenticationThrottlingMetrics.FAILURES, "kind", "admin").count() - failuresBefore >= 2);
            assertTrue(meterRegistry.counter(AuthenticationThrottlingMetrics.REFUSED, "cause", "failures").count() - refusedBefore >= 1);

            ClientInfoHolder.setClientInfo(new ClientInfo("10.77.0.2", "10.77.0.2", "Firefox", "London"));
            for (var attempt = 0; attempt < 3; attempt++) {
                mvc.perform(get("/cas/custom").with(httpBasic("casuser", "BadPassword"))).andExpect(status().isUnauthorized());
            }
            mvc.perform(get("/cas/actuator/env").with(httpBasic("casuser", "Mellon"))).andExpect(status().isOk());
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * An administrative login earns its client address the address concurrency factor only when it authenticated, as the
     * security context tells once the chain is done: a login that gives its count back without an authentication leaves
     * the address held back at the threshold, so that a first burst of guesses gets no more attempts through.
     *
     * @throws Throwable the throwable
     */
    @Test
    void verifyOnlyAuthenticatedLoginsEarnConcurrencyFactor() throws Throwable {
        val properties = new CasConfigurationProperties();
        properties.getAuthn().getThrottle().getFailure().setThreshold(2).setRangeSeconds(60).setAddressConcurrencyFactor(5);
        val store = new ConcurrentThrottledSubmissionsStore(properties);
        val throttle = new ClientAddressThrottle(properties,
            new StaticListableBeanFactory(Map.of("store", store)).getBeanProvider(ThrottledSubmissionsStore.class),
            CasAdministrativeLoginThrottleFilter.THROTTLE_KEY_PREFIX, new StaticListableBeanFactory().getBeanProvider(MeterRegistry.class));
        val filter = new CasAdministrativeLoginThrottleFilter(throttle, _ -> false, _ -> false);
        val previous = ClientInfoHolder.getClientInfo();
        try {
            ClientInfoHolder.setClientInfo(new ClientInfo("10.78.0.1", "10.78.0.1", "Firefox", "London"));
            filter.doFilter(newBasicLogin(), new MockHttpServletResponse(), (_, response) -> ((HttpServletResponse) response).setStatus(200));
            assertEquals(2, IntStream.range(0, 10).filter(_ -> throttle.reserve(newBasicLogin()).isEmpty()).count());
            store.remove(CasAdministrativeLoginThrottleFilter.THROTTLE_KEY_PREFIX + "10.78.0.1");

            val authenticating = (FilterChain) (_, response) -> {
                SecurityContextHolder.getContextHolderStrategy().getContext()
                    .setAuthentication(UsernamePasswordAuthenticationToken.authenticated("casuser", null, List.of()));
                ((HttpServletResponse) response).setStatus(200);
            };
            try {
                filter.doFilter(newBasicLogin(), new MockHttpServletResponse(), authenticating);
            } finally {
                SecurityContextHolder.getContextHolderStrategy().clearContext();
            }
            assertEquals(10, IntStream.range(0, 12).filter(_ -> throttle.reserve(newBasicLogin()).isEmpty()).count());
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    private static MockHttpServletRequest newBasicLogin() {
        val request = new MockHttpServletRequest("GET", "/cas/actuator/env");
        request.addHeader(HttpHeaders.AUTHORIZATION, "Basic " + Base64.getEncoder().encodeToString("casuser:Mellon".getBytes(StandardCharsets.UTF_8)));
        return request;
    }

    @Test
    void verifyCsrfProtectionOfAllConfigurers() throws Throwable {
        mvc.perform(post("/cas/first")).andExpect(status().isForbidden());
        mvc.perform(post("/cas/second")).andExpect(status().isForbidden());

        val result = mvc.perform(get("/cas/first"))
            .andExpect(status().isOk())
            .andExpect(cookie().exists("XSRF-TOKEN"))
            .andReturn();
        val cookie = Objects.requireNonNull(result.getResponse().getCookie("XSRF-TOKEN"));
        val maskedToken = ((CsrfToken) Objects.requireNonNull(result.getRequest().getAttribute(CsrfToken.class.getName()))).getToken();
        assertNotEquals(cookie.getValue(), maskedToken);

        mvc.perform(post("/cas/first").cookie(cookie).header("X-CSRF-TOKEN", cookie.getValue()))
            .andExpect(status().isOk());
        mvc.perform(post("/cas/second").cookie(cookie).header("X-CSRF-TOKEN", maskedToken))
            .andExpect(status().isOk());
        mvc.perform(post("/cas/second").cookie(cookie).header("X-CSRF-TOKEN", "unknown"))
            .andExpect(status().isForbidden());
    }

    @Test
    void verifyCsrfProtectionOfBrowserSessions() throws Throwable {
        val browserSession = (RequestPostProcessor) request -> {
            request.setRequestedSessionId("browser-session");
            request.setRequestedSessionIdFromCookie(true);
            return request;
        };
        mvc.perform(post("/cas/session-only")).andExpect(status().isOk());
        mvc.perform(post("/cas/session-only").with(browserSession)).andExpect(status().isForbidden());
        mvc.perform(post("/cas/session-only").with(browserSession).with(httpBasic("casuser", "Mellon")))
            .andExpect(status().isOk());

        val result = mvc.perform(get("/cas/session-only").with(browserSession))
            .andExpect(status().isOk())
            .andExpect(cookie().exists("XSRF-TOKEN"))
            .andReturn();
        val cookie = Objects.requireNonNull(result.getResponse().getCookie("XSRF-TOKEN"));
        mvc.perform(post("/cas/session-only").with(browserSession).cookie(cookie).header("X-CSRF-TOKEN", cookie.getValue()))
            .andExpect(status().isOk());
        mvc.perform(post("/cas/session-only").with(browserSession).cookie(cookie).param("_csrf", cookie.getValue()))
            .andExpect(status().isOk());

        val springSession = (RequestPostProcessor) request -> {
            request.setRequestedSessionId("spring-session");
            request.setRequestedSessionIdFromCookie(false);
            request.setRequestedSessionIdFromURL(false);
            return request;
        };
        mvc.perform(post("/cas/session-only").with(springSession)).andExpect(status().isForbidden());
        mvc.perform(post("/cas/session-only").with(httpBasic("casuser", "Mellon")).header("Sec-Fetch-Site", "cross-site"))
            .andExpect(status().isForbidden());
        mvc.perform(post("/cas/session-only").with(httpBasic("casuser", "Mellon")).header("Sec-Fetch-Site", "same-origin"))
            .andExpect(status().isOk());
        mvc.perform(post("/cas/session-only").header("Authorization", "Bearer some-token").header("Sec-Fetch-Site", "cross-site"))
            .andExpect(status().isOk());
        mvc.perform(post("/cas/session-only").with(browserSession)
                .header("Authorization", "Bearer some-token").header("Sec-Fetch-Site", "cross-site"))
            .andExpect(status().isForbidden());
    }

    @Test
    void verifyBrowserSessionOfSpringSession() {
        val tomcatRequest = new MockHttpServletRequest("POST", "/session-only");
        tomcatRequest.setRequestedSessionIdFromCookie(false);
        tomcatRequest.setRequestedSessionIdFromURL(false);
        val springSessionRequest = new HttpServletRequestWrapper(tomcatRequest) {
            @Override
            public String getRequestedSessionId() {
                return "spring-session";
            }
        };
        assertTrue(CasWebSecurityConfigurerAdapter.isBrowserSessionRequest(springSessionRequest));

        val urlSession = new MockHttpServletRequest("POST", "/session-only");
        urlSession.setRequestedSessionId("from-url");
        urlSession.setRequestedSessionIdFromCookie(false);
        urlSession.setRequestedSessionIdFromURL(true);
        assertFalse(CasWebSecurityConfigurerAdapter.isBrowserSessionRequest(urlSession));
    }

    @Test
    void verifyStaticResources() throws Throwable {
        mvc.perform(get("/cas/hello/data.txt")).andExpect(status().isOk());
    }

    /**
     * Actuator endpoints served from the root of the application, where Spring Boot reports the base path as empty,
     * must not keep the security filter chain from starting.
     */
    @Nested
    @TestPropertySource(properties = "management.endpoints.web.base-path=/")
    class RootBasePathTests {
        @Test
        void verifyAccessToRootEndpoints() throws Throwable {
            mvc.perform(get("/cas/beans")).andExpect(status().isOk());
            mvc.perform(get("/cas/info")).andExpect(status().isUnauthorized());
            mvc.perform(get("/cas/env").with(httpBasic("casuser", "Mellon"))).andExpect(status().isOk());
        }
    }

    /**
     * An endpoint that is turned on without a security rule of its own is protected by the default rule.
     */
    @Nested
    @TestPropertySource(properties = {
        "management.endpoint.metrics.access=UNRESTRICTED",
        "cas.monitor.endpoints.endpoint.defaults.access=AUTHENTICATED"
    })
    class DefaultEndpointRuleTests {
        @Test
        void verifyDefaultRuleApplies() throws Throwable {
            mvc.perform(get("/cas/actuator/metrics")).andExpect(status().isUnauthorized());
            mvc.perform(get("/cas/actuator/metrics").with(httpBasic("casuser", "Mellon"))).andExpect(status().isOk());
        }
    }

    @Nested
    @TestPropertySource(properties = "management.endpoint.metrics.access=UNRESTRICTED")
    class UndefinedEndpointRuleTests {
        @Test
        void verifyAccessIsDenied() throws Throwable {
            mvc.perform(get("/cas/actuator/metrics")).andExpect(status().isUnauthorized());
            mvc.perform(get("/cas/actuator/metrics").with(httpBasic("casuser", "Mellon"))).andExpect(status().isForbidden());
        }
    }

    @TestConfiguration(value = "WebTestConfiguration", proxyBeanMethods = false)
    static class WebTestConfiguration {

        static class BaseController {
            @GetMapping
            public ResponseEntity getMethod() {
                return ResponseEntity.ok().build();
            }

            @PostMapping
            public ResponseEntity postMethod() {
                return ResponseEntity.ok().build();
            }
        }

        @RestController("AccessTokenController")
        @RequestMapping("/oidc/accessToken")
        static class AccessTokenController extends BaseController {
        }

        @RestController("LoginController")
        @RequestMapping("/login")
        static class LoginController extends BaseController {
        }

        @RestController("CustomController")
        @RequestMapping("/custom")
        static class CustomController extends BaseController {
        }

        @RestController("FirstCsrfProtectedController")
        @RequestMapping("/first")
        static class FirstCsrfProtectedController extends BaseController {
        }

        @RestController("SecondCsrfProtectedController")
        @RequestMapping("/second")
        static class SecondCsrfProtectedController extends BaseController {
        }

        @RestController("SessionCsrfProtectedController")
        @RequestMapping("/session-only")
        static class SessionCsrfProtectedController extends BaseController {
        }

        @Bean
        public CasWebSecurityConfigurer<HttpSecurity> sessionCsrfProtectedConfigurer() {
            return new CasWebSecurityConfigurer<>() {
                @Override
                public List<String> getIgnoredEndpoints() {
                    return List.of("/session-only");
                }

                @Override
                public List<String> getCsrfProtectedSessionEndpoints() {
                    return List.of("/session-only/**");
                }
            };
        }

        @Bean
        public CasWebSecurityConfigurer<HttpSecurity> selfThrottledConfigurer() {
            return new CasWebSecurityConfigurer<>() {
                @Override
                public List<String> getSelfThrottledEndpoints() {
                    return List.of("/custom/**");
                }
            };
        }

        @Bean
        public CasWebSecurityConfigurer<HttpSecurity> firstCsrfProtectedConfigurer() {
            return csrfProtectedConfigurer("/first");
        }

        @Bean
        public CasWebSecurityConfigurer<HttpSecurity> secondCsrfProtectedConfigurer() {
            return csrfProtectedConfigurer("/second");
        }

        private static CasWebSecurityConfigurer<HttpSecurity> csrfProtectedConfigurer(final String endpoint) {
            return new CasWebSecurityConfigurer<>() {
                @Override
                public List<String> getIgnoredEndpoints() {
                    return List.of(endpoint);
                }

                @Override
                public List<String> getCsrfProtectedEndpoints() {
                    return List.of(endpoint + "/**");
                }
            };
        }
    }
}
