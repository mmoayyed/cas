package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.config.CasMongoDbThrottlingAutoConfiguration;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.throttle.AbstractThrottledSubmissionsStore;
import org.apereo.cas.throttle.DefaultThrottledSubmissionHandlerInterceptorAdapter;
import org.apereo.cas.util.junit.EnabledIfListeningOnPort;
import lombok.Getter;
import lombok.val;
import org.apache.commons.lang3.Strings;
import org.apache.hc.core5.http.HttpStatus;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.context.scope.refresh.RefreshScope;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.NestedTestConfiguration;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is  {@link MongoDbThrottledSubmissionHandlerInterceptorAdapterTests}, for authentication throttling that keeps its
 * records in MongoDb through {@link MongoDbThrottledSubmissionsStore}.
 *
 * @author Timur Duehr
 * @since 6.0.0
 */
@Tag("MongoDb")
@ExtendWith(CasTestExtension.class)
@SpringBootTest(classes = {
    CasMongoDbThrottlingAutoConfiguration.class,
    BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class
},
    properties = {
        "cas.authn.throttle.core.username-parameter=username",
        "cas.authn.throttle.failure.range-seconds=3",
        "cas.authn.throttle.failure.threshold=3",
        "cas.authn.throttle.mongo.database-name=throttle",
        "cas.authn.throttle.mongo.host=localhost",
        "cas.authn.throttle.mongo.port=27017",
        "cas.authn.throttle.mongo.drop-collection=true",
        "cas.authn.throttle.mongo.user-id=root",
        "cas.authn.throttle.mongo.password=secret",
        "cas.authn.throttle.mongo.authentication-database-name=admin"
})
@Getter
@EnabledIfListeningOnPort(port = 27017)
class MongoDbThrottledSubmissionHandlerInterceptorAdapterTests extends
    BaseThrottledSubmissionHandlerInterceptorAdapterTests {

    @Autowired
    @Qualifier(ThrottledSubmissionHandlerInterceptor.BEAN_NAME)
    private ThrottledSubmissionHandlerInterceptor throttle;

    @Autowired
    @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
    private ThrottledSubmissionsStore<ThrottledSubmission> throttleSubmissionStore;

    @Test
    void verifyRecords() throws Throwable {
        assertInstanceOf(DefaultThrottledSubmissionHandlerInterceptorAdapter.class, throttle);
        assertInstanceOf(MongoDbThrottledSubmissionsStore.class, throttleSubmissionStore);
        val username = "casuser-" + UUID.randomUUID();
        assertEquals(HttpStatus.SC_UNAUTHORIZED, login(username, "badpassword", IP_ADDRESS).getStatus());
        val record = throttleSubmissionStore.entries()
            .filter(entry -> Strings.CI.equals(entry.getUsername(), username))
            .filter(entry -> !AbstractThrottledSubmissionsStore.isAccountKey(entry))
            .findFirst()
            .orElseThrow();
        assertEquals(IP_ADDRESS, record.getClientIpAddress());
        assertNotNull(throttleSubmissionStore.get(record.getKey()));
        throttleSubmissionStore.remove(record.getKey());
        assertFalse(throttleSubmissionStore.contains(record.getKey()));
    }

    /**
     * Releasing removes the records that no longer throttle anyone and keeps recent failures and open locks.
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
        assertTrue(throttleSubmissionStore.release() >= 1);
        assertFalse(throttleSubmissionStore.contains(stale.getKey()));
        assertTrue(throttleSubmissionStore.contains(recent.getKey()));
        assertTrue(throttleSubmissionStore.contains(locked.getKey()));
    }

    /**
     * Refreshing the configuration rebuilds the store without dropping its collection, which the configuration asks
     * for at startup, so a lock survives the refresh. The refresh runs in a context of its own.
     */
    @Nested
    @NestedTestConfiguration(NestedTestConfiguration.EnclosingConfiguration.OVERRIDE)
    @SpringBootTest(classes = {
        CasMongoDbThrottlingAutoConfiguration.class,
        BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class
    }, properties = {
        "cas.authn.throttle.failure.range-seconds=3",
        "cas.authn.throttle.failure.threshold=3",
        "cas.authn.throttle.mongo.database-name=throttle",
        "cas.authn.throttle.mongo.collection=MongoDbCasThrottleRefreshRepository",
        "cas.authn.throttle.mongo.host=localhost",
        "cas.authn.throttle.mongo.port=27017",
        "cas.authn.throttle.mongo.drop-collection=true",
        "cas.authn.throttle.mongo.user-id=root",
        "cas.authn.throttle.mongo.password=secret",
        "cas.authn.throttle.mongo.authentication-database-name=admin"
    })
    @ExtendWith(CasTestExtension.class)
    class RefreshTests {
        @Autowired
        @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
        private ThrottledSubmissionsStore<ThrottledSubmission> throttleSubmissionStore;

        @Autowired
        @Qualifier("refreshScope")
        private RefreshScope refreshScope;

        @Autowired
        private ConfigurableApplicationContext applicationContext;

        @Test
        void verifyLocksSurviveRefresh() {
            val key = "refresh-" + UUID.randomUUID();
            val now = ZonedDateTime.now(ZoneOffset.UTC);
            throttleSubmissionStore.put(ThrottledSubmission.builder().id(key).key(key).value(now).expiration(now.plusMinutes(5)).build());
            refreshScope.refreshAll();
            val store = applicationContext.getBean(ThrottledSubmissionsStore.BEAN_NAME, ThrottledSubmissionsStore.class);
            assertNotSame(throttleSubmissionStore, store);
            assertTrue(store.contains(key));
            val definition = (AbstractBeanDefinition) applicationContext.getBeanFactory().getBeanDefinition("mongoDbThrottleTemplate");
            assertFalse(definition.isDefaultCandidate());
        }
    }

    /**
     * A lock is kept in MongoDb for its whole window, and removing the user's records unlocks the user.
     */
    @Nested
    @NestedTestConfiguration(NestedTestConfiguration.EnclosingConfiguration.OVERRIDE)
    @SpringBootTest(classes = {
        CasMongoDbThrottlingAutoConfiguration.class,
        BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class
    }, properties = {
        "cas.authn.throttle.failure.range-seconds=30",
        "cas.authn.throttle.failure.threshold=1",
        "cas.authn.throttle.failure.throttle-window-seconds=PT5M",
        "cas.authn.throttle.mongo.database-name=throttle",
        "cas.authn.throttle.mongo.collection=MongoDbCasThrottleLockRepository",
        "cas.authn.throttle.mongo.host=localhost",
        "cas.authn.throttle.mongo.port=27017",
        "cas.authn.throttle.mongo.drop-collection=true",
        "cas.authn.throttle.mongo.user-id=root",
        "cas.authn.throttle.mongo.password=secret",
        "cas.authn.throttle.mongo.authentication-database-name=admin"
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
            assertTrue(throttleSubmissionStore.isExpiringOnItsOwn());
        }

        @Test
        void verifyFailuresAndLocksDoNotUndoEachOther() throws Throwable {
            verifyStoreKeepsFailuresAndLocks(throttleSubmissionStore);
        }
    }
}
