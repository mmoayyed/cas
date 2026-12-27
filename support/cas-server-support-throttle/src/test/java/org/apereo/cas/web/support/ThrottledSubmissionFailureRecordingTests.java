package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.CasProtocolConstants;
import org.apereo.cas.audit.AuditTrailExecutionPlanConfigurer;
import org.apereo.cas.audit.spi.MockAuditTrailManager;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.authentication.credential.OneTimeTokenCredential;
import org.apereo.cas.authentication.credential.UsernamePasswordCredential;
import org.apereo.cas.authentication.principal.attribute.PersonAttributeDao;
import org.apereo.cas.authentication.principal.attribute.PersonAttributes;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.notifications.CommunicationsManager;
import org.apereo.cas.support.events.authentication.CasAuthenticationTransactionCompletedEvent;
import org.apereo.cas.support.events.authentication.CasAuthenticationTransactionFailureEvent;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.throttle.AbstractInMemoryThrottledSubmissionHandlerInterceptorAdapter;
import org.apereo.cas.throttle.AbstractThrottledSubmissionHandlerInterceptorAdapter;
import org.apereo.cas.throttle.AuthenticationThrottlingExecutionPlanConfigurer;
import org.apereo.cas.throttle.AuthenticationThrottlingHealthIndicator;
import org.apereo.cas.throttle.AuthenticationThrottlingMetrics;
import org.apereo.cas.throttle.ConcurrentThrottledSubmissionsStore;
import org.apereo.cas.throttle.ThrottledRequestFilter;
import org.apereo.cas.throttle.ThrottledSubmissionNotificationReceiver;
import org.apereo.cas.throttle.ThrottledSubmissionsStatistics;
import org.apereo.cas.util.EncodingUtils;
import org.apereo.cas.util.InetAddressUtils;
import org.apereo.cas.util.RandomUtils;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apereo.inspektr.common.spi.PrincipalResolver;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.ResolvableType;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.stream.IntStream;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link ThrottledSubmissionFailureRecordingTests}.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@Tag("AuthenticationThrottling")
@ExtendWith(CasTestExtension.class)
@SpringBootTest(classes = {
    ThrottledSubmissionFailureRecordingTests.ReceiverTestConfiguration.class,
    BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class
},
    properties = {
        "cas.authn.throttle.failure.range-seconds=30",
        "cas.authn.throttle.failure.threshold=1",
        "cas.authn.throttle.failure.account-threshold=2",
        "cas.authn.throttle.failure.address-concurrency-factor=3"
    })
@EnableConfigurationProperties(CasConfigurationProperties.class)
class ThrottledSubmissionFailureRecordingTests {
    private static final String BASIC_ENDPOINT = "/cas/basic/endpoint";

    private static final String CLIENT_ENDPOINT = "/cas/client/endpoint";

    @Autowired
    @Qualifier(ThrottledSubmissionHandlerInterceptor.BEAN_NAME)
    private ThrottledSubmissionHandlerInterceptor throttle;

    @Autowired
    @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
    private ThrottledSubmissionsStore<ThrottledSubmission> throttleSubmissionStore;

    @Autowired
    @Qualifier("recordingThrottledSubmissionReceiver")
    private RecordingThrottledSubmissionReceiver receiver;

    @Autowired
    private ConfigurableApplicationContext applicationContext;

    @Autowired
    @Qualifier("throttleAuditTrailManager")
    private MockAuditTrailManager auditTrailManager;

    @Autowired
    @Qualifier("simpleMeterRegistry")
    private MeterRegistry meterRegistry;

    @Autowired
    @Qualifier("authenticationThrottlingHealthIndicator")
    private HealthIndicator authenticationThrottlingHealthIndicator;

    private static MockHttpServletRequest newRequest(final String address) {
        val request = new MockHttpServletRequest(HttpMethod.POST.name(), "/cas/v1/tickets");
        request.setRemoteAddr(address);
        request.setLocalAddr(address);
        ClientInfoHolder.setClientInfo(ClientInfo.from(request));
        return request;
    }

    private static MockHttpServletRequest newRequest(final String address, final String tenant) {
        val request = newRequest(address);
        ClientInfoHolder.getClientInfo().setTenant(tenant);
        return request;
    }

    private static MockHttpServletRequest newUserRequest(final String address, final String username) {
        val request = newRequest(address);
        request.addParameter(CasProtocolConstants.PARAMETER_USERNAME, username);
        ThrottledSubmissionHandlerInterceptor.markFailedUsernames(request, List.of(username));
        return request;
    }

    private double counted(final String name, final String... tags) {
        return meterRegistry.counter(name, tags).count();
    }

    private static MockHttpServletResponse newResponse(final int status) {
        val response = new MockHttpServletResponse();
        response.setStatus(status);
        return response;
    }

