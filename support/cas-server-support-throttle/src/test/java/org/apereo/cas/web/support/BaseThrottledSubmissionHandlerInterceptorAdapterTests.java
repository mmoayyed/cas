package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.CasProtocolConstants;
import org.apereo.cas.authentication.AuthenticationManager;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.authentication.credential.UsernamePasswordCredential;
import org.apereo.cas.config.CasCoreAuditAutoConfiguration;
import org.apereo.cas.config.CasCoreAuthenticationAutoConfiguration;
import org.apereo.cas.config.CasCoreAutoConfiguration;
import org.apereo.cas.config.CasCoreCookieAutoConfiguration;
import org.apereo.cas.config.CasCoreLogoutAutoConfiguration;
import org.apereo.cas.config.CasCoreMultifactorAuthenticationAutoConfiguration;
import org.apereo.cas.config.CasCoreMultifactorAuthenticationWebflowAutoConfiguration;
import org.apereo.cas.config.CasCoreNotificationsAutoConfiguration;
import org.apereo.cas.config.CasCoreServicesAutoConfiguration;
import org.apereo.cas.config.CasCoreTicketsAutoConfiguration;
import org.apereo.cas.config.CasCoreUtilAutoConfiguration;
import org.apereo.cas.config.CasCoreWebAutoConfiguration;
import org.apereo.cas.config.CasCoreWebflowAutoConfiguration;
import org.apereo.cas.config.CasPersonDirectoryAutoConfiguration;
import org.apereo.cas.config.CasRegisteredServicesTestConfiguration;
import org.apereo.cas.config.CasThrottlingAutoConfiguration;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.throttle.AbstractThrottledSubmissionsStore;
import org.apereo.cas.throttle.ThrottledRequestFilter;
import org.apereo.cas.util.MockRequestContext;
import org.apereo.cas.util.RandomUtils;
import org.apereo.cas.util.spring.boot.SpringBootTestAutoConfigurations;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.hc.core5.http.HttpStatus;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.webflow.execution.Event;
import jakarta.servlet.http.HttpServletResponse;
import static org.awaitility.Awaitility.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Base class for submission throttle tests.
 *
 * @author Marvin S. Addison
 * @since 3.0.0
 */
public abstract class BaseThrottledSubmissionHandlerInterceptorAdapterTests {
    protected static final String IP_ADDRESS = "192.0.0.1";

    @Autowired
    @Qualifier(AuthenticationManager.BEAN_NAME)
    protected AuthenticationManager authenticationManager;

    @Autowired
    private CasConfigurationProperties casProperties;

    @Autowired
    @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
    private ThrottledSubmissionsStore<ThrottledSubmission> throttledSubmissionsStore;

    private static UsernamePasswordCredential credentials(final String username,
                                                          final String password) {
        val credentials = new UsernamePasswordCredential();
        credentials.setUsername(username);
        credentials.assignPassword(password);
        return credentials;
    }

    @BeforeEach
    void initialize() {
        val request = new MockHttpServletRequest();
        request.setRemoteAddr(IP_ADDRESS);
        request.setLocalAddr(IP_ADDRESS);
        ClientInfoHolder.setClientInfo(ClientInfo.from(request));
    }

    /**
     * Failures are counted within the failure range: as many as the threshold are answered as failures, however
     * quickly they come, and the next attempt is throttled, also after a release, until the range since the first of
     * them has passed; failures then count from one again. Subclasses configure a threshold of three failures over a few
     * seconds, long enough for the attempts and the release to happen within it on a slow database.
     *
     * @throws Throwable in case of any failure
     */
    @Test
    void verifyThrottle() throws Throwable {
        val username = "mog-" + UUID.randomUUID();
        val address = newAddress();
        failUpToThreshold(username, address);
        assertEquals(HttpStatus.SC_TOO_MANY_REQUESTS, login(username, "badpassword", address).getStatus());
        assertDoesNotThrow(() -> getThrottle().release());
        assertEquals(HttpStatus.SC_TOO_MANY_REQUESTS, login(username, "badpassword", address).getStatus());
        await().atMost(Duration.ofSeconds(30))
            .until(() -> login(username, "badpassword", address).getStatus() == HttpStatus.SC_UNAUTHORIZED);
    }

