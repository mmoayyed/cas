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
     * Failing slower than the configured threshold rate must be let through, failing faster than it
     * must end in a throttled response, and slowing back down once the throttle is released must be
     * let through again. Subclasses configure a threshold of three failures over three seconds, so a
     * submission is turned away only when it lands less than a second after the one before it. That
     * leaves the middle leg with a full second per attempt to spend on a round trip to a remote
     * submission store before it stops counting as fast, while the second and a half between the
     * attempts of the first and last legs stays comfortably the wrong side of the same line. The
     * middle leg is polled for rather than asserted after a fixed number of attempts, because a
     * remote store can lag the writes that feed it.
     *
     * @throws Throwable in case of any failure
     */
    @Test
    void verifyThrottle() throws Throwable {
        failLoop(3, 1500, HttpStatus.SC_UNAUTHORIZED);
        await().atMost(Duration.ofSeconds(30))
            .until(() -> login("mog", "badpassword", IP_ADDRESS).getStatus() == HttpStatus.SC_TOO_MANY_REQUESTS);
        assertDoesNotThrow(() -> getThrottle().release());
        failLoop(3, 1500, HttpStatus.SC_UNAUTHORIZED);
    }

    public abstract ThrottledSubmissionHandlerInterceptor getThrottle();

    /**
     * Spellings of a username that a directory or database matches to the same account count toward one key: case,
     * surrounding whitespace, control and format characters, Unicode compatibility forms and accents are ignored, and
     * {@code ß} matches {@code ss}. A failure with one spelling is followed at once by another, which is throttled only
     * if both share the key.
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
        for (val spelling : spellings) {
            val username = "spelling" + RandomUtils.randomAlphabetic(8).toLowerCase(Locale.ROOT) + "ss";
            assertEquals(HttpStatus.SC_UNAUTHORIZED, login(username, "badpassword", IP_ADDRESS).getStatus());
            assertEquals(HttpStatus.SC_TOO_MANY_REQUESTS, login(spelling.apply(username), "badpassword", IP_ADDRESS).getStatus());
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
        assertEquals(HttpStatus.SC_UNAUTHORIZED, login(StringUtils.EMPTY, "badpassword", address).getStatus());
        val throttled = login(StringUtils.EMPTY, "badpassword", address);
        assertEquals(HttpStatus.SC_TOO_MANY_REQUESTS, throttled.getStatus());
        assertTrue(Long.parseLong(Objects.requireNonNull(throttled.getHeader(HttpHeaders.RETRY_AFTER))) >= 1);
    }

    /**
     * A throttled user stays locked for the lock window, which the store keeps, and is let through again as soon as
     * the user's records are removed from the store, the way the actuator endpoint, Palantir and MCP unlock a user.
     * The test configuration must allow one failure in a range long enough for two quick attempts to throttle, and a
     * lock window that outlasts the test.
     *
     * @param store the throttle store
     * @throws Exception in case of any failure
     */
    protected void verifyLockedUntilUnlocked(final ThrottledSubmissionsStore<ThrottledSubmission> store) throws Exception {
        val username = "locked-" + UUID.randomUUID();
        assertEquals(HttpStatus.SC_UNAUTHORIZED, login(username, "badpassword", IP_ADDRESS).getStatus());
        await().atMost(Duration.ofSeconds(30))
            .until(() -> login(username, "badpassword", IP_ADDRESS).getStatus() == HttpStatus.SC_TOO_MANY_REQUESTS);
        val records = store.entries().filter(record -> Strings.CI.equals(username, record.getUsername())).toList();
        assertEquals(1, records.size());
        assertTrue(records.getFirst().isStillInExpirationWindow());
        getThrottle().release();
        assertEquals(HttpStatus.SC_TOO_MANY_REQUESTS, login(username, "badpassword", IP_ADDRESS).getStatus());
        store.removeIf(record -> Strings.CI.equals(username, record.getUsername()));
        assertEquals(HttpStatus.SC_UNAUTHORIZED, login(username, "badpassword", IP_ADDRESS).getStatus());
    }

    /**
     * Failures and locks of one key never undo each other, since the store applies each in one operation: a failure
     * keeps a lock still open for the key and drops a closed one; a lock lands on the key's newest failure, is set
     * only while none is open, locks the given submission when the key has no record, and reports only the lock that
     * turns failures into a throttle, not the renewal of a closed one; failures recorded from many threads while the key
     * is being locked keep the lock; records count their failures and locks and keep the time of the first failure, the
     * endpoint and the node; and records are found and removed by username, regardless of case, and by address.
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

            val closedKey = newKey(keys, address);
            val closed = newFailure(closedKey, address).withExpiration(ZonedDateTime.now(ZoneOffset.UTC).minusSeconds(5));
            store.put(closed);
            assertNull(store.lock(closed, lockUntil));
            assertTrue(Objects.requireNonNull(store.get(closedKey)).isStillInExpirationWindow());
            store.put(closed);
            store.recordFailure(newFailure(closedKey, address));
            assertNull(Objects.requireNonNull(store.get(closedKey)).getExpiration());
            assertNotNull(store.lock(newFailure(closedKey, address), lockUntil));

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
     * Submits the same failing credentials repeatedly and asserts the status of the final attempt.
     * The pause between attempts is the subject of the test rather than a wait for something to
     * happen: the throttle decides from the interval between consecutive submissions, so the only
     * way to present it with a given rate is to submit at that rate. A first submission is made
     * ahead of the loop because the throttle has nothing to measure an interval against until two
     * submissions exist, and only the final attempt is asserted because the ones before it are
     * there to establish the rate rather than to be judged by it.
     *
     * @param trials   number of attempts to make once the rate is seeded
     * @param period   milliseconds to wait ahead of each attempt
     * @param expected expected status of the final attempt
     * @throws Exception in case of any failure
     */
    protected void failLoop(final int trials, final int period, final int expected) throws Exception {
        login("mog", "badpassword", IP_ADDRESS);
        for (var i = 0; i < trials; i++) {
            Thread.sleep(period);
            val status = login("mog", "badpassword", IP_ADDRESS).getStatus();
            if (i == trials - 1) {
                assertEquals(expected, status, () -> "Unexpected status for submissions made every %sms".formatted(period));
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

        try {
            val transaction = CoreAuthenticationTestUtils.getAuthenticationTransactionFactory()
                .newTransaction(CoreAuthenticationTestUtils.getService(), credentials(username, password));
            response.setStatus(HttpServletResponse.SC_OK);
            authenticationManager.authenticate(transaction);
        } catch (final Throwable e) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            getThrottle().postHandle(request, response, getThrottle(), null);
        } finally {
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
