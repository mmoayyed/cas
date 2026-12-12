package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.config.CasHibernateJpaAutoConfiguration;
import org.apereo.cas.config.CasJdbcAuditAutoConfiguration;
import org.apereo.cas.config.CasJdbcThrottlingAutoConfiguration;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.throttle.DefaultThrottledSubmissionHandlerInterceptorAdapter;
import lombok.Getter;
import lombok.val;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.NestedTestConfiguration;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit test for {@link JdbcThrottledSubmissionHandlerInterceptorAdapter}.
 *
 * @author Marvin S. Addison
 * @since 3.0.0
 */
@SpringBootTest(classes = {
    CasJdbcThrottlingAutoConfiguration.class,
    CasJdbcAuditAutoConfiguration.class,
    CasHibernateJpaAutoConfiguration.class,
    BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class
}, properties = {
    "cas.authn.throttle.core.username-parameter=username",
    "cas.authn.throttle.failure.code=AUTHENTICATION_FAILED",
    "cas.authn.throttle.core.username-parameter=username",
    "cas.authn.throttle.failure.range-seconds=3",
    "cas.authn.throttle.failure.threshold=3",
    "cas.audit.jdbc.asynchronous=false"
})
@Getter
@Tag("JDBC")
@ExtendWith(CasTestExtension.class)
class JdbcThrottledSubmissionHandlerInterceptorAdapterTests extends BaseThrottledSubmissionHandlerInterceptorAdapterTests {

    @Autowired
    @Qualifier(ThrottledSubmissionHandlerInterceptor.BEAN_NAME)
    private ThrottledSubmissionHandlerInterceptor throttle;

    @Test
    void verifyRecords() {
        val request = new MockHttpServletRequest();
        request.setRemoteAddr("1.2.3.4");
        request.setLocalAddr("4.5.6.7");
        request.setRemoteUser("cas");
        request.addHeader(HttpHeaders.USER_AGENT, "Firefox");
        ClientInfoHolder.setClientInfo(ClientInfo.from(request));
        assertInstanceOf(JdbcThrottledSubmissionHandlerInterceptorAdapter.class, throttle);
        throttle.recordSubmissionFailure(request);
    }

    /**
     * A throttle bean the deployment defines under the throttle's bean name is kept, not replaced by the JDBC one.
     */
    @Nested
    @NestedTestConfiguration(NestedTestConfiguration.EnclosingConfiguration.OVERRIDE)
    @SpringBootTest(classes = {
        CustomThrottleTestConfiguration.class,
        CasJdbcThrottlingAutoConfiguration.class,
        CasJdbcAuditAutoConfiguration.class,
        CasHibernateJpaAutoConfiguration.class,
        BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class
    }, properties = {
        "cas.authn.throttle.failure.range-seconds=3",
        "cas.authn.throttle.failure.threshold=3"
    })
    @ExtendWith(CasTestExtension.class)
    class CustomThrottleTests {
        @Autowired
        @Qualifier(ThrottledSubmissionHandlerInterceptor.BEAN_NAME)
        private ThrottledSubmissionHandlerInterceptor throttle;

        @Test
        void verifyCustomThrottleIsKept() {
            assertSame(CustomThrottleTestConfiguration.CUSTOM_THROTTLE, throttle);
        }
    }

    /**
     * With the JDBC throttle turned off, failed attempts are throttled in memory rather than not at all.
     */
    @Nested
    @NestedTestConfiguration(NestedTestConfiguration.EnclosingConfiguration.OVERRIDE)
    @SpringBootTest(classes = {
        CasJdbcThrottlingAutoConfiguration.class,
        CasJdbcAuditAutoConfiguration.class,
        CasHibernateJpaAutoConfiguration.class,
        BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class
    }, properties = {
        "cas.authn.throttle.jdbc.enabled=false",
        "cas.authn.throttle.failure.range-seconds=3",
        "cas.authn.throttle.failure.threshold=3"
    })
    @ExtendWith(CasTestExtension.class)
    class DisabledTests {
        @Autowired
        @Qualifier(ThrottledSubmissionHandlerInterceptor.BEAN_NAME)
        private ThrottledSubmissionHandlerInterceptor throttle;

        @Test
        void verifyInMemoryThrottle() {
            assertInstanceOf(DefaultThrottledSubmissionHandlerInterceptorAdapter.class, throttle);
        }
    }

    @TestConfiguration(value = "CustomThrottleTestConfiguration", proxyBeanMethods = false)
    static class CustomThrottleTestConfiguration {
        static final ThrottledSubmissionHandlerInterceptor CUSTOM_THROTTLE = ThrottledSubmissionHandlerInterceptor.noOp();

        @Bean
        public ThrottledSubmissionHandlerInterceptor authenticationThrottle() {
            return CUSTOM_THROTTLE;
        }
    }
}