    /**
     * A client address of its own for a test. Attempts from one address that name a username share the count of that
     * address, which holds back their attempts in progress at a multiple of the threshold, so that tests running at the
     * same time from one address would hold back each other.
     *
     * @return the address
     */
    protected static String newAddress() {
        return "192.0.%s.%s".formatted(RandomUtils.nextInt(1, 255), RandomUtils.nextInt(1, 255));
    }

    /**
     * Attempts made at the same time are counted before they are made, so that no more of them reach authentication
     * than the threshold allows, however many arrive together; the others are throttled.
     *
     * @throws Exception in case of any failure
     */
    @Test
    void verifyParallelAttemptsAreCountedUpFront() throws Exception {
        val username = "burst-" + UUID.randomUUID();
        val address = newAddress();
        val threshold = casProperties.getAuthn().getThrottle().getFailure().getThreshold();
        val tasks = IntStream.range(0, threshold * 4)
            .mapToObj(_ -> (Callable<Integer>) () -> login(username, "badpassword", address).getStatus())
            .toList();
        try (val executor = Executors.newFixedThreadPool(8)) {
            val statuses = new ArrayList<Integer>();
            for (val result : executor.invokeAll(tasks)) {
                statuses.add(result.get());
            }
            val failed = statuses.stream().filter(status -> status == HttpStatus.SC_UNAUTHORIZED).count();
            assertTrue(failed >= 1 && failed <= threshold, () -> "Attempts that reached authentication: " + statuses);
            assertTrue(statuses.stream().allMatch(status -> status == HttpStatus.SC_UNAUTHORIZED || status == HttpStatus.SC_TOO_MANY_REQUESTS));
        }
    }

    /**
     * The store of the context keeps its records as every other store does (see {@link StoreContract}).
     *
     * @throws Exception in case of any failure
     */
    @Test
    void verifyStoreContract() throws Exception {
        new StoreContract(throttledSubmissionsStore, casProperties).verify();
    }

    /**
     * Fail to sign in as many times as the threshold allows, each attempt answered as a failure, so that the next
     * attempt within the failure range is throttled.
     *
     * @param username    the username
     * @param fromAddress the client address
     * @throws Exception in case of any failure
     */
    protected void failUpToThreshold(final String username, final String fromAddress) throws Exception {
        val threshold = casProperties.getAuthn().getThrottle().getFailure().getThreshold();
        for (var attempt = 0; attempt < threshold; attempt++) {
            assertEquals(HttpStatus.SC_UNAUTHORIZED, login(username, "badpassword", fromAddress).getStatus());
        }
    }

    public abstract ThrottledSubmissionHandlerInterceptor getThrottle();

    /**
     * Spellings of a username that a directory or database matches to the same account count toward one key: case,
     * surrounding whitespace, control and format characters, Unicode compatibility forms and accents are ignored, and
     * {@code ß} matches {@code ss}. Failures up to the threshold with one spelling are followed at once by another
     * spelling, which is throttled only if both share the key.
     *
     * @throws Exception in case of any failure
     */
    @Test
    void verifyUsernameSpellingsShareKey() throws Exception {
        val spellings = List.<UnaryOperator<String>>of(
            name -> ' ' + name.toUpperCase(Locale.ROOT) + "  ",
            name -> name + '\u200B',
            name -> '\uFF53' + name.substring(1),
            name -> '\u00A0' + name + '\t',
            name -> name.replace("ll", "l\u0001l"),
            name -> name.replace('e', '\u00E9'),
            name -> StringUtils.removeEnd(name, "ss") + '\u00DF');
        val address = newAddress();
        for (val spelling : spellings) {
            val username = "spelling" + RandomUtils.randomAlphabetic(8).toLowerCase(Locale.ROOT) + "ss";
            failUpToThreshold(username, address);
            assertEquals(HttpStatus.SC_TOO_MANY_REQUESTS, login(spelling.apply(username), "badpassword", address).getStatus());
        }
    }

