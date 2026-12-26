package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.authentication.AcceptUsersAuthenticationHandler;
import org.apereo.cas.authentication.AuthenticationEventExecutionPlanConfigurer;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.throttle.ThrottledRequestFilter;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.RandomUtils;
import lombok.Getter;
import lombok.val;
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
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.test.context.TestPropertySource;
import static org.awaitility.Awaitility.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link ThrottledSubmissionHandlerInterceptor}.
 *
 * @author Misagh Moayyed
 * @since 6.6.0
 */
@EnableScheduling
@SpringBootTest(classes = {
    InMemoryThrottledSubmissionThrottledWindowTests.AuthenticationTestConfiguration.class,
    BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class
},
    properties = {
        "cas.authn.throttle.failure.range-seconds=5",
        "cas.authn.throttle.failure.threshold=1",
        "cas.authn.throttle.failure.throttle-window-seconds=PT2S"
    }
)
@Getter
@Tag("AuthenticationThrottling")
@ExtendWith(CasTestExtension.class)
class InMemoryThrottledSubmissionThrottledWindowTests
    extends BaseThrottledSubmissionHandlerInterceptorAdapterTests {

    @Autowired
    @Qualifier(ThrottledSubmissionHandlerInterceptor.BEAN_NAME)
    private ThrottledSubmissionHandlerInterceptor throttle;

    @Autowired
    @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
    private ThrottledSubmissionsStore<ThrottledSubmission> throttledSubmissionsStore;

    @Override
    @Test
    void verifyThrottle() throws Throwable {
        var success = login("casuser", "Mellon", IP_ADDRESS);
        assertEquals(HttpStatus.SC_OK, success.getStatus());

        var result = login("casuser", "bad", IP_ADDRESS);
        assertEquals(HttpStatus.SC_UNAUTHORIZED, result.getStatus());

        result = login("casuser", "bad", IP_ADDRESS);
        assertEquals(HttpStatus.SC_TOO_MANY_REQUESTS, result.getStatus());
        assertRetryAfterCoversFailureRange(result);

        result = login("casuser", "Mellon", IP_ADDRESS);
        assertEquals(HttpStatus.SC_TOO_MANY_REQUESTS, result.getStatus());
        assertRetryAfterCoversFailureRange(result);

        await().atMost(Duration.ofSeconds(30))
            .untilAsserted(() -> assertEquals(HttpStatus.SC_OK, login("casuser", "Mellon", IP_ADDRESS).getStatus()));
    }

    /**
     * Locks grow here, doubling the two second lock window with every earlier lock. A lock that closed while the window
     * of its failures is still open, with no failure recorded after it, is not renewed: the client is told to wait until
     * that window closes, within four seconds, rather than for the sixteen seconds a fourth lock would last, and the
     * stored lock and its count are left as they were.
     *
     * @throws Throwable the throwable
     */
    @Test
    void verifyClosedLockIsNotRenewedWhenLocksGrow() throws Throwable {
        verifyClosedLockIsNotRenewed(throttledSubmissionsStore, Duration.ofSeconds(1), 4);
    }

    /**
     * Lock a user whose last lock has closed while the window of its failures is still open, then try again and check
     * that the closed lock is left as it was and that the client waits only for the window of its failures.
     *
     * @param store       the throttle store
     * @param windowAge   how long ago the window of failures opened
     * @param longestWait the longest wait the window of failures leaves, in seconds
     * @throws Throwable the throwable
     */
    void verifyClosedLockIsNotRenewed(final ThrottledSubmissionsStore<ThrottledSubmission> store, final Duration windowAge,
                                      final long longestWait)
            throws Throwable {
        val username = "closed-" + UUID.randomUUID();
        val address = "10.%s.%s.%s".formatted(RandomUtils.nextInt(1, 250), RandomUtils.nextInt(1, 250), RandomUtils.nextInt(1, 250));
        val key = address + ';' + ThrottledRequestFilter.foldUsername(username);
        val windowStart = ZonedDateTime.now(ZoneOffset.UTC).minus(windowAge);
        val closedAt = ZonedDateTime.now(ZoneOffset.UTC).minusNanos(TimeUnit.MILLISECONDS.toNanos(100));
        store.put(ThrottledSubmission.builder()
            .id(UUID.randomUUID().toString())
            .key(key)
            .username(username)
            .clientIpAddress(address)
            .failures(1)
            .firstFailure(windowStart)
            .value(windowStart)
            .locks(3)
            .expiration(closedAt)
            .build());
        val result = login(username, "bad", address);
        assertEquals(HttpStatus.SC_TOO_MANY_REQUESTS, result.getStatus());
        val retryAfter = Long.parseLong(Objects.requireNonNull(result.getHeader(HttpHeaders.RETRY_AFTER)));
        assertTrue(retryAfter >= 1 && retryAfter <= longestWait, () -> "Retry-After is " + retryAfter);
        val stored = Objects.requireNonNull(store.get(key));
        assertEquals(closedAt.toInstant(), stored.getExpiration().toInstant());
        assertEquals(3, stored.getLocks());
        assertEquals(1, stored.getFailures());
    }

    /**
     * A locked client is told to wait until its last failure falls out of the five second failure range, which throttles
     * it beyond the two second lock window, rather than until the lock window closes.
     *
     * @param response the throttled response
     */
    private static void assertRetryAfterCoversFailureRange(final MockHttpServletResponse response) {
        val retryAfter = Long.parseLong(Objects.requireNonNull(response.getHeader(HttpHeaders.RETRY_AFTER)));
        assertTrue(retryAfter >= 3 && retryAfter <= 5, () -> "Retry-After is " + retryAfter);
    }

    /**
     * Locks do not grow here: the five second lock window stays as it is. A lock that closed while the ten second window
     * of its failures is still open, with no failure recorded after it, is not renewed for another five seconds: the
     * client is told to wait until that window closes, within two seconds, and the stored lock is left as it was.
     */
    @Nested
    @TestPropertySource(properties = {
        "cas.authn.throttle.failure.range-seconds=10",
        "cas.authn.throttle.failure.throttle-window-seconds=PT5S",
        "cas.authn.throttle.failure.throttle-window-multiplier=1"
    })
    class WithoutGrowingLocks {
        @Autowired
        @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
        private ThrottledSubmissionsStore<ThrottledSubmission> store;

        @Test
        void verifyClosedLockIsNotRenewed() throws Throwable {
            InMemoryThrottledSubmissionThrottledWindowTests.this.verifyClosedLockIsNotRenewed(store, Duration.ofSeconds(8), 2);
        }
    }

    @TestConfiguration(value = "AuthenticationTestConfiguration", proxyBeanMethods = false)
    static class AuthenticationTestConfiguration {
        @Bean
        public AuthenticationEventExecutionPlanConfigurer surrogateAuthenticationEventExecutionPlanConfigurer() {
            return plan -> plan.registerAuthenticationHandler(new AcceptUsersAuthenticationHandler(CollectionUtils.wrap("casuser", "Mellon")));
        }
    }
}
