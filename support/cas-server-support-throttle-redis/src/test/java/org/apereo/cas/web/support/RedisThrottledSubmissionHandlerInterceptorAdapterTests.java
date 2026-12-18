package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.config.CasRedisThrottlingAutoConfiguration;
import org.apereo.cas.redis.core.CasRedisTemplate;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.throttle.AbstractThrottledSubmissionsStore;
import org.apereo.cas.throttle.ConcurrentThrottledSubmissionsStore;
import org.apereo.cas.throttle.DefaultThrottledSubmissionHandlerInterceptorAdapter;
import org.apereo.cas.util.RandomUtils;
import org.apereo.cas.util.junit.EnabledIfListeningOnPort;
import lombok.Getter;
import lombok.val;
import org.apache.commons.lang3.Strings;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.NestedTestConfiguration;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is  {@link RedisThrottledSubmissionHandlerInterceptorAdapterTests}, for authentication throttling that keeps its
 * records in Redis through {@link RedisThrottledSubmissionsStore}.
 *
 * @author Timur Duehr
 * @since 6.0.0
 */
@Tag("Redis")
@ExtendWith(CasTestExtension.class)
@SpringBootTest(classes = {
    CasRedisThrottlingAutoConfiguration.class,
    BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class
},
    properties = {
        "cas.authn.throttle.core.username-parameter=username",
        "cas.authn.throttle.failure.range-seconds=3",
        "cas.authn.throttle.failure.threshold=3",
        "cas.authn.throttle.redis.host=localhost",
        "cas.authn.throttle.redis.port=6379"
    })
@Getter
@EnabledIfListeningOnPort(port = 6379)
class RedisThrottledSubmissionHandlerInterceptorAdapterTests extends BaseThrottledSubmissionHandlerInterceptorAdapterTests {

    @Autowired
    @Qualifier(ThrottledSubmissionHandlerInterceptor.BEAN_NAME)
    private ThrottledSubmissionHandlerInterceptor throttle;

    @Autowired
    @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
    private ThrottledSubmissionsStore<ThrottledSubmission> throttleSubmissionStore;

    @Autowired
    @Qualifier("throttleRedisTemplate")
    private CasRedisTemplate throttleRedisTemplate;

    @Test
    void verifyRecordsExpire() throws Throwable {
        assertInstanceOf(DefaultThrottledSubmissionHandlerInterceptorAdapter.class, throttle);
        assertInstanceOf(RedisThrottledSubmissionsStore.class, throttleSubmissionStore);
        val username = RandomUtils.randomAlphabetic(12);
        login(username, "badpassword", IP_ADDRESS);
        val record = throttleSubmissionStore.entries()
            .filter(entry -> Strings.CI.equals(entry.getUsername(), username))
            .filter(entry -> !AbstractThrottledSubmissionsStore.isAccountKey(entry))
            .findFirst()
            .orElseThrow();
        val ttl = throttleRedisTemplate.getExpire(RedisThrottledSubmissionsStore.KEY_PREFIX + record.getKey(), TimeUnit.MILLISECONDS);
        assertTrue(ttl > 0 && ttl <= Duration.ofSeconds(3).toMillis());
    }

    @Test
    void verifyUsernameIsCaseInsensitive() throws Throwable {
        val username = RandomUtils.randomAlphabetic(12);
        login(username.toUpperCase(Locale.ROOT), "badpassword", IP_ADDRESS);
        login(username.toLowerCase(Locale.ROOT), "badpassword", IP_ADDRESS);
        assertEquals(1, throttleSubmissionStore.entries().filter(entry -> Strings.CI.equals(entry.getUsername(), username))
            .filter(entry -> !AbstractThrottledSubmissionsStore.isAccountKey(entry)).count());
        throttleSubmissionStore.removeIf(entry -> Strings.CI.equals(entry.getUsername(), username));
        assertEquals(0, throttleSubmissionStore.entries().filter(entry -> Strings.CI.equals(entry.getUsername(), username)).count());
    }

    /**
     * A lock is kept in Redis for its whole window, and removing the user's records unlocks the user.
     */
    @Nested
    @NestedTestConfiguration(NestedTestConfiguration.EnclosingConfiguration.OVERRIDE)
    @SpringBootTest(classes = {
        CasRedisThrottlingAutoConfiguration.class,
        BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class
    }, properties = {
        "cas.authn.throttle.failure.range-seconds=30",
        "cas.authn.throttle.failure.threshold=1",
        "cas.authn.throttle.failure.throttle-window-seconds=PT5M",
        "cas.authn.throttle.redis.host=localhost",
        "cas.authn.throttle.redis.port=6379"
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

        @Autowired
        @Qualifier("throttleRedisTemplate")
        private CasRedisTemplate<String, String> throttleRedisTemplate;

        /**
         * A key that was locked is kept for as long as its locks are remembered after its lock, an hour by default once
         * locks grow, both when it is locked and when a failure lands while the lock is open, so that its next lock grows.
         */
        @Test
        void verifyLockHistoryOutlivesLock() {
            val key = "remembered-" + UUID.randomUUID();
            val lockUntil = ZonedDateTime.now(ZoneOffset.UTC).plusMinutes(5);
            val remembered = Duration.ofMinutes(5).plusHours(1).minusMinutes(1).toMillis();
            try {
                throttleSubmissionStore.recordFailure(ThrottledSubmission.builder().id(UUID.randomUUID().toString()).key(key).build());
                assertNotNull(throttleSubmissionStore.lock(ThrottledSubmission.builder().id(UUID.randomUUID().toString()).key(key).build(), lockUntil));
                assertTrue(throttleRedisTemplate.getExpire(RedisThrottledSubmissionsStore.KEY_PREFIX + key, TimeUnit.MILLISECONDS) > remembered);
                throttleSubmissionStore.recordFailure(ThrottledSubmission.builder().id(UUID.randomUUID().toString()).key(key).build());
                assertEquals(1, Objects.requireNonNull(throttleSubmissionStore.get(key)).getLocks());
                assertTrue(throttleRedisTemplate.getExpire(RedisThrottledSubmissionsStore.KEY_PREFIX + key, TimeUnit.MILLISECONDS) > remembered);
            } finally {
                throttleSubmissionStore.remove(key);
            }
        }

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

        /**
         * Listing reads every record, more of them than one batch of reads takes.
         */
        @Test
        void verifyEntriesReadInBatches() {
            val prefix = "listed-" + UUID.randomUUID() + ';';
            val keys = IntStream.range(0, 1_100).mapToObj(index -> prefix + index).toList();
            try {
                keys.forEach(key -> throttleSubmissionStore.put(ThrottledSubmission.builder()
                    .id(UUID.randomUUID().toString()).key(key).username(key).build()));
                val listed = throttleSubmissionStore.entries().filter(entry -> entry.getKey().startsWith(prefix)).toList();
                assertEquals(keys.size(), listed.size());
                assertTrue(listed.stream().allMatch(entry -> entry.getKey().equals(entry.getUsername())));
            } finally {
                keys.forEach(throttleSubmissionStore::remove);
            }
        }
    }

    /**
     * With the Redis throttle turned off, failed attempts are kept in memory rather than not at all.
     */
    @Nested
    @NestedTestConfiguration(NestedTestConfiguration.EnclosingConfiguration.OVERRIDE)
    @SpringBootTest(classes = {
        CasRedisThrottlingAutoConfiguration.class,
        BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class
    }, properties = {
        "cas.authn.throttle.redis.enabled=false",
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
}