    /**
     * A request that carries no username is tracked by its client address alone, whatever the store. The throttled
     * request is answered with {@code 429} and told in whole seconds how long to wait.
     *
     * @throws Exception in case of any failure
     */
    @Test
    void verifyRequestWithoutUsernameIsThrottledByAddress() throws Exception {
        val address = "2001:db8::%x:%x".formatted(RandomUtils.nextInt(1, 0xFFFF), RandomUtils.nextInt(1, 0xFFFF));
        failUpToThreshold(StringUtils.EMPTY, address);
        val throttled = login(StringUtils.EMPTY, "badpassword", address);
        assertEquals(HttpStatus.SC_TOO_MANY_REQUESTS, throttled.getStatus());
        assertTrue(Long.parseLong(Objects.requireNonNull(throttled.getHeader(HttpHeaders.RETRY_AFTER))) >= 1);
    }

    /**
     * A throttled user stays locked for the lock window, which the store keeps, and is let through again as soon as
     * the user's records are removed from the store, the way the actuator endpoint, Palantir and MCP unlock a user.
     * The test configuration must allow few failures in a range long enough for quick attempts to throttle, and a lock
     * window that outlasts the test.
     *
     * @param store the throttle store
     * @throws Exception in case of any failure
     */
    protected void verifyLockedUntilUnlocked(final ThrottledSubmissionsStore<ThrottledSubmission> store) throws Exception {
        val username = "locked-" + UUID.randomUUID();
        val address = newAddress();
        failUpToThreshold(username, address);
        assertEquals(HttpStatus.SC_TOO_MANY_REQUESTS, login(username, "badpassword", address).getStatus());
        val records = store.entries().filter(record -> Strings.CI.equals(username, record.getUsername()))
            .filter(record -> !AbstractThrottledSubmissionsStore.isAccountKey(record)).toList();
        assertEquals(1, records.size());
        assertTrue(records.getFirst().isStillInExpirationWindow());
        getThrottle().release();
        assertEquals(HttpStatus.SC_TOO_MANY_REQUESTS, login(username, "badpassword", address).getStatus());
        store.removeIf(record -> Strings.CI.equals(username, record.getUsername()));
        assertEquals(HttpStatus.SC_UNAUTHORIZED, login(username, "badpassword", address).getStatus());
    }

