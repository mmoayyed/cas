package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.throttle.AbstractThrottledSubmissionsStore;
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
        throttleSubmissionStore.release();
        assertNotNull(throttleSubmissionStore.get(submission.getKey()));
    }

    /**
     * A failure recorded by a node whose clock runs ahead still throttles, its window counted from its own time.
     */
    @Test
    void verifySubmissionFromClockAhead() {
        val store = newStoreWithRangeOfTenMinutes();
        val ahead = ThrottledSubmission.builder()
            .key(UUID.randomUUID().toString())
            .value(ZonedDateTime.now(Clock.systemUTC()).plusMinutes(1))
            .failures(1)
            .build();
        store.put(ahead);
        assertTrue(store.exceedsThreshold(ahead.getKey()));
    }

    /**
     * Failures throttle once their window counts as many as the threshold, and only while the window is open; a
     * release keeps every record whose window or lock is still open, whether or not it throttles, since a later failure
     * in the window counts with it.
     */
    @Test
    void verifyReleaseKeepsFailuresWithinTheirWindow() {
        val store = newStoreWithRangeOfTenMinutes();
        val recent = ThrottledSubmission.builder().key(UUID.randomUUID().toString()).failures(1).build();
        val belowThreshold = ThrottledSubmission.builder().key(UUID.randomUUID().toString()).build();
        val old = ThrottledSubmission.builder()
            .key(UUID.randomUUID().toString())
            .value(ZonedDateTime.now(Clock.systemUTC()).minusMinutes(5))
            .failures(1)
            .build();
        val lockExpiredRecently = ThrottledSubmission.builder()
            .key(UUID.randomUUID().toString())
            .expiration(ZonedDateTime.now(Clock.systemUTC()).minusSeconds(1))
            .build();
        List.of(recent, belowThreshold, old, lockExpiredRecently).forEach(store::put);
        store.release();
        assertTrue(store.exceedsThreshold(recent.getKey()));
        assertFalse(store.exceedsThreshold(belowThreshold.getKey()));
        assertTrue(store.exceedsThreshold(old.getKey()));
        assertNotNull(store.get(lockExpiredRecently.getKey()));
        assertFalse(store.exceedsThreshold(lockExpiredRecently.getKey()));
    }

    /**
     * A key that was locked is remembered after its lock has closed and its failures no longer throttle, for as long as
     * the maximum lock window when locks grow, so that its next lock grows; without growing locks it is not.
     */
    @Test
    void verifyLockHistoryIsRemembered() {
        val properties = new CasConfigurationProperties();
        properties.getAuthn().getThrottle().getFailure().setThreshold(1).setRangeSeconds(1).setThrottleWindowSeconds("PT2S");
        val growing = new ConcurrentThrottledSubmissionsStore(properties);
        val fixed = new ConcurrentThrottledSubmissionsStore(fixedLockProperties());
        val now = ZonedDateTime.now(ZoneOffset.UTC);
        val locked = ThrottledSubmission.builder().key(UUID.randomUUID().toString()).value(now.minusMinutes(5))
            .expiration(now.minusSeconds(5)).locks(2).failures(1).build();
        growing.put(locked);
        fixed.put(locked);
        growing.release();
        fixed.release();
        assertEquals(2, Objects.requireNonNull(growing.get(locked.getKey())).getLocks());
        assertNull(fixed.get(locked.getKey()));
        growing.recordFailure(locked.withId(UUID.randomUUID().toString()).withValue(now).withExpiration(null).withLocks(0));
        assertEquals(2, Objects.requireNonNull(growing.get(locked.getKey())).getLocks());

        assertEquals(Duration.ofSeconds(2), AbstractThrottledSubmissionsStore.getLockWindow(properties, 0));
        assertEquals(Duration.ofSeconds(8), AbstractThrottledSubmissionsStore.getLockWindow(properties, 2));
        assertEquals(Duration.ofHours(1), AbstractThrottledSubmissionsStore.getLockWindow(properties, 40));
        assertEquals(Duration.ofSeconds(2), AbstractThrottledSubmissionsStore.getLockWindow(fixedLockProperties(), 5));
    }

    @Test
    void verifyExpirationWindowDuringRelease() {
        val submission = ThrottledSubmission
            .builder()
            .key(UUID.randomUUID().toString())
            .expiration(ZonedDateTime.now(Clock.systemUTC()).plusSeconds(25))
            .build();
        throttleSubmissionStore.put(submission);
        throttleSubmissionStore.release();
        assertNotNull(throttleSubmissionStore.get(submission.getKey()));
    }

    /**
     * Properties with a two second lock window that does not grow.
     *
     * @return the properties
     */
    private static CasConfigurationProperties fixedLockProperties() {
        val properties = new CasConfigurationProperties();
        properties.getAuthn().getThrottle().getFailure().setThreshold(1).setRangeSeconds(1)
            .setThrottleWindowSeconds("PT2S").setThrottleWindowMultiplier(1);
        return properties;
    }

    /**
     * A store of its own whose records stay for ten minutes after their last failure, with a threshold of one failure in
     * that time, so that records a test dates minutes back are still kept.
     *
     * @return the store
     */
    private static ThrottledSubmissionsStore<ThrottledSubmission> newStoreWithRangeOfTenMinutes() {
        val properties = new CasConfigurationProperties();
        properties.getAuthn().getThrottle().getFailure().setThreshold(1).setRangeSeconds(600);
        return new ConcurrentThrottledSubmissionsStore(properties);
    }
}
