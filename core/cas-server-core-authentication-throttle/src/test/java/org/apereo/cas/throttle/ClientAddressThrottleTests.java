package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.util.RandomUtils;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import lombok.val;
import org.apereo.inspektr.common.spi.PrincipalResolver;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link ClientAddressThrottleTests}.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Tag("AuthenticationThrottling")
class ClientAddressThrottleTests {
    private static final String PREFIX = "admin;";

    private static CasConfigurationProperties newProperties(final int threshold, final int factor) {
        val properties = new CasConfigurationProperties();
        properties.getAuthn().getThrottle().getFailure().setThreshold(threshold).setRangeSeconds(60).setAddressConcurrencyFactor(factor);
        return properties;
    }

    private static ClientAddressThrottle newThrottle(final CasConfigurationProperties properties,
                                                     final ThrottledSubmissionsStore<ThrottledSubmission> store,
                                                     final MeterRegistry meterRegistry) {
        return new ClientAddressThrottle(properties,
            new StaticListableBeanFactory(Map.of("store", store)).getBeanProvider(ThrottledSubmissionsStore.class), PREFIX,
            new StaticListableBeanFactory(Map.of("registry", meterRegistry)).getBeanProvider(MeterRegistry.class));
    }

    private static MockHttpServletRequest newRequest(final String address) {
        val request = new MockHttpServletRequest("GET", "/cas/actuator/env");
        request.setRemoteAddr(address);
        return request;
    }

    private static String newAddress() {
        return "10.%s.%s.%s".formatted(RandomUtils.nextInt(1, 250), RandomUtils.nextInt(1, 250), RandomUtils.nextInt(1, 250));
    }

    private static ThrottledSubmission throttling(final String address, final int failures, final Instant windowStart) {
        val start = ZonedDateTime.ofInstant(windowStart, ZoneOffset.UTC);
        return ThrottledSubmission.builder()
            .id(UUID.randomUUID().toString())
            .key(PREFIX + address)
            .clientIpAddress(address)
            .failures(failures)
            .firstFailure(start)
            .value(start)
            .build();
    }

    private static long retryAfter(final Optional<Duration> wait) {
        return wait.orElseThrow().toSeconds();
    }

    private static void authenticate(final ClientAddressThrottle throttle, final String address) {
        val request = newRequest(address);
        assertTrue(throttle.reserve(request).isEmpty());
        throttle.giveBack(request, true);
    }