    /**
     * An attempt is counted as pending when it starts, before it can fail, and its failure is recorded when it
     * completes, when it stops being pending.
     */
    @Test
    void verifyUnauthorizedIsRecordedOnCompletionOnly() {
        val address = "10.10.0.1";
        val request = newRequest(address);
        val response = newResponse(401);
        assertTrue(throttle.preHandle(request, response, throttle));
        throttle.postHandle(request, response, throttle, null);
        val pending = Objects.requireNonNull(throttleSubmissionStore.get(address));
        assertEquals(1, pending.getPending());
        assertEquals(0, pending.getFailures());
        throttle.afterCompletion(request, response, throttle, null);
        val record = Objects.requireNonNull(throttleSubmissionStore.get(address));
        assertEquals("/cas/v1/tickets", record.getEndpoint());
        assertEquals(0, record.getPending());
        assertEquals(1, record.getFailures());
        assertNotNull(record.getFirstFailure());
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 201, 204, 302, 303, 400, 403, 404, 405, 500, 503})
    void verifyOtherStatusesAreNotRecorded(final int status) {
        val address = "10.20.%s.%s".formatted(status / 100, status % 100);
        val request = newRequest(address);
        val response = newResponse(status);
        throttle.postHandle(request, response, throttle, null);
        throttle.afterCompletion(request, response, throttle, null);
        assertFalse(throttleSubmissionStore.contains(address));
    }

    /**
     * Receivers, such as the one that locks the account in LDAP, run when failures turn into a throttle, not on every
     * failure, and only once while the same failure keeps the key throttled. A receiver that fails, which runs first
     * here, neither stops the next receiver nor keeps the request from being throttled. The throttle replaces the
     * stored submission with a throttled copy, which the receivers get, and leaves the record that others may be
     * reading unchanged. The throttled attempts are audited once, not once per attempt.
     */
    @Test
    void verifyReceiversRunOnceWhenFailuresTurnIntoThrottle() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val address = "10.40.0.1";
            val failuresBefore = counted(AuthenticationThrottlingMetrics.FAILURES, "kind", "address");
            val refusedBefore = counted(AuthenticationThrottlingMetrics.REFUSED, "cause", "failures");
            val locksBefore = counted(AuthenticationThrottlingMetrics.LOCKS);
            val failed = newRequest(address);
            assertTrue(throttle.preHandle(failed, newResponse(200), throttle));
            throttle.afterCompletion(failed, newResponse(401), throttle, null);
            val failure = Objects.requireNonNull(throttleSubmissionStore.get(address));
            assertNull(failure.getExpiration());
            assertEquals(0, receiver.countFor(address));

            val throttled = new MockHttpServletResponse();
            assertFalse(throttle.preHandle(newRequest(address), throttled, throttle));
            assertEquals(429, throttled.getStatus());
            assertNotNull(throttled.getHeader(HttpHeaders.RETRY_AFTER));
            assertEquals(1, receiver.countFor(address));
            assertNull(failure.getExpiration());
            val lock = Objects.requireNonNull(throttleSubmissionStore.get(address));
            assertNotNull(lock.getExpiration());
            assertSame(lock, receiver.lastFor(address));
            assertTrue(auditTrailManager.getAuditRecords().stream().anyMatch(record ->
                AbstractThrottledSubmissionHandlerInterceptorAdapter.ACTION_THROTTLED_LOGIN_ATTEMPT.equals(record.getActionPerformed())
                    && address.equals(record.getClientInfo().getClientIpAddress())
                    && PrincipalResolver.UNKNOWN_USER.equals(record.getPrincipal())));
            assertFalse(throttle.preHandle(newRequest(address), new MockHttpServletResponse(), throttle));
            assertEquals(1, receiver.countFor(address));
            assertTrue(counted(AuthenticationThrottlingMetrics.FAILURES, "kind", "address") - failuresBefore >= 1);
            assertTrue(counted(AuthenticationThrottlingMetrics.REFUSED, "cause", "failures") - refusedBefore >= 2);
            assertTrue(counted(AuthenticationThrottlingMetrics.LOCKS) - locksBefore >= 1);
            assertEquals(1, auditTrailManager.getAuditRecords().stream().filter(record ->
                AbstractThrottledSubmissionHandlerInterceptorAdapter.ACTION_THROTTLED_LOGIN_ATTEMPT.equals(record.getActionPerformed())
                    && address.equals(record.getClientInfo().getClientIpAddress())).count());
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * Failures are recorded with the tenant they were made in, for operators to see, but count toward one key whatever
     * the tenant: naming another tenant, or none, does not buy a fresh budget against the same accounts.
     */
    @Test
    void verifyFailuresInTenantsShareOneKey() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val address = "10.80.0.1";
            throttle.afterCompletion(newRequest(address, "shire"), newResponse(401), throttle, null);
            assertEquals("shire", Objects.requireNonNull(throttleSubmissionStore.get(address)).getTenant());
            assertFalse(throttle.preHandle(newRequest(address, "mordor"), new MockHttpServletResponse(), throttle));
            assertFalse(throttle.preHandle(newRequest(address), new MockHttpServletResponse(), throttle));
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * A failure that completes while its key is locked keeps the lock, so that a request that started before the lock
     * does not lift it.
     */
    @Test
    void verifyFailureKeepsOpenLock() {
        val address = "10.50.0.1";
        val expiration = ZonedDateTime.now(ZoneOffset.UTC).plusMinutes(5);
        throttleSubmissionStore.put(ThrottledSubmission.builder()
            .id(UUID.randomUUID().toString())
            .key(address)
            .clientIpAddress(address)
            .expiration(expiration)
            .build());
        throttle.afterCompletion(newRequest(address), newResponse(401), throttle, null);
        val submission = Objects.requireNonNull(throttleSubmissionStore.get(address));
        assertEquals(expiration.toInstant(), submission.getExpiration().toInstant());
        assertTrue(throttle.exceedsThreshold(newRequest(address)));
    }

    /**
     * A successful authentication clears the failures counted for its key only when the key names the user who
     * authenticated: when the authentication transaction completes, the request in progress is marked with the
     * usernames it established, and the key's record is removed once the request completes. A success by another user,
     * a success on a request keyed by its client address alone, as multifactor token submissions are, and a success
     * while the key's lock window is open leave the record in place. The failures of the client address alone are never
     * cleared, and do not hold back requests that name a username.
     */
    @Test
    void verifySuccessClearsFailuresOfAuthenticatedUserOnly() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val address = "10.90.0.1";
            val key = address + ";frodo";
            throttle.afterCompletion(newUserRequest(address, "Frodo"), newResponse(401), throttle, null);
            throttle.afterCompletion(newRequest(address), newResponse(401), throttle, null);

            completeAuthentication(newUserRequest(address, "frodo"), "samwise");
            assertNotNull(throttleSubmissionStore.get(key));
            completeAuthentication(newRequest(address), "frodo");
            assertNotNull(throttleSubmissionStore.get(address));

            val lock = ZonedDateTime.now(ZoneOffset.UTC).plusMinutes(5);
            throttleSubmissionStore.put(Objects.requireNonNull(throttleSubmissionStore.get(key)).withExpiration(lock));
            completeAuthentication(newUserRequest(address, "frodo"), "frodo");
            assertTrue(Objects.requireNonNull(throttleSubmissionStore.get(key)).isStillInExpirationWindow());

            throttleSubmissionStore.put(Objects.requireNonNull(throttleSubmissionStore.get(key)).withExpiration(null));
            completeAuthentication(newUserRequest(address, " FRODO "), "frodo");
            assertNull(throttleSubmissionStore.get(key));
            assertNotNull(throttleSubmissionStore.get(address));
            assertTrue(throttle.preHandle(newUserRequest(address, "frodo"), new MockHttpServletResponse(), throttle));
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * Attempts in progress for a user hold back an attempt beyond the threshold, which is answered with 429, but never
     * throttle or lock the key by themselves: no lock is set and no receiver runs, and once the attempt in progress
     * completes without failing, the next attempt goes ahead.
     */
    @Test
    void verifyAttemptsInProgressDoNotLock() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val address = "10.92.0.1";
            val key = address + ";bilbo";
            val first = newUserRequest(address, "bilbo");
            assertTrue(throttle.preHandle(first, new MockHttpServletResponse(), throttle));
            assertEquals(1, Objects.requireNonNull(throttleSubmissionStore.get(key)).getPending());
            val refusedBefore = counted(AuthenticationThrottlingMetrics.REFUSED, "cause", "in_progress");
            val second = new MockHttpServletResponse();
            assertFalse(throttle.preHandle(newUserRequest(address, "bilbo"), second, throttle));
            assertEquals(429, second.getStatus());
            assertNotNull(second.getHeader(HttpHeaders.RETRY_AFTER));
            assertNull(Objects.requireNonNull(throttleSubmissionStore.get(key)).getExpiration());
            assertTrue(counted(AuthenticationThrottlingMetrics.REFUSED, "cause", "in_progress") - refusedBefore >= 1);
            assertEquals(0, receiver.countFor(key));
            throttle.afterCompletion(first, newResponse(200), throttle, null);
            assertNull(throttleSubmissionStore.get(key));
            assertTrue(throttle.preHandle(newUserRequest(address, "bilbo"), new MockHttpServletResponse(), throttle));
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * A failed username and password marks the request with its username, and any other failed credential, such as a
     * multifactor token, marks nothing. A failure of a request that names a username that never failed to authenticate,
     * such as a multifactor token submission with a username sent along, counts neither under that username nor against
     * the username from every address, but on the client address's own record of such failures: once that reaches the
     * threshold, every request from the address is throttled, whatever username it names, or none.
     */
    @Test
    void verifyFailureOfUnconfirmedUsernameCountsForAddress() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val address = "10.94.0.1";
            val request = newRequest(address);
            request.addParameter(CasProtocolConstants.PARAMETER_USERNAME, "pippin");
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
            try {
                applicationContext.publishEvent(new CasAuthenticationTransactionFailureEvent(this, Map.of(),
                    List.of(new OneTimeTokenCredential("123456")), ClientInfo.from(request)));
                assertTrue(ThrottledSubmissionHandlerInterceptor.getFailedUsernames(request).isEmpty());
                applicationContext.publishEvent(new CasAuthenticationTransactionFailureEvent(this, Map.of(),
                    List.of(new UsernamePasswordCredential("sam", "badpassword")), ClientInfo.from(request)));
                assertEquals(Set.of("sam"), ThrottledSubmissionHandlerInterceptor.getFailedUsernames(request));
            } finally {
                RequestContextHolder.resetRequestAttributes();
            }
            val unconfirmedBefore = counted(AuthenticationThrottlingMetrics.FAILURES, "kind", "unconfirmed");
            assertTrue(throttle.preHandle(request, new MockHttpServletResponse(), throttle));
            throttle.afterCompletion(request, newResponse(401), throttle, null);
            assertTrue(counted(AuthenticationThrottlingMetrics.FAILURES, "kind", "unconfirmed") - unconfirmedBefore >= 1);
            assertFalse(throttleSubmissionStore.contains(address + ";pippin"));
            assertFalse(throttleSubmissionStore.contains(ThrottledSubmission.ACCOUNT_KEY_PREFIX + "pippin"));
            assertFalse(throttleSubmissionStore.contains(address));
            val record = Objects.requireNonNull(throttleSubmissionStore.get(ThrottledSubmission.UNCONFIRMED_KEY_PREFIX + address));
            assertEquals(1, record.getFailures());
            assertEquals(0, record.getPending());
            assertNull(record.getUsername());
            assertEquals(InetAddressUtils.getCasServerHostName(), record.getNode());
            val throttled = new MockHttpServletResponse();
            assertFalse(throttle.preHandle(newUserRequest(address, "merry"), throttled, throttle));
            assertEquals(429, throttled.getStatus());
            assertNotNull(throttled.getHeader(HttpHeaders.RETRY_AFTER));
            assertFalse(throttle.preHandle(newRequest(address), new MockHttpServletResponse(), throttle));
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * The health of authentication throttling tells the kind of store, how many records it keeps and how many are
     * locked, and whether failure and capacity throttling are on, and is down when the store cannot be read, which is
     * remembered for a while rather than read again by every check. The records are gauged.
     */
    @Test
    void verifyHealthAndMetrics() {
        val health = Objects.requireNonNull(authenticationThrottlingHealthIndicator.health());
        assertEquals(Status.UP, health.getStatus());
        assertEquals(ConcurrentThrottledSubmissionsStore.class.getSimpleName(), health.getDetails().get("store"));
        assertTrue((Long) health.getDetails().get("records") >= 0);
        assertTrue((Long) health.getDetails().get("locked") >= 0);
        assertEquals(Boolean.TRUE, health.getDetails().get("failureThrottling"));
        assertEquals(Boolean.FALSE, health.getDetails().get("capacityThrottling"));
        assertTrue(meterRegistry.get(AuthenticationThrottlingMetrics.RECORDS).tag("state", "all").gauge().value() >= 0);
        assertTrue(meterRegistry.get(AuthenticationThrottlingMetrics.RECORDS).tag("state", "locked").gauge().value() >= 0);

        val failing = mock(ThrottledSubmissionsStore.class);
        when(failing.count()).thenThrow(new IllegalStateException("unreachable"));
        val statistics = new ThrottledSubmissionsStatistics(new StaticListableBeanFactory(Map.of("store", failing))
            .getBeanProvider(ResolvableType.forClassWithGenerics(ThrottledSubmissionsStore.class, ThrottledSubmission.class)));
        val down = new AuthenticationThrottlingHealthIndicator(statistics, applicationContext.getBean(CasConfigurationProperties.class)).health();
        assertEquals(Status.DOWN, Objects.requireNonNull(down).getStatus());
        assertTrue(Double.isNaN(statistics.getRecords()));
        assertTrue(Double.isNaN(statistics.getLockedRecords()));
        verify(failing).count();
    }

    /**
     * The counts of the store are kept for fifteen seconds and shared by the checks and gauges read in that time, and a
     * store that cannot be read is remembered as such, and the health down, for as long; both are counted again once
     * that time has passed, and a store that can be read again is up.
     */
    @Test
    @SuppressWarnings("unchecked")
    void verifyStatisticsAreKeptForAWhile() {
        val store = (ThrottledSubmissionsStore<ThrottledSubmission>) mock(ThrottledSubmissionsStore.class);
        when(store.count()).thenReturn(5L, 7L).thenThrow(new IllegalStateException("unreachable")).thenReturn(9L);
        when(store.countLocked()).thenReturn(2L);
        val statistics = new ThrottledSubmissionsStatistics(new StaticListableBeanFactory(Map.of("store", store))
            .getBeanProvider(ResolvableType.forClassWithGenerics(ThrottledSubmissionsStore.class, ThrottledSubmission.class)));
        val health = new AuthenticationThrottlingHealthIndicator(statistics, applicationContext.getBean(CasConfigurationProperties.class));
        val start = Instant.now(Clock.systemUTC());
        val at = (LongFunction<Clock>) seconds -> Clock.fixed(start.plusSeconds(seconds), ZoneOffset.UTC);

        statistics.setClock(at.apply(0));
        assertEquals(5, statistics.getRecords());
        assertEquals(2, statistics.getLockedRecords());
        statistics.setClock(at.apply(14));
        assertEquals(5, statistics.getRecords());
        assertEquals(5L, Objects.requireNonNull(health.health()).getDetails().get("records"));
        verify(store, times(1)).count();

        statistics.setClock(at.apply(16));
        assertEquals(7, statistics.getRecords());
        verify(store, times(2)).count();

        statistics.setClock(at.apply(32));
        val down = Objects.requireNonNull(health.health());
        assertEquals(Status.DOWN, down.getStatus());
        assertEquals(IllegalStateException.class.getSimpleName(), down.getDetails().get("error"));
        statistics.setClock(at.apply(46));
        assertTrue(Double.isNaN(statistics.getRecords()));
        assertTrue(Double.isNaN(statistics.getLockedRecords()));
        assertEquals(Status.DOWN, Objects.requireNonNull(health.health()).getStatus());
        verify(store, times(3)).count();

        statistics.setClock(at.apply(48));
        val up = Objects.requireNonNull(health.health());
        assertEquals(Status.UP, up.getStatus());
        assertEquals(9L, up.getDetails().get("records"));
        assertEquals(2L, up.getDetails().get("locked"));
        verify(store, times(4)).count();
    }

    /**
     * A user whose failures turn into a throttle is told by email in the background, once for as long as its locks
     * are remembered however many of its keys lock; a record without a username, or a user without attributes, is not
     * told, and nothing is looked up while no email or SMS settings are defined. A client address that is no IP
     * address, as a request header may carry, is told as unknown, as is the lock of the count of a username from every
     * client address, which names no address, and the values of an HTML email are escaped.
     *
     * @throws Throwable the throwable
     */
    @Test
    void verifyLockedUserIsNotifiedOnce() throws Throwable {
        assertNotNull(applicationContext.getBean("throttledSubmissionNotificationReceiver", ThrottledSubmissionReceiver.class));
        val properties = new CasConfigurationProperties();
        properties.getAuthn().getThrottle().getMail().setFrom("cas@example.org").setSubject("Locked")
            .setText("Locked ${username} from ${clientIpAddress} after ${failures} failures");
        val manager = mock(CommunicationsManager.class);
        when(manager.isMailSenderDefined()).thenReturn(true);
        val person = mock(PersonAttributes.class);
        when(person.getAttributes()).thenReturn(Map.of("mail", List.of("casuser@example.org")));
        val repository = mock(PersonAttributeDao.class);
        when(repository.getPerson("casuser")).thenReturn(person);
        val notifier = new ThrottledSubmissionNotificationReceiver(properties,
            new StaticListableBeanFactory(Map.of("manager", manager)).getBeanProvider(CommunicationsManager.class),
            new StaticListableBeanFactory(Map.of("repository", repository)).getBeanProvider(PersonAttributeDao.class));
        val locked = ThrottledSubmission.builder().key("10.50.0.1;casuser").username("casuser").clientIpAddress("10.50.0.1")
            .failures(3).value(ZonedDateTime.now(ZoneOffset.UTC)).expiration(ZonedDateTime.now(ZoneOffset.UTC).plusMinutes(1)).build();
        notifier.receive(locked);
        notifier.receive(locked.withKey("10.50.0.3;casuser").withClientIpAddress("10.50.0.3"));
        notifier.receive(locked.withKey("10.50.0.1").withUsername(null));
        notifier.receive(locked.withKey("10.50.0.2;nobody").withUsername("nobody"));
        verify(manager, timeout(5000)).email(argThat(request -> List.of("casuser@example.org").equals(request.getRecipients())
            && Strings.CS.equals(request.getBody(), "Locked casuser from 10.50.0.1 after 3 failures")));
        verify(repository, timeout(5000)).getPerson("nobody");
        verify(manager, after(500).times(1)).email(any());
        verify(repository, times(1)).getPerson("casuser");

        val silent = mock(PersonAttributeDao.class);
        new ThrottledSubmissionNotificationReceiver(new CasConfigurationProperties(),
            new StaticListableBeanFactory(Map.of("manager", manager)).getBeanProvider(CommunicationsManager.class),
            new StaticListableBeanFactory(Map.of("repository", silent)).getBeanProvider(PersonAttributeDao.class)).receive(locked);
        verify(silent, after(500).never()).getPerson(anyString());

        val accountManager = mock(CommunicationsManager.class);
        when(accountManager.isMailSenderDefined()).thenReturn(true);
        val accountRepository = mock(PersonAttributeDao.class);
        when(accountRepository.getPerson("merry")).thenReturn(person);
        new ThrottledSubmissionNotificationReceiver(properties,
            new StaticListableBeanFactory(Map.of("manager", accountManager)).getBeanProvider(CommunicationsManager.class),
            new StaticListableBeanFactory(Map.of("repository", accountRepository)).getBeanProvider(PersonAttributeDao.class))
            .receive(locked.withKey(ThrottledSubmission.ACCOUNT_KEY_PREFIX + "merry").withUsername("merry").withClientIpAddress(null));
        verify(accountManager, timeout(5000)).email(argThat(request ->
            Strings.CS.equals(request.getBody(), "Locked merry from unknown after 3 failures")));

        val html = new CasConfigurationProperties();
        html.getAuthn().getThrottle().getMail().setFrom("cas@example.org").setSubject("Locked").setHtml(true)
            .setText("<p>${username} from ${clientIpAddress} at ${endpoint}</p>");
        new ThrottledSubmissionNotificationReceiver(html,
            new StaticListableBeanFactory(Map.of("manager", manager)).getBeanProvider(CommunicationsManager.class),
            new StaticListableBeanFactory(Map.of("repository", repository)).getBeanProvider(PersonAttributeDao.class))
            .receive(locked.withClientIpAddress("account suspended, see https://example.net").withEndpoint("/cas/<b>login</b>"));
        verify(manager, timeout(5000)).email(argThat(request -> Strings.CS.equals(request.getBody(),
            "<p>casuser from unknown at /cas/&lt;b&gt;login&lt;/b&gt;</p>")));
    }

    /**
     * A username that carries more than the account whose password the login checks, such as a surrogate login, counts
     * against that account, as the resolvers of the throttling plan tell: changing the rest of the username starts no
     * fresh count, and the failure is confirmed by the account that failed.
     */
    @Test
    void verifyResolvedUsernameCountsAgainstAccount() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val address = "10.95.0.1";
            val request = newRequest(address);
            request.addParameter(CasProtocolConstants.PARAMETER_USERNAME, "anyone+gimli");
            ThrottledSubmissionHandlerInterceptor.markFailedUsernames(request, List.of("gimli"));
            assertTrue(throttle.preHandle(request, new MockHttpServletResponse(), throttle));
            throttle.afterCompletion(request, newResponse(401), throttle, null);
            assertEquals(1, Objects.requireNonNull(throttleSubmissionStore.get(address + ";gimli")).getFailures());
            assertEquals(1, Objects.requireNonNull(throttleSubmissionStore.get(ThrottledSubmission.ACCOUNT_KEY_PREFIX + "gimli")).getFailures());
            assertFalse(throttleSubmissionStore.contains(ThrottledSubmission.UNCONFIRMED_KEY_PREFIX + address));

            val throttled = new MockHttpServletResponse();
            val rotated = newRequest(address);
            rotated.addParameter(CasProtocolConstants.PARAMETER_USERNAME, "someone-else+gimli");
            assertFalse(throttle.preHandle(rotated, throttled, throttle));
            assertEquals(429, throttled.getStatus());
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * Attempts of a client address alone at an endpoint other than the login flow, such as token requests of OAuth
     * clients, are held back at the threshold, however many arrive together, until a request from the address showed a
     * valid client or token credential on this node: a sign-in from the address earns nothing. From then on everyone
     * behind the address shares a multiple of the threshold, the address concurrency factor, which still caps a burst,
     * until a failure of the address alone ends it. Attempts of the login flow that name no username, such as
     * multifactor token submissions, are held back at the threshold whatever the address showed before.
     */
    @Test
    void verifyAddressAttemptsInProgressAreCappedByConcurrencyFactor() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val address = "10.93.%s.%s".formatted(RandomUtils.nextInt(1, 255), RandomUtils.nextInt(1, 255));
            assertCappedAtThreshold(newRequest(address), newRequest(address));

            val login = newRequest(address);
            login.addParameter(CasProtocolConstants.PARAMETER_USERNAME, "faramir");
            assertTrue(throttle.preHandle(login, new MockHttpServletResponse(), throttle));
            completeAuthentication(login, "faramir");
            assertCappedAtThreshold(newRequest(address), newRequest(address));

            val client = newRequest(address);
            assertTrue(throttle.preHandle(client, new MockHttpServletResponse(), throttle));
            ThrottledSubmissionHandlerInterceptor.markClientAuthenticationSuccess(client);
            throttle.afterCompletion(client, newResponse(200), throttle, null);
            assertCappedByConcurrencyFactor(address);
            assertCappedAtThreshold(newLoginFlowRequest(address), newLoginFlowRequest(address));

            val failing = newRequest(address);
            assertTrue(throttle.preHandle(failing, new MockHttpServletResponse(), throttle));
            ThrottledSubmissionHandlerInterceptor.markClientAuthenticationSuccess(failing);
            throttle.afterCompletion(failing, newResponse(401), throttle, null);
            throttleSubmissionStore.remove(address);
            assertCappedAtThreshold(newRequest(address), newRequest(address));

            assertEquals(3, AbstractInMemoryThrottledSubmissionHandlerInterceptorAdapter.getConcurrencyCap(3, 0));
            assertEquals(Integer.MAX_VALUE, AbstractInMemoryThrottledSubmissionHandlerInterceptorAdapter.getConcurrencyCap(3, 1_000_000_000));
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * Sign-ins of different users from one client address, as behind a network that shares an address, share the count
     * of the address for failures whose username was not what failed, which holds back their attempts in progress only
     * at the threshold times the address concurrency factor, whether or not anyone signed in from the address before;
     * each username's own key holds back the guesses against that account at the threshold.
     */
    @Test
    void verifySignInsOfAnAddressShareConcurrencyFactor() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val address = "10.99.%s.%s".formatted(RandomUtils.nextInt(1, 255), RandomUtils.nextInt(1, 255));
            val signIns = IntStream.range(0, 3).mapToObj(index -> newSignInRequest(address, "user" + index)).toList();
            signIns.forEach(signIn -> assertTrue(throttle.preHandle(signIn, new MockHttpServletResponse(), throttle)));
            val unconfirmed = ThrottledSubmission.UNCONFIRMED_KEY_PREFIX + address;
            assertEquals(3, Objects.requireNonNull(throttleSubmissionStore.get(unconfirmed)).getPending());
            assertFalse(throttle.preHandle(newSignInRequest(address, "user3"), new MockHttpServletResponse(), throttle));
            signIns.forEach(signIn -> throttle.afterCompletion(signIn, newResponse(200), throttle, null));
            assertNull(throttleSubmissionStore.get(unconfirmed));
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    private static MockHttpServletRequest newSignInRequest(final String address, final String username) {
        val request = newRequest(address);
        request.addParameter(CasProtocolConstants.PARAMETER_USERNAME, username);
        return request;
    }

    private static MockHttpServletRequest newLoginFlowRequest(final String address) {
        val request = newRequest(address);
        request.setRequestURI("/cas/login");
        request.setServletPath("/login");
        return request;
    }

    private void assertCappedAtThreshold(final MockHttpServletRequest first, final MockHttpServletRequest second) {
        assertTrue(throttle.preHandle(first, new MockHttpServletResponse(), throttle));
        val refused = new MockHttpServletResponse();
        assertFalse(throttle.preHandle(second, refused, throttle));
        assertEquals(429, refused.getStatus());
        throttle.afterCompletion(first, newResponse(200), throttle, null);
        assertNull(throttleSubmissionStore.get(first.getRemoteAddr()));
    }

    private void assertCappedByConcurrencyFactor(final String address) {
        val attempts = IntStream.range(0, 3).mapToObj(_ -> newRequest(address)).toList();
        attempts.forEach(attempt -> assertTrue(throttle.preHandle(attempt, new MockHttpServletResponse(), throttle)));
        assertEquals(3, Objects.requireNonNull(throttleSubmissionStore.get(address)).getPending());
        val refused = new MockHttpServletResponse();
        assertFalse(throttle.preHandle(newRequest(address), refused, throttle));
        assertEquals(429, refused.getStatus());
        assertNull(Objects.requireNonNull(throttleSubmissionStore.get(address)).getExpiration());
        attempts.forEach(attempt -> throttle.afterCompletion(attempt, newResponse(200), throttle, null));
        assertNull(throttleSubmissionStore.get(address));
    }

    /**
     * Failures of a username from different client addresses count together: once they reach the account threshold, the
     * username is throttled from every address, and told how long to wait, while other usernames are not.
     */
    @Test
    void verifyFailuresOfUsernameCountFromEveryAddress() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val username = "gollum-" + UUID.randomUUID();
            throttle.afterCompletion(newUserRequest("10.91.0.1", username), newResponse(401), throttle, null);
            throttle.afterCompletion(newUserRequest("10.91.0.2", username), newResponse(401), throttle, null);
            val account = Objects.requireNonNull(throttleSubmissionStore.get(ThrottledSubmission.ACCOUNT_KEY_PREFIX + username));
            assertEquals(2, account.getFailures());
            assertNull(account.getClientIpAddress());
            val elsewhere = new MockHttpServletResponse();
            assertFalse(throttle.preHandle(newUserRequest("10.91.0.3", username), elsewhere, throttle));
            assertEquals(429, elsewhere.getStatus());
            assertTrue(Long.parseLong(Objects.requireNonNull(elsewhere.getHeader(HttpHeaders.RETRY_AFTER))) > 30);
            assertTrue(throttle.preHandle(newUserRequest("10.91.0.3", "someone-" + username), new MockHttpServletResponse(), throttle));
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * An endpoint that checks HTTP Basic credentials on its own, such as SAML2 ECP or Heimdall, names their username
     * through its filter of the throttling plan: its failures count under the client address and that username, and for
     * the username from every address, which then throttles it from another address, while a request without Basic
     * credentials to the same endpoint counts for its client address alone.
     */
    @Test
    void verifyBasicCredentialsOfEndpointNameTheUsername() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val username = "deagol-" + UUID.randomUUID();
            for (val address : List.of("10.97.0.1", "10.97.0.2")) {
                val request = newBasicRequest(address, username);
                ThrottledSubmissionHandlerInterceptor.markFailedUsernames(request, List.of(username));
                assertTrue(throttle.preHandle(request, new MockHttpServletResponse(), throttle));
                throttle.afterCompletion(request, newResponse(401), throttle, null);
            }
            val usernameKey = ThrottledRequestFilter.usernameKey(username);
            assertEquals(1, throttleSubmissionStore.find(usernameKey, "10.97.0.1").count());
            val account = Objects.requireNonNull(throttleSubmissionStore.get(ThrottledSubmission.ACCOUNT_KEY_PREFIX + username));
            assertEquals(2, account.getFailures());
            val elsewhere = new MockHttpServletResponse();
            assertFalse(throttle.preHandle(newBasicRequest("10.97.0.3", username), elsewhere, throttle));
            assertEquals(429, elsewhere.getStatus());

            val anonymous = newRequest("10.97.0.4");
            anonymous.setRequestURI(BASIC_ENDPOINT);
            assertTrue(throttle.preHandle(anonymous, new MockHttpServletResponse(), throttle));
            throttle.afterCompletion(anonymous, newResponse(401), throttle, null);
            assertEquals(1, Objects.requireNonNull(throttleSubmissionStore.get("10.97.0.4")).getFailures());
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * An endpoint that checks the secret of a client application, such as the AuthZEN endpoints of Heimdall, names the
     * client id through its filter of the throttling plan and says it is not an account: its failures count under the
     * client address and the client id, which throttles the client from that address, but never for the client id from
     * every address, so that failures from many addresses, far more than the account threshold, do not lock the client
     * out from another address.
     */
    @Test
    void verifyClientIdIsNotCountedFromEveryAddress() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val clientId = "pep-" + UUID.randomUUID();
            for (var i = 1; i <= 12; i++) {
                val request = newBasicRequest("10.98.0." + i, clientId, CLIENT_ENDPOINT);
                ThrottledSubmissionHandlerInterceptor.markFailedUsernames(request, List.of(clientId));
                assertTrue(throttle.preHandle(request, new MockHttpServletResponse(), throttle));
                throttle.afterCompletion(request, newResponse(401), throttle, null);
            }
            assertNull(throttleSubmissionStore.get(ThrottledSubmission.ACCOUNT_KEY_PREFIX + clientId));
            assertEquals(1, throttleSubmissionStore.find(ThrottledRequestFilter.usernameKey(clientId), "10.98.0.1").count());
            assertTrue(throttle.preHandle(newBasicRequest("10.98.1.1", clientId, CLIENT_ENDPOINT), new MockHttpServletResponse(), throttle));
            val again = new MockHttpServletResponse();
            assertFalse(throttle.preHandle(newBasicRequest("10.98.0.1", clientId, CLIENT_ENDPOINT), again, throttle));
            assertEquals(429, again.getStatus());
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    private static MockHttpServletRequest newBasicRequest(final String address, final String username) {
        return newBasicRequest(address, username, BASIC_ENDPOINT);
    }

    private static MockHttpServletRequest newBasicRequest(final String address, final String username, final String endpoint) {
        val request = newRequest(address);
        request.setRequestURI(endpoint);
        request.addHeader(HttpHeaders.AUTHORIZATION, "Basic " + EncodingUtils.encodeBase64(username + ":guess"));
        return request;
    }

    /**
     * Failures of a username from every client address that reach the account threshold lock the count of the username
     * once in its window, until the window closes: the receivers get the locked count, which carries the username and no
     * client address, once however many addresses are refused, the lock is counted, and the client still waits until
     * the window closes.
     */
    @Test
    void verifyAccountThrottleLocksOncePerWindow() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val username = "smeagol-" + UUID.randomUUID();
            val accountKey = ThrottledSubmission.ACCOUNT_KEY_PREFIX + username;
            throttle.afterCompletion(newUserRequest("10.96.0.1", username), newResponse(401), throttle, null);
            throttle.afterCompletion(newUserRequest("10.96.0.2", username), newResponse(401), throttle, null);
            val counted = Objects.requireNonNull(throttleSubmissionStore.get(accountKey));
            assertNull(counted.getExpiration());
            val locksBefore = counted(AuthenticationThrottlingMetrics.LOCKS);
            for (var address = 3; address < 6; address++) {
                val refused = new MockHttpServletResponse();
                assertFalse(throttle.preHandle(newUserRequest("10.96.0." + address, username), refused, throttle));
                assertEquals(429, refused.getStatus());
                assertTrue(Long.parseLong(Objects.requireNonNull(refused.getHeader(HttpHeaders.RETRY_AFTER))) > 30);
            }
            assertEquals(1, receiver.countFor(accountKey));
            val locked = Objects.requireNonNull(receiver.lastFor(accountKey));
            assertEquals(username, locked.getUsername());
            assertNull(locked.getClientIpAddress());
            assertEquals(1, locked.getLocks());
            val windowEnd = ThrottledSubmissionsStore.getWindowEnd(counted, Duration.ofMinutes(15));
            assertEquals(windowEnd, locked.getExpiration().toInstant());
            assertEquals(windowEnd, Objects.requireNonNull(throttleSubmissionStore.get(accountKey)).getExpiration().toInstant());
            assertTrue(counted(AuthenticationThrottlingMetrics.LOCKS) - locksBefore >= 1);
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * Complete the request as one whose authentication of the given principal succeeded: the authentication event is
     * published while the request is in progress, and the request then completes.
     *
     * @param request   the request
     * @param principal the authenticated principal
     */
    private void completeAuthentication(final MockHttpServletRequest request, final String principal) {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            applicationContext.publishEvent(new CasAuthenticationTransactionCompletedEvent(this,
                CoreAuthenticationTestUtils.getAuthentication(principal), ClientInfo.from(request)));
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
        assertTrue(ThrottledSubmissionHandlerInterceptor.getAuthenticatedUsernames(request).contains(principal));
        throttle.afterCompletion(request, newResponse(200), throttle, null);
    }

    @Test
    void verifyMarkedFailureIsRecorded() {
        val address = "10.30.0.1";
        val request = newRequest(address);
        ThrottledSubmissionHandlerInterceptor.markAuthenticationFailure(request);
        assertTrue(ThrottledSubmissionHandlerInterceptor.isAuthenticationFailure(request));
        throttle.afterCompletion(request, newResponse(500), throttle, null);
        assertTrue(throttleSubmissionStore.contains(address));
    }

    @TestConfiguration(value = "ReceiverTestConfiguration", proxyBeanMethods = false)
    static class ReceiverTestConfiguration {
        @Bean
        public RecordingThrottledSubmissionReceiver recordingThrottledSubmissionReceiver() {
            return new RecordingThrottledSubmissionReceiver();
        }

        @Bean
        public ThrottledSubmissionReceiver<ThrottledSubmission> failingThrottledSubmissionReceiver() {
            return new FailingThrottledSubmissionReceiver();
        }

        @Bean
        public AuthenticationThrottlingExecutionPlanConfigurer basicEndpointThrottlingExecutionPlanConfigurer() {
            return plan -> plan.registerAuthenticationThrottleFilter(
                ThrottledRequestFilter.httpBasic(request -> Strings.CS.endsWith(request.getRequestURI(), BASIC_ENDPOINT)));
        }

        @Bean
        public AuthenticationThrottlingExecutionPlanConfigurer clientEndpointThrottlingExecutionPlanConfigurer() {
            val basic = ThrottledRequestFilter.httpBasic(request -> Strings.CS.endsWith(request.getRequestURI(), CLIENT_ENDPOINT));
            return plan -> plan.registerAuthenticationThrottleFilter(new ThrottledRequestFilter() {
                @Override
                public boolean supports(final HttpServletRequest request, final HttpServletResponse response) {
                    return basic.supports(request, response);
                }

                @Override
                public @Nullable String getUsername(final HttpServletRequest request) {
                    return basic.getUsername(request);
                }

                @Override
                public boolean isAccountUsername(final HttpServletRequest request) {
                    return false;
                }
            });
        }

        @Bean
        public AuthenticationThrottlingExecutionPlanConfigurer usernameResolvingThrottlingExecutionPlanConfigurer() {
            return plan -> plan.registerUsernameResolver((_, username) -> Strings.CS.contains(username, "+")
                ? StringUtils.substringAfter(username, "+")
                : username);
        }

        @Bean
        public MockAuditTrailManager throttleAuditTrailManager() {
            return new MockAuditTrailManager();
        }

        @Bean
        public AuditTrailExecutionPlanConfigurer throttleAuditTrailExecutionPlanConfigurer(
            @Qualifier("throttleAuditTrailManager")
            final MockAuditTrailManager throttleAuditTrailManager) {
            return plan -> plan.registerAuditTrailManager(throttleAuditTrailManager);
        }
    }

    static class FailingThrottledSubmissionReceiver implements ThrottledSubmissionReceiver<ThrottledSubmission>, Ordered {
        @Override
        public void receive(final ThrottledSubmission submission) throws Exception {
            throw new IllegalStateException("Directory is unavailable");
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }
    }

    static class RecordingThrottledSubmissionReceiver implements ThrottledSubmissionReceiver<ThrottledSubmission> {
        private final Queue<ThrottledSubmission> submissions = new ConcurrentLinkedQueue<>();

        @Override
        public void receive(final ThrottledSubmission submission) {
            submissions.add(submission);
        }

        long countFor(final String key) {
            return submissions.stream().filter(submission -> key.equals(submission.getKey())).count();
        }

        ThrottledSubmission lastFor(final String key) {
            return submissions.stream().filter(submission -> key.equals(submission.getKey())).reduce((_, last) -> last).orElse(null);
        }
    }
}