    /**
     * Failures and locks of one key never undo each other, since the store applies each in one operation: a failure
     * keeps a lock still open for the key and drops a closed one; a lock lands on the key's newest failure, is set
     * only while none is open, locks the given submission when the key has no record, and reports only the lock that
     * turns failures into a throttle, not the renewal of a closed one; failures recorded from many threads while the key
     * is being locked keep the lock; records count their failures and locks and keep the time of the first failure, the
     * endpoint and the node; a failure made once the range since a record's first failure has passed counts from one
     * again, keeping an open lock and the count of locks; attempts reserved before they are made are pending, and with
     * the failures hold back attempts beyond the threshold, a reserved attempt that fails turns from pending into a
     * failure, and one given back is no longer pending, its record removed once it has neither; and records are found and
     * removed by username, regardless of case, and by address.
     *
     * @param store the throttle store
     * @throws Exception in case of any failure
     */
    public static void verifyStoreKeepsFailuresAndLocks(final ThrottledSubmissionsStore<ThrottledSubmission> store) throws Exception {
        val address = "10.70.%s.%s".formatted(RandomUtils.nextInt(1, 255), RandomUtils.nextInt(1, 255));
        val lockUntil = ZonedDateTime.now(ZoneOffset.UTC).plusMinutes(5);
        val keys = new ArrayList<String>();
        try {
            val key = newKey(keys, address);
            val checked = newFailure(key, address);
            store.recordFailure(checked);
            val newer = newFailure(key, address);
            store.recordFailure(newer);
            val locked = Objects.requireNonNull(store.lock(checked, lockUntil));
            assertEquals(newer.getId(), locked.getId());
            assertNull(store.lock(checked, lockUntil.plusMinutes(5)));
            val later = newFailure(key, address);
            store.recordFailure(later);
            val stored = Objects.requireNonNull(store.get(key));
            assertEquals(later.getId(), stored.getId());
            assertTrue(stored.isStillInExpirationWindow());
            assertTrue(Math.abs(lockUntil.toEpochSecond() - stored.getExpiration().toEpochSecond()) <= 1);
            assertEquals(3, stored.getFailures());
            assertEquals(checked.getValue().toInstant().toEpochMilli(), stored.getFirstFailure().toInstant().toEpochMilli());
            assertEquals(1, stored.getLocks());
            assertEquals("/cas/login", stored.getEndpoint());
            assertEquals("cas-node", stored.getNode());
            assertEquals("casuser", stored.getUsernameKey());
            assertTrue(store.countLocked() >= 1);
            assertTrue(store.count() >= store.countLocked());

            val closedKey = newKey(keys, address);
            val closed = newFailure(closedKey, address).withExpiration(ZonedDateTime.now(ZoneOffset.UTC).minusSeconds(5));
            store.put(closed);
            assertNull(store.lock(closed, lockUntil));
            assertTrue(Objects.requireNonNull(store.get(closedKey)).isStillInExpirationWindow());
            store.put(closed);
            store.recordFailure(newFailure(closedKey, address));
            assertNull(Objects.requireNonNull(store.get(closedKey)).getExpiration());
            assertNotNull(store.lock(newFailure(closedKey, address), lockUntil));

            val restartedKey = newKey(keys, address);
            val longAgo = ZonedDateTime.now(ZoneOffset.UTC).minusHours(1);
            store.put(newFailure(restartedKey, address).withValue(longAgo).withFirstFailure(longAgo)
                .withFailures(5).withLocks(2).withExpiration(lockUntil));
            val restarting = newFailure(restartedKey, address);
            store.recordFailure(restarting);
            val restarted = Objects.requireNonNull(store.get(restartedKey));
            assertEquals(1, restarted.getFailures());
            assertEquals(restarting.getValue().toInstant().toEpochMilli(), restarted.getFirstFailure().toInstant().toEpochMilli());
            assertEquals(2, restarted.getLocks());
            assertTrue(restarted.isStillInExpirationWindow());

            val reservedKey = newKey(keys, address);
            val reservedAttempt = newFailure(reservedKey, address);
            assertTrue(store.reserve(reservedAttempt, 2));
            val failingAttempt = newFailure(reservedKey, address);
            assertTrue(store.reserve(failingAttempt, 2));
            assertFalse(store.reserve(newFailure(reservedKey, address), 2));
            val pending = Objects.requireNonNull(store.get(reservedKey));
            assertEquals(2, pending.getPending());
            assertEquals(0, pending.getFailures());
            store.recordFailure(newFailure(reservedKey, address), failingAttempt.getValue());
            val settled = Objects.requireNonNull(store.get(reservedKey));
            assertEquals(1, settled.getPending());
            assertEquals(1, settled.getFailures());
            assertFalse(store.reserve(newFailure(reservedKey, address), 2));
            store.giveBack(reservedAttempt);
            assertEquals(0, Objects.requireNonNull(store.get(reservedKey)).getPending());
            assertTrue(store.reserve(newFailure(reservedKey, address), 2));
            store.giveBack(reservedAttempt);
            val removable = newKey(keys, address);
            assertTrue(store.reserve(newFailure(removable, address), 1));
            store.giveBack(newFailure(removable, address));
            assertNull(store.get(removable));

            val missingKey = newKey(keys, address);
            val missing = newFailure(missingKey, address);
            assertEquals(missing.getId(), Objects.requireNonNull(store.lock(missing, lockUntil)).getId());
            assertTrue(Objects.requireNonNull(store.get(missingKey)).isStillInExpirationWindow());

            for (var round = 0; round < 10; round++) {
                val racedKey = newKey(keys, address);
                store.recordFailure(newFailure(racedKey, address));
                val tasks = new ArrayList<Callable<Object>>();
                IntStream.range(0, 40).forEach(_ -> tasks.add(() -> {
                    store.recordFailure(newFailure(racedKey, address));
                    return null;
                }));
                tasks.add(tasks.size() / 2, () -> store.lock(newFailure(racedKey, address), lockUntil));
                try (val executor = Executors.newFixedThreadPool(8)) {
                    for (val result : executor.invokeAll(tasks)) {
                        result.get();
                    }
                }
                assertTrue(Objects.requireNonNull(store.get(racedKey)).isStillInExpirationWindow());
            }

            val username = "Found-" + UUID.randomUUID();
            val otherAddress = "10.71.%s.%s".formatted(RandomUtils.nextInt(1, 255), RandomUtils.nextInt(1, 255));
            val here = newKey(keys, address);
            val there = newKey(keys, otherAddress);
            val someoneElse = newKey(keys, address);
            store.recordFailure(newFailure(here, address).withUsername(username));
            store.recordFailure(newFailure(there, otherAddress).withUsername(username));
            store.recordFailure(newFailure(someoneElse, address).withUsername("someone-" + username));
            val usernameKey = ThrottledRequestFilter.usernameKey(' ' + username.toUpperCase(Locale.ROOT) + ' ');
            assertEquals(Set.of(here, there), keysOf(store.find(usernameKey, null)));
            assertEquals(Set.of(here), keysOf(store.find(usernameKey, address)));
            assertEquals(Set.of(there), keysOf(store.find(null, otherAddress)));
            assertEquals(0, store.removeAll(null, null));
            assertEquals(2, store.removeAll(usernameKey, null));
            assertTrue(keysOf(store.find(usernameKey, null)).isEmpty());
            assertNull(store.get(here));
            assertNotNull(store.get(someoneElse));
        } finally {
            keys.forEach(store::remove);
        }
    }