    /**
     * Guesses sent at the same time are counted before their credentials are checked: however many arrive together, no
     * more of them get past than the threshold allows when the concurrency factor is one, and the others are refused
     * with a wait. Once the guesses that got past fail, the address is throttled for its failures and locked.
     *
     * @throws Exception the exception
     */
    @Test
    void verifyParallelFailedAttemptsAreCountedUpFront() throws Exception {
        val properties = newProperties(3, 1);
        val store = new ConcurrentThrottledSubmissionsStore(properties);
        val meterRegistry = new SimpleMeterRegistry();
        val throttle = newThrottle(properties, store, meterRegistry);
        val address = newAddress();
        val attempts = 24;
        val previous = ClientInfoHolder.getClientInfo();
        ClientInfoHolder.clear();
        try (val executor = Executors.newFixedThreadPool(8)) {
            val ready = new CountDownLatch(1);
            val reserved = new CountDownLatch(attempts);
            val tasks = IntStream.range(0, attempts).mapToObj(_ -> (Callable<Boolean>) () -> {
                ClientInfoHolder.clear();
                ready.await();
                val request = newRequest(address);
                val wait = throttle.reserve(request);
                reserved.countDown();
                if (wait.isPresent()) {
                    assertTrue(wait.get().toSeconds() >= 1);
                    return false;
                }
                assertTrue(reserved.await(30, TimeUnit.SECONDS));
                throttle.recordFailure(request, "guess");
                return true;
            }).toList();
            val futures = tasks.stream().map(executor::submit).toList();
            ready.countDown();
            var passed = 0;
            for (val future : futures) {
                passed += future.get() ? 1 : 0;
            }
            assertEquals(3, passed);
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
        val record = Objects.requireNonNull(store.get(PREFIX + address));
        assertEquals(3, record.getFailures());
        assertEquals(0, record.getPending());
        assertTrue(meterRegistry.counter(AuthenticationThrottlingMetrics.REFUSED, "cause", "in_progress").count() >= 1);
        assertEquals(3, meterRegistry.counter(AuthenticationThrottlingMetrics.FAILURES, "kind", "admin").count());
        val wait = throttle.reserve(newRequest(address));
        assertTrue(retryAfter(wait) >= 59 && retryAfter(wait) <= 60, () -> "Retry-After is " + wait);
        assertEquals(1, meterRegistry.counter(AuthenticationThrottlingMetrics.LOCKS).count());
        assertNotNull(Objects.requireNonNull(store.get(PREFIX + address)).getExpiration());
    }

    /**
     * Everyone behind a client address shares its key, so once an attempt of the address authenticated, attempts in
     * progress are held back only at the threshold times the address concurrency factor, and a refused attempt is told
     * to wait a second when only attempts in progress hold it back.
     */
    @Test
    void verifyAttemptsInProgressAreCappedByConcurrencyFactor() {
        val properties = newProperties(2, 5);
        val store = new ConcurrentThrottledSubmissionsStore(properties);
        val meterRegistry = new SimpleMeterRegistry();
        val throttle = newThrottle(properties, store, meterRegistry);
        val address = newAddress();
        authenticate(throttle, address);
        IntStream.range(0, 10).forEach(_ -> assertTrue(throttle.reserve(newRequest(address)).isEmpty()));
        assertEquals(1, retryAfter(throttle.reserve(newRequest(address))));
        assertEquals(10, Objects.requireNonNull(store.get(PREFIX + address)).getPending());
        assertNull(Objects.requireNonNull(store.get(PREFIX + address)).getExpiration());
        assertEquals(1, meterRegistry.counter(AuthenticationThrottlingMetrics.REFUSED, "cause", "in_progress").count());
    }

    /**
     * The concurrency factor holds only while the open window counts no failure: attempts with valid credentials, which
     * never fail, may run as many at once as the threshold times the factor, but once one attempt has failed, a burst sent
     * before any of it settles gets no more attempts through than the threshold leaves, so that one address cannot test
     * the threshold times the factor guesses in a window.
     */
    @Test
    void verifyConcurrencyFactorEndsWithFirstFailure() {
        val properties = newProperties(3, 5);
        val store = new ConcurrentThrottledSubmissionsStore(properties);
        val throttle = newThrottle(properties, store, new SimpleMeterRegistry());
        val address = newAddress();
        authenticate(throttle, address);
        val successful = IntStream.range(0, 15).mapToObj(_ -> newRequest(address)).toList();
        successful.forEach(request -> assertTrue(throttle.reserve(request).isEmpty()));
        assertEquals(1, retryAfter(throttle.reserve(newRequest(address))));
        successful.forEach(throttle::giveBack);
        assertNull(store.get(PREFIX + address));

        val failing = newRequest(address);
        assertTrue(throttle.reserve(failing).isEmpty());
        throttle.recordFailure(failing, "guess");
        val burst = IntStream.range(0, 15).mapToObj(_ -> throttle.reserve(newRequest(address))).toList();
        assertEquals(2, burst.stream().filter(Optional::isEmpty).count());
        val record = Objects.requireNonNull(store.get(PREFIX + address));
        assertEquals(1, record.getFailures());
        assertEquals(2, record.getPending());
    }

    /**
     * An address earns the concurrency factor only by showing valid credentials: the first burst of a window from an
     * address that has not authenticated gets no more attempts through than the threshold, before any of them fails, and
     * so does a burst after attempts that gave their count back without authenticating. Once an attempt authenticated,
     * attempts of valid credentials may run the threshold times the factor at once; a failure takes that back, even after
     * the window of its failures is gone, until an attempt authenticates again. A request that counted no attempt, as
     * while throttling is off, does not earn it whatever the caller tells, and the factor is earned for one address only.
     */
    @Test
    void verifyFirstBurstIsCappedAtThresholdUntilAuthenticated() {
        val properties = newProperties(3, 5);
        val store = new ConcurrentThrottledSubmissionsStore(properties);
        val throttle = newThrottle(properties, store, new SimpleMeterRegistry());
        val address = newAddress();
        val burst = IntStream.range(0, 15).mapToObj(_ -> newRequest(address)).toList();
        val admitted = burst.stream().filter(request -> throttle.reserve(request).isEmpty()).toList();
        assertEquals(3, admitted.size());
        admitted.forEach(throttle::giveBack);
        assertNull(store.get(PREFIX + address));
        val again = IntStream.range(0, 15).mapToObj(_ -> newRequest(address)).filter(request -> throttle.reserve(request).isEmpty()).toList();
        assertEquals(3, again.size());
        again.forEach(request -> throttle.giveBack(request, false));
        assertEquals(3, IntStream.range(0, 15).filter(_ -> throttle.reserve(newRequest(address)).isEmpty()).count());
        store.remove(PREFIX + address);

        authenticate(throttle, address);
        val parallel = IntStream.range(0, 15).mapToObj(_ -> newRequest(address)).toList();
        parallel.forEach(request -> assertTrue(throttle.reserve(request).isEmpty()));
        assertEquals(1, retryAfter(throttle.reserve(newRequest(address))));
        parallel.forEach(request -> throttle.giveBack(request, true));
        assertNull(store.get(PREFIX + address));

        val other = newAddress();
        assertEquals(3, IntStream.range(0, 15).filter(_ -> throttle.reserve(newRequest(other)).isEmpty()).count());

        val failing = newRequest(address);
        assertTrue(throttle.reserve(failing).isEmpty());
        throttle.recordFailure(failing, "guess");
        store.remove(PREFIX + address);
        assertEquals(3, IntStream.range(0, 15).filter(_ -> throttle.reserve(newRequest(address)).isEmpty()).count());

        val unthrottled = new CasConfigurationProperties();
        val off = newThrottle(unthrottled, store, new SimpleMeterRegistry());
        val unproven = newAddress();
        val request = newRequest(unproven);
        assertTrue(off.reserve(request).isEmpty());
        off.giveBack(request, true);
        unthrottled.getAuthn().getThrottle().getFailure().setThreshold(3).setRangeSeconds(60).setAddressConcurrencyFactor(5);
        assertEquals(3, IntStream.range(0, 15).filter(_ -> off.reserve(newRequest(unproven)).isEmpty()).count());
    }

    /**
     * An attempt that does not fail gives its count back, once: the next attempt goes ahead, and a record left counting
     * nothing is removed. A request that counted nothing gives nothing back, and nothing is counted while throttling is
     * off.
     */
    @Test
    void verifyReservedAttemptsAreGivenBackOnSuccess() {
        val properties = newProperties(3, 1);
        val store = new ConcurrentThrottledSubmissionsStore(properties);
        val throttle = newThrottle(properties, store, new SimpleMeterRegistry());
        val address = newAddress();
        val requests = IntStream.range(0, 3).mapToObj(_ -> newRequest(address)).toList();
        requests.forEach(request -> assertTrue(throttle.reserve(request).isEmpty()));
        assertTrue(throttle.reserve(newRequest(address)).isPresent());
        throttle.giveBack(requests.getFirst());
        throttle.giveBack(requests.getFirst());
        assertEquals(2, Objects.requireNonNull(store.get(PREFIX + address)).getPending());
        throttle.giveBack(newRequest(address));
        assertEquals(2, Objects.requireNonNull(store.get(PREFIX + address)).getPending());
        val next = newRequest(address);
        assertTrue(throttle.reserve(next).isEmpty());
        throttle.giveBack(next);
        requests.forEach(throttle::giveBack);
        assertNull(store.get(PREFIX + address));

        val unthrottled = new CasConfigurationProperties();
        val off = newThrottle(unthrottled, store, new SimpleMeterRegistry());
        val untouched = newAddress();
        assertTrue(off.reserve(newRequest(untouched)).isEmpty());
        off.recordFailure(newRequest(untouched), "casuser");
        assertNull(store.get(PREFIX + untouched));
    }

    /**
     * The wait is told in whole seconds, rounded up, and at least one: a window of failures that closes in two seconds
     * and a bit asks for three seconds.
     */
    @Test
    void verifyRetryAfterIsRoundedUp() {
        val properties = newProperties(2, 1);
        val store = new ConcurrentThrottledSubmissionsStore(properties);
        val throttle = newThrottle(properties, store, new SimpleMeterRegistry());
        val address = newAddress();
        store.put(throttling(address, 2, Instant.now(Clock.systemUTC()).minusSeconds(60).plusMillis(2700)));
        assertEquals(3, retryAfter(throttle.reserve(newRequest(address))));
        val later = newAddress();
        store.put(throttling(later, 2, Instant.now(Clock.systemUTC()).minusSeconds(50).plusMillis(700)));
        assertEquals(11, retryAfter(throttle.reserve(newRequest(later))));
    }

    /**
     * Without a lock window, the address is still locked once when its failures turn into a throttle, so that the lock
     * is counted, and its record is written once rather than on every refused request: the closed lock is not renewed,
     * and the failures keep the address waiting until their window closes.
     */
    @Test
    void verifyZeroLockWindowLocksOnce() {
        val properties = newProperties(2, 1);
        val store = spy(new ConcurrentThrottledSubmissionsStore(properties));
        val meterRegistry = new SimpleMeterRegistry();
        val throttle = newThrottle(properties, store, meterRegistry);
        val address = newAddress();
        store.put(throttling(address, 2, Instant.now(Clock.systemUTC()).minusSeconds(10)));
        for (var attempt = 0; attempt < 4; attempt++) {
            val wait = retryAfter(throttle.reserve(newRequest(address)));
            assertTrue(wait >= 49 && wait <= 50, () -> "Retry-After is " + wait);
        }
        verify(store, times(1)).lock(any(), any());
        assertEquals(1, meterRegistry.counter(AuthenticationThrottlingMetrics.LOCKS).count());
        assertEquals(1, Objects.requireNonNull(store.get(PREFIX + address)).getLocks());
        assertEquals(4, meterRegistry.counter(AuthenticationThrottlingMetrics.REFUSED, "cause", "failures").count()
            + meterRegistry.counter(AuthenticationThrottlingMetrics.REFUSED, "cause", "locked").count());
    }

    /**
     * A lock grows with every earlier lock of the address, and the address is told to wait as long; once that lock has
     * closed while its window of failures is still open, with no failure recorded after it, it is not renewed, so the
     * address waits only for the window of its failures, not for another, longer lock.
     */
    @Test
    void verifyLockGrowsAndClosedLockIsNotRenewed() {
        val properties = newProperties(2, 1);
        properties.getAuthn().getThrottle().getFailure().setThrottleWindowSeconds("PT10S");
        val store = new ConcurrentThrottledSubmissionsStore(properties);
        val throttle = newThrottle(properties, store, new SimpleMeterRegistry());
        val address = newAddress();
        store.put(throttling(address, 2, Instant.now(Clock.systemUTC()).minusSeconds(55)).withLocks(2));
        val grown = retryAfter(throttle.reserve(newRequest(address)));
        assertTrue(grown >= 39 && grown <= 41, () -> "Retry-After is " + grown);
        val locked = Objects.requireNonNull(store.get(PREFIX + address));
        assertEquals(3, locked.getLocks());
        val lockWindow = Duration.between(ZonedDateTime.now(ZoneOffset.UTC), locked.getExpiration()).toSeconds();
        assertTrue(lockWindow >= 39 && lockWindow <= 40, () -> "Lock window is " + lockWindow);

        val closed = newAddress();
        val closedAt = ZonedDateTime.now(ZoneOffset.UTC).minusSeconds(1);
        store.put(throttling(closed, 2, Instant.now(Clock.systemUTC()).minusSeconds(10)).withLocks(3).withExpiration(closedAt));
        val wait = retryAfter(throttle.reserve(newRequest(closed)));
        assertTrue(wait >= 49 && wait <= 50, () -> "Retry-After is " + wait);
        val kept = Objects.requireNonNull(store.get(PREFIX + closed));
        assertEquals(closedAt.toInstant(), kept.getExpiration().toInstant());
        assertEquals(3, kept.getLocks());
    }

    /**
     * The username a failed attempt named is shown with the record of the address, but is not its username: finding or
     * unlocking that user leaves the record of the address in place. An unknown user is not shown.
     */
    @Test
    void verifyAttemptedUsernameIsShownOnly() {
        val properties = newProperties(3, 1);
        val store = new ConcurrentThrottledSubmissionsStore(properties);
        val throttle = newThrottle(properties, store, new SimpleMeterRegistry());
        val address = newAddress();
        val request = newRequest(address);
        assertTrue(throttle.reserve(request).isEmpty());
        throttle.recordFailure(request, " casuser ");
        val record = Objects.requireNonNull(store.get(PREFIX + address));
        assertNull(record.getUsername());
        assertNull(record.getUsernameKey());
        assertEquals("casuser", record.getAttemptedUsername());
        assertEquals(1, record.getFailures());
        assertEquals(0, record.getPending());
        assertTrue(store.find(ThrottledRequestFilter.usernameKey("casuser"), null).findAny().isEmpty());
        assertEquals(0, store.removeAll(ThrottledRequestFilter.usernameKey("casuser"), null));
        assertNotNull(store.get(PREFIX + address));

        throttle.recordFailure(newRequest(address), PrincipalResolver.UNKNOWN_USER);
        assertNull(Objects.requireNonNull(store.get(PREFIX + address)).getAttemptedUsername());
        assertEquals(1, store.removeAll(null, address));
    }
}
