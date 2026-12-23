package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.config.CasHibernateJpaAutoConfiguration;
import org.apereo.cas.config.CasJdbcThrottlingAutoConfiguration;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.throttle.AbstractThrottledSubmissionsStore;
import org.apereo.cas.throttle.AuthenticationThrottlingMetrics;
import org.apereo.cas.throttle.ConcurrentThrottledSubmissionsStore;
import org.apereo.cas.throttle.DefaultThrottledSubmissionHandlerInterceptorAdapter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.Getter;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.hc.core5.http.HttpStatus;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.NestedTestConfiguration;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit test for authentication throttling that keeps its records in a relational database,
 * through {@link JpaThrottledSubmissionsStore}.
 *
 * @author Marvin S. Addison
 * @since 3.0.0
 */
@SpringBootTest(classes = {
    CasJdbcThrottlingAutoConfiguration.class,
    CasHibernateJpaAutoConfiguration.class,
    BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class
}, properties = {
    "cas.authn.throttle.core.username-parameter=username",
    "cas.authn.throttle.failure.range-seconds=3",
    "cas.authn.throttle.failure.threshold=3"
})
@Getter
@Tag("JDBC")
@ExtendWith(CasTestExtension.class)
class JdbcThrottledSubmissionHandlerInterceptorAdapterTests extends BaseThrottledSubmissionHandlerInterceptorAdapterTests {

    @Autowired
    @Qualifier(ThrottledSubmissionHandlerInterceptor.BEAN_NAME)
    private ThrottledSubmissionHandlerInterceptor throttle;

    @Autowired
    @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
    private ThrottledSubmissionsStore<ThrottledSubmission> throttleSubmissionStore;

    @Autowired
    @Qualifier("simpleMeterRegistry")
    private MeterRegistry meterRegistry;

    @Test
    void verifyRecords() throws Throwable {
        assertInstanceOf(DefaultThrottledSubmissionHandlerInterceptorAdapter.class, throttle);
        assertInstanceOf(JpaThrottledSubmissionsStore.class, throttleSubmissionStore);
        val username = "casuser-" + UUID.randomUUID() + "-".repeat(600);
        assertEquals(HttpStatus.SC_UNAUTHORIZED, login(username, "badpassword", IP_ADDRESS).getStatus());
        val record = throttleSubmissionStore.entries()
            .filter(entry -> Strings.CI.contains(entry.getKey(), StringUtils.left(username, 512)))
            .filter(entry -> !AbstractThrottledSubmissionsStore.isAccountKey(entry))
            .findFirst()
            .orElseThrow();
        assertEquals(IP_ADDRESS, record.getClientIpAddress());
        assertNotNull(throttleSubmissionStore.get(record.getKey()));
        throttleSubmissionStore.remove(record.getKey());
        assertFalse(throttleSubmissionStore.contains(record.getKey()));
    }

    /**
     * Releasing removes the records that no longer throttle anyone and keeps recent failures and open locks; the records
     * the scheduled cleanup removes are counted as released by the cleanup. Other tests of this context release too, so a
     * stale record may already be gone when this test releases, and the count is read before the record is stored.
     */
    @Test
    void verifyReleaseKeepsLocksAndRecentFailures() {
        val now = ZonedDateTime.now(ZoneOffset.UTC);
        val prefix = UUID.randomUUID().toString();
        val stale = ThrottledSubmission.builder().id(prefix).key(prefix + "-stale").value(now.minusMinutes(5)).build();
        val recent = ThrottledSubmission.builder().id(prefix).key(prefix + "-recent").value(now).build();
        val locked = ThrottledSubmission.builder().id(prefix).key(prefix + "-locked").value(now.minusMinutes(5))
            .expiration(now.plusMinutes(5)).build();
        List.of(stale, recent, locked).forEach(throttleSubmissionStore::put);
        throttleSubmissionStore.release();
        assertFalse(throttleSubmissionStore.contains(stale.getKey()));
        assertTrue(throttleSubmissionStore.contains(recent.getKey()));
        assertTrue(throttleSubmissionStore.contains(locked.getKey()));

        val releasedBefore = meterRegistry.counter(AuthenticationThrottlingMetrics.RELEASED, "source", "cleanup").count();
        val released = ThrottledSubmission.builder().id(prefix).key(prefix + "-released").value(now.minusMinutes(5)).build();
        throttleSubmissionStore.put(released);
        throttle.release();
        assertFalse(throttleSubmissionStore.contains(released.getKey()));
        assertTrue(meterRegistry.counter(AuthenticationThrottlingMetrics.RELEASED, "source", "cleanup").count() - releasedBefore >= 1);
    }

    /**
     * A lock is kept in the database for its whole window, and removing the user's records unlocks the user.
     */
    @Nested
    @NestedTestConfiguration(NestedTestConfiguration.EnclosingConfiguration.OVERRIDE)
    @SpringBootTest(classes = {
        CasJdbcThrottlingAutoConfiguration.class,
        CasHibernateJpaAutoConfiguration.class,
        BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class
    }, properties = {
        "cas.authn.throttle.failure.range-seconds=30",
        "cas.authn.throttle.failure.threshold=1",
        "cas.authn.throttle.failure.throttle-window-seconds=PT5M"
    })
    @ExtendWith(CasTestExtension.class)
    @Getter
    class LockWindowTests extends BaseThrottledSubmissionHandlerInterceptorAdapterTests {
        @Autowired
        @Qualifier(ThrottledSubmissionHandlerInterceptor.BEAN_NAME)
        private ThrottledSubmissionHandlerInterceptor throttle;

        @Autowired
        @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
        private ThrottledSubmissionsStore<ThrottledSubmission> throttleSubmissionStore;

        @Override
        @Test
        void verifyThrottle() throws Throwable {
            verifyLockedUntilUnlocked(throttleSubmissionStore);
            assertFalse(throttleSubmissionStore.isExpiringOnItsOwn());
        }

        @Test
        void verifyFailuresAndLocksDoNotUndoEachOther() throws Throwable {
            verifyStoreKeepsFailuresAndLocks(throttleSubmissionStore);
        }
    }

    /**
     * A throttle bean the deployment defines under the throttle's bean name is kept.
     */
    @Nested
    @NestedTestConfiguration(NestedTestConfiguration.EnclosingConfiguration.OVERRIDE)
    @SpringBootTest(classes = {
        CustomThrottleTestConfiguration.class,
        CasJdbcThrottlingAutoConfiguration.class,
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
     * With the database turned off, failed attempts are kept in memory rather than not at all.
     */
    @Nested
    @NestedTestConfiguration(NestedTestConfiguration.EnclosingConfiguration.OVERRIDE)
    @SpringBootTest(classes = {
        CasJdbcThrottlingAutoConfiguration.class,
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

        @Autowired
        @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
        private ThrottledSubmissionsStore<ThrottledSubmission> throttleSubmissionStore;

        @Test
        void verifyInMemoryThrottle() {
            assertInstanceOf(DefaultThrottledSubmissionHandlerInterceptorAdapter.class, throttle);
            assertInstanceOf(ConcurrentThrottledSubmissionsStore.class, throttleSubmissionStore);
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