    private static String newKey(final List<String> keys, final String address) {
        val key = address + ';' + UUID.randomUUID();
        keys.add(key);
        return key;
    }

    private static ThrottledSubmission newFailure(final String key, final String address) {
        return ThrottledSubmission.builder()
            .id(UUID.randomUUID().toString())
            .key(key)
            .username("casuser")
            .clientIpAddress(address)
            .endpoint("/cas/login")
            .node("cas-node")
            .build();
    }

    private static Set<String> keysOf(final Stream<ThrottledSubmission> submissions) {
        return submissions.map(ThrottledSubmission::getKey).collect(Collectors.toSet());
    }

    /**
     * What every throttle store does with one sequence of operations on a key, so that locks, unlocking and the
     * receivers work the same whichever store keeps the records: two attempts reserved and one given back, a reserved
     * attempt that fails, more failures until the threshold refuses a reservation, a lock that turns the failures into a
     * throttle, a second lock refused while the first is open, a closed lock renewed without counting another lock, a
     * failure that keeps the open lock, a failure once the window has passed that counts from one again, a reservation
     * after that window that starts afresh and, given back, leaves the record of a key that was locked; a record left
     * counting nothing is removed, and a release removes the records that can no longer throttle anyone and keeps the
     * others; a record of a client address alone keeps the username its failures named, which finding or removing that
     * username never matches; attempts reserved and never settled stop counting within twice the reservation timeout,
     * however many attempts are reserved and given back for the key in the meantime, while an attempt in progress counts
     * for at least the reservation timeout, and a failure settles its reserved attempt in the bucket it was reserved in.
     * After each step the record counts the same failures, pending attempts and locks, and carries the same
     * times. Attempts are dated a minute ahead and a tenth of the failure range apart, so that no record of the sequence
     * expires and every step falls in the window it is meant to, however long the failure range of the context is and
     * however slowly the store answers. Every test class of a throttle context runs it as {@code verifyStoreContract},
     * an inherited test method rather than a {@code @Nested} class, so that it runs against the context of the class
     * that inherits it; tests of a store outside a throttle context can run it themselves.
     *
     * @param store         the throttle store
     * @param casProperties the CAS properties the store was built with
     */
    public record StoreContract(ThrottledSubmissionsStore<ThrottledSubmission> store, CasConfigurationProperties casProperties) {
        private static final int THRESHOLD = 3;

