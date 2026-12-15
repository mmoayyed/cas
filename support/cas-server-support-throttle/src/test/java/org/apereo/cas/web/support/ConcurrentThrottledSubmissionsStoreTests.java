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

        val expiredSubmission = ThrottledSubmission
            .builder()
            .key(UUID.randomUUID().toString())
            .value(ZonedDateTime.now(Clock.systemUTC()).minusMinutes(10))
            .expiration(ZonedDateTime.now(Clock.systemUTC()).minusSeconds(2))
            .build();
        throttleSubmissionStore.put(expiredSubmission);
        throttleSubmissionStore.release(0.01);
        assertNull(throttleSubmissionStore.get(expiredSubmission.getKey()));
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
        val recent = ThrottledSubmission.builder().key(UUID.randomUUID().toString()).build();
        val old = ThrottledSubmission.builder()
            .key(UUID.randomUUID().toString())
            .value(ZonedDateTime.now(Clock.systemUTC()).minusMinutes(10))
            .build();
        val lockExpiredRecently = ThrottledSubmission.builder()
            .key(UUID.randomUUID().toString())
            .expiration(ZonedDateTime.now(Clock.systemUTC()).minusSeconds(1))
            .build();
        throttleSubmissionStore.put(recent);
        throttleSubmissionStore.put(old);
        throttleSubmissionStore.put(lockExpiredRecently);
        throttleSubmissionStore.release(0.01);
        assertNotNull(throttleSubmissionStore.get(recent.getKey()));
        assertNull(throttleSubmissionStore.get(old.getKey()));
        assertNotNull(throttleSubmissionStore.get(lockExpiredRecently.getKey()));
        assertTrue(throttleSubmissionStore.exceedsThreshold(recent.getKey(), 0.01));

        throttleSubmissionStore.release(-1);
        assertNull(throttleSubmissionStore.get(recent.getKey()));
        assertNull(throttleSubmissionStore.get(lockExpiredRecently.getKey()));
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
}
