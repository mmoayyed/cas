package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.throttle.ConcurrentThrottledSubmissionsStore;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import static org.awaitility.Awaitility.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link ConcurrentThrottledSubmissionsStoreTests}.
 *
 * @author Misagh Moayyed
 * @since 6.5.0
 */
@Tag("AuthenticationThrottling")
@ExtendWith(CasTestExtension.class)
@SpringBootTest(classes = BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class)
@EnableConfigurationProperties(CasConfigurationProperties.class)
class ConcurrentThrottledSubmissionsStoreTests {
    @Autowired
    @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
    private ThrottledSubmissionsStore<ThrottledSubmission> throttleSubmissionStore;

    @Autowired
    private CasConfigurationProperties casProperties;

    @Test
    void verifyOperation() {
        val key = UUID.randomUUID().toString();
        throttleSubmissionStore.put(ThrottledSubmission.builder().key(key)
            .expiration(ZonedDateTime.now(Clock.systemUTC()).plusMinutes(1)).build());
        assertNotNull(throttleSubmissionStore.get(key));
        assertEquals(1, throttleSubmissionStore.entries().filter(entry -> entry.getKey().equals(key)).count());
        throttleSubmissionStore.removeIf(entry -> entry.getKey().equals(key));
        throttleSubmissionStore.remove(key);
        assertEquals(0, throttleSubmissionStore.entries().filter(entry -> entry.getKey().equals(key)).count());
    }

    /**
     * Submissions expire on their own once they can no longer throttle anyone, without the scheduled cleanup: a failure
     * at the end of the failure range, a lock at the end of its window, whichever comes later.
     */
    @Test
    void verifySubmissionsExpireWithoutCleanup() {
        val properties = new CasConfigurationProperties();
        properties.getAuthn().getThrottle().getFailure().setThreshold(1).setRangeSeconds(1);
        val store = new ConcurrentThrottledSubmissionsStore(properties);
        val failure = ThrottledSubmission.builder().key(UUID.randomUUID().toString()).build();
        val lock = ThrottledSubmission.builder().key(UUID.randomUUID().toString())
            .expiration(ZonedDateTime.now(ZoneOffset.UTC).plusSeconds(4)).build();
        store.put(failure);
        store.put(lock);
        assertNotNull(store.get(failure.getKey()));
        await().atMost(Duration.ofSeconds(10)).until(() -> store.get(failure.getKey()) == null);
        assertNotNull(store.get(lock.getKey()));
        await().atMost(Duration.ofSeconds(10)).until(() -> store.get(lock.getKey()) == null);
        assertEquals(0, store.entries().count());
    }

    @Test
    void verifyFailuresAndLocksDoNotUndoEachOther() throws Throwable {
        BaseThrottledSubmissionHandlerInterceptorAdapterTests.verifyStoreKeepsFailuresAndLocks(new ConcurrentThrottledSubmissionsStore(casProperties));
    }

    @Test
    void verifyExpiredSubmissions() {
        val submission = ThrottledSubmission
            .builder()
            .key(UUID.randomUUID().toString())
            .expiration(ZonedDateTime.now(Clock.systemUTC()).plusSeconds(2))
            .build();
        throttleSubmissionStore.put(submission);
        throttleSubmissionStore.release(0.5);
        assertNotNull(throttleSubmissionStore.get(submission.getKey()));

        val store = newStoreWithRangeOfTenMinutes();
        val expiredSubmission = ThrottledSubmission
            .builder()
            .key(UUID.randomUUID().toString())
            .value(ZonedDateTime.now(Clock.systemUTC()).minusMinutes(5))
            .expiration(ZonedDateTime.now(Clock.systemUTC()).minusSeconds(2))
            .build();
        store.put(expiredSubmission);
        assertNotNull(store.get(expiredSubmission.getKey()));
        store.release(0.01);
        assertNull(store.get(expiredSubmission.getKey()));
    }

    /**
     * A failure recorded by a node whose clock runs ahead still throttles, instead of yielding a negative rate.
     */
    @Test
    void verifySubmissionFromClockAhead() {
        val ahead = ThrottledSubmission.builder()
            .key(UUID.randomUUID().toString())
            .value(ZonedDateTime.now(Clock.systemUTC()).plusMinutes(1))
            .build();
        throttleSubmissionStore.put(ahead);
        assertTrue(throttleSubmissionStore.exceedsThreshold(ahead.getKey(), 0.5));
    }

    /**
     * A failure without a lock window must outlive a release for as long as it still throttles the next attempt:
     * one recorded a moment ago against a rate of one failure every 100 seconds is kept, one recorded ten minutes
     * ago is removed, and nothing outside a lock window survives a threshold rate that is not positive.
     */
    @Test
    void verifyReleaseKeepsFailuresThatStillThrottle() {
        val store = newStoreWithRangeOfTenMinutes();
        val recent = ThrottledSubmission.builder().key(UUID.randomUUID().toString()).build();
        val old = ThrottledSubmission.builder()
            .key(UUID.randomUUID().toString())
            .value(ZonedDateTime.now(Clock.systemUTC()).minusMinutes(5))
            .build();
        val lockExpiredRecently = ThrottledSubmission.builder()
            .key(UUID.randomUUID().toString())
            .expiration(ZonedDateTime.now(Clock.systemUTC()).minusSeconds(1))
            .build();
        store.put(recent);
        store.put(old);
        store.put(lockExpiredRecently);
        assertNotNull(store.get(old.getKey()));
        store.release(0.01);
        assertNotNull(store.get(recent.getKey()));
        assertNull(store.get(old.getKey()));
        assertNotNull(store.get(lockExpiredRecently.getKey()));
        assertTrue(store.exceedsThreshold(recent.getKey(), 0.01));

        store.release(-1);
        assertNull(store.get(recent.getKey()));
        assertNull(store.get(lockExpiredRecently.getKey()));
    }

    @Test
    void verifyExpirationWindowDuringRelease() {
        val submission = ThrottledSubmission
            .builder()
            .key(UUID.randomUUID().toString())
            .expiration(ZonedDateTime.now(Clock.systemUTC()).plusSeconds(25))
            .build();
        throttleSubmissionStore.put(submission);
        throttleSubmissionStore.release(0.5);
        assertNotNull(throttleSubmissionStore.get(submission.getKey()));
    }

    /**
     * A store of its own whose records stay for ten minutes after their last failure, so that release, rather than
     * expiry, is what removes the records a test dates minutes back.
     *
     * @return the store
     */
    private static ThrottledSubmissionsStore<ThrottledSubmission> newStoreWithRangeOfTenMinutes() {
        val properties = new CasConfigurationProperties();
        properties.getAuthn().getThrottle().getFailure().setThreshold(1).setRangeSeconds(600);
        return new ConcurrentThrottledSubmissionsStore(properties);
    }
}