        /**
         * Run the sequence against the store.
         *
         * @throws Exception in case of any failure
         */
        public void verify() throws Exception {
            val address = "10.72.%s.%s".formatted(RandomUtils.nextInt(1, 255), RandomUtils.nextInt(1, 255));
            val username = "contract-" + UUID.randomUUID();
            val key = address + ';' + username;
            val removable = key + ";removable";
            val stale = key + ";stale";
            val ofAddress = "admin;" + address;
            val abandoned = key + ";abandoned";
            val settled = key + ";settled";
            val range = AbstractThrottledSubmissionsStore.getFailureRange(casProperties).toMillis();
            val step = range / 10;
            val start = ZonedDateTime.now(ZoneOffset.UTC).plusMinutes(1).truncatedTo(ChronoUnit.MILLIS);
            val at = (LongFunction<ZonedDateTime>) offset -> start.plus(Duration.ofMillis(offset));
            val firstLock = start.plusMinutes(5);
            val renewedLock = start.plusMinutes(10);
            try {
                assertTrue(store.reserve(attempt(key, username, address, start), THRESHOLD));
                assertRecord(key, new Expected(0, 1, 0, null, null, start));
                assertTrue(store.reserve(attempt(key, username, address, start), THRESHOLD));
                assertRecord(key, new Expected(0, 2, 0, null, null, start));
                store.giveBack(attempt(key, username, address, start));
                assertRecord(key, new Expected(0, 1, 0, null, null, start));

                store.recordFailure(attempt(key, username, address, at.apply(step)), start);
                assertRecord(key, new Expected(1, 0, 0, null, start, at.apply(step)));
                store.recordFailure(attempt(key, username, address, at.apply(2 * step)));
                store.recordFailure(attempt(key, username, address, at.apply(2 * step)));
                assertRecord(key, new Expected(THRESHOLD, 0, 0, null, start, at.apply(2 * step)));
                assertFalse(store.reserve(attempt(key, username, address, at.apply(3 * step)), THRESHOLD));
                assertRecord(key, new Expected(THRESHOLD, 0, 0, null, start, at.apply(2 * step)));

                val locked = Objects.requireNonNull(store.lock(attempt(key, username, address, at.apply(3 * step)), firstLock));
                assertEquals(1, locked.getLocks());
                assertEquals(firstLock.toInstant(), locked.getExpiration().toInstant());
                assertRecord(key, new Expected(THRESHOLD, 0, 1, firstLock, start, at.apply(2 * step)));
                assertNull(store.lock(attempt(key, username, address, at.apply(3 * step)), firstLock.plusMinutes(5)));
                assertRecord(key, new Expected(THRESHOLD, 0, 1, firstLock, start, at.apply(2 * step)));

                store.put(Objects.requireNonNull(store.get(key)).withExpiration(ZonedDateTime.now(ZoneOffset.UTC).minusSeconds(5)));
                assertNull(store.lock(attempt(key, username, address, at.apply(3 * step)), renewedLock));
                assertRecord(key, new Expected(THRESHOLD, 0, 1, renewedLock, start, at.apply(2 * step)));

                store.recordFailure(attempt(key, username, address, at.apply(4 * step)));
                assertRecord(key, new Expected(THRESHOLD + 1, 0, 1, renewedLock, start, at.apply(4 * step)));
                val rollover = at.apply(range + step);
                store.recordFailure(attempt(key, username, address, rollover));
                assertRecord(key, new Expected(1, 0, 1, renewedLock, rollover, rollover));
                val afresh = at.apply(2 * range + 2 * step);
                assertTrue(store.reserve(attempt(key, username, address, afresh), THRESHOLD));
                assertRecord(key, new Expected(0, 1, 1, renewedLock, null, afresh));
                store.giveBack(attempt(key, username, address, afresh));
                assertRecord(key, new Expected(0, 0, 1, renewedLock, null, afresh));
                assertEquals(Set.of(key), keysOf(store.find(ThrottledRequestFilter.usernameKey(username), address)));

                assertTrue(store.reserve(attempt(removable, username, address, start), 1));
                store.giveBack(attempt(removable, username, address, start));
                assertNull(store.get(removable));

                val longAgo = ZonedDateTime.now(ZoneOffset.UTC).minusHours(1);
                store.put(attempt(stale, username, address, longAgo).withFailures(1).withFirstFailure(longAgo));
                store.release();
                await().atMost(Duration.ofSeconds(30)).until(() -> store.get(stale) == null);
                assertRecord(key, new Expected(0, 0, 1, renewedLock, null, afresh));

                verifyAbandonedReservations(abandoned, settled, username, address, start, range);
                verifyAttemptedUsername(ofAddress, address, start, at.apply(step));
                assertEquals(0, store.entries(0).count());
                assertEquals(1, store.entries(1).count());
                assertTrue(store.entries(Long.MAX_VALUE).map(ThrottledSubmission::getKey).toList().containsAll(List.of(key, ofAddress)));
            } finally {
                List.of(key, removable, stale, ofAddress, abandoned, settled).forEach(store::remove);
            }
        }

        /**
         * Attempts reserved and never settled, as those of a request that crashed or of a node that was lost, stop
         * holding the key back within twice the reservation timeout, even while attempts keep being reserved and given
         * back for the key more often than its failure range, which would otherwise keep them counted for good; an
         * attempt in progress counts for at least the reservation timeout after it was reserved. A failure that settles
         * a reserved attempt after newer attempts moved the buckets on takes it from the bucket it was reserved in, so
         * that the attempts reserved since are kept for as long as they count.
         */
        private void verifyAbandonedReservations(final String abandoned, final String settled, final String username,
                                                 final String address, final ZonedDateTime start, final long range) {
            val timeout = AbstractThrottledSubmissionsStore.getReservationTimeout(casProperties).toMillis();
            val at = (LongFunction<ZonedDateTime>) offset -> start.plus(Duration.ofMillis(offset));
            assertTrue(store.reserve(attempt(abandoned, username, address, start), 2));
            assertFalse(store.reserve(attempt(abandoned, username, address, at.apply(timeout - 1)), 1));
            val spacing = Math.max(1, Math.min(range, timeout) / 2);
            var elapsed = spacing;
            while (elapsed < 2 * timeout) {
                val steady = attempt(abandoned, username, address, at.apply(elapsed));
                assertTrue(store.reserve(steady, 2), "Attempt reserved " + elapsed + " ms after the abandoned one");
                store.giveBack(steady);
                elapsed += spacing;
            }
            val inFlight = attempt(abandoned, username, address, at.apply(elapsed));
            assertTrue(store.reserve(inFlight, 1), () -> store.getClass().getSimpleName() + " still counts " + store.get(abandoned));
            assertFalse(store.reserve(attempt(abandoned, username, address, at.apply(elapsed + timeout - 1)), 1));
            store.giveBack(inFlight);
            assertNull(store.get(abandoned));

            val first = attempt(settled, username, address, start);
            val second = attempt(settled, username, address, at.apply(timeout));
            assertTrue(store.reserve(first, 3));
            assertTrue(store.reserve(second, 3));
            assertEquals(2, Objects.requireNonNull(store.get(settled)).getPending());
            assertEquals(1, Objects.requireNonNull(store.get(settled)).getPreviousPending());
            store.recordFailure(attempt(settled, username, address, at.apply(timeout)), first.getValue());
            val failed = Objects.requireNonNull(store.get(settled));
            assertEquals(1, failed.getFailures());
            assertEquals(1, failed.getPending(), () -> store.getClass().getSimpleName() + " keeps " + failed);
            assertEquals(0, failed.getPreviousPending(), () -> store.getClass().getSimpleName() + " keeps " + failed);
            store.giveBack(second);
            assertEquals(0, Objects.requireNonNull(store.get(settled)).getPending());
        }

        /**
         * A record of a client address alone keeps the username its failure named, as it was put and as each failure
         * recorded it, but never as its username: finding or removing that username leaves the record alone.
         */
        private void verifyAttemptedUsername(final String key, final String address, final ZonedDateTime start, final ZonedDateTime later) {
            val attempted = "attempted-" + UUID.randomUUID();
            val usernameKey = ThrottledRequestFilter.usernameKey(attempted);
            store.put(attempt(key, null, address, start).withFailures(1).withFirstFailure(start).withAttemptedUsername(attempted));
            assertEquals(attempted, Objects.requireNonNull(store.get(key)).getAttemptedUsername());
            val other = attempted + "-other";
            store.recordFailure(attempt(key, null, address, later).withAttemptedUsername(other));
            val record = Objects.requireNonNull(store.get(key));
            assertEquals(other, record.getAttemptedUsername(), () -> store.getClass().getSimpleName() + " keeps " + record);
            assertNull(record.getUsername());
            assertNull(record.getUsernameKey());
            assertEquals(2, record.getFailures());
            assertTrue(store.find(usernameKey, null).findAny().isEmpty());
            assertTrue(store.find(ThrottledRequestFilter.usernameKey(other), address).findAny().isEmpty());
            assertEquals(0, store.removeAll(ThrottledRequestFilter.usernameKey(other), null));
            assertNotNull(store.get(key));
            assertTrue(keysOf(store.find(null, address)).contains(key));
        }

        private void assertRecord(final String key, final Expected expected) {
            val record = Objects.requireNonNull(store.get(key), () -> "No record for " + key);
            val actual = new Expected(record.getFailures(), record.getPending(), record.getLocks(),
                record.getExpiration(), record.getFirstFailure(), record.getValue());
            assertEquals(expected.toString(), actual.toString(), () -> store.getClass().getSimpleName() + " keeps " + record);
        }

        private static ThrottledSubmission attempt(final String key, final @Nullable String username, final String address,
                                                   final ZonedDateTime value) {
            return ThrottledSubmission.builder()
                .id(UUID.randomUUID().toString())
                .key(key)
                .username(username)
                .clientIpAddress(address)
                .endpoint("/cas/login")
                .node("cas-node")
                .value(value)
                .build();
        }

        /**
         * What a record is expected to count and carry, its times as instants in milliseconds so that records read
         * back in another zone or precision compare equal.
         */
        private record Expected(int failures, int pending, int locks, @Nullable Instant expiration,
                                @Nullable Instant firstFailure, Instant value) {
            Expected(final int failures, final int pending, final int locks, final @Nullable ZonedDateTime expiration,
                     final @Nullable ZonedDateTime firstFailure, final ZonedDateTime value) {
                this(failures, pending, locks, millis(expiration), millis(firstFailure), Objects.requireNonNull(millis(value)));
            }

            private static @Nullable Instant millis(final @Nullable ZonedDateTime dateTime) {
                return dateTime == null ? null : dateTime.toInstant().truncatedTo(ChronoUnit.MILLIS);
            }
        }
    }

    protected MockHttpServletResponse login(final String username, final String password,
                                            final String fromAddress)
            throws Exception {
        val context = MockRequestContext.create();
        val request = context.getHttpServletRequest();
        val response = context.getHttpServletResponse();

        context.setMethod(HttpMethod.POST);
        context.setParameter(CasProtocolConstants.PARAMETER_USERNAME, username);
        context.setParameter(CasProtocolConstants.PARAMETER_PASSWORD, password);
        request.setRemoteAddr(fromAddress);
        request.addHeader(HttpHeaders.USER_AGENT, "Firefox");
        request.setAttribute("flowRequestContext", context);
        request.setRequestURI("/cas/login");
        context.setCurrentEvent(new Event(StringUtils.EMPTY, "error"));
        ClientInfoHolder.setClientInfo(ClientInfo.from(request));
        getThrottle().preHandle(request, response, getThrottle());

        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request, response));
        try {
            val transaction = CoreAuthenticationTestUtils.getAuthenticationTransactionFactory()
                .newTransaction(CoreAuthenticationTestUtils.getService(), credentials(username, password));
            response.setStatus(HttpServletResponse.SC_OK);
            authenticationManager.authenticate(transaction);
        } catch (final Throwable e) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            getThrottle().postHandle(request, response, getThrottle(), null);
        } finally {
            RequestContextHolder.resetRequestAttributes();
            getThrottle().afterCompletion(request, response, getThrottle(), null);
        }
        return response;
    }

    @SpringBootTestAutoConfigurations
    @ImportAutoConfiguration({
        CasCoreAutoConfiguration.class,
        CasCoreNotificationsAutoConfiguration.class,
        CasCoreServicesAutoConfiguration.class,
        CasCoreUtilAutoConfiguration.class,
        CasCoreTicketsAutoConfiguration.class,
        CasCoreLogoutAutoConfiguration.class,
        CasPersonDirectoryAutoConfiguration.class,
        CasCoreAuthenticationAutoConfiguration.class,
        CasCoreWebAutoConfiguration.class,
        CasCoreAuditAutoConfiguration.class,
        CasCoreCookieAutoConfiguration.class,
        CasThrottlingAutoConfiguration.class,
        CasCoreWebflowAutoConfiguration.class,
        CasCoreMultifactorAuthenticationAutoConfiguration.class,
        CasCoreMultifactorAuthenticationWebflowAutoConfiguration.class
    })
    @SpringBootConfiguration(proxyBeanMethods = false)
    @Import(CasRegisteredServicesTestConfiguration.class)
    public static class SharedTestConfiguration {
    }
}
