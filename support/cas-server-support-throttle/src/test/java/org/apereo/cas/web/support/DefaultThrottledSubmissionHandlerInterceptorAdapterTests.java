package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.CasProtocolConstants;
import org.apereo.cas.audit.AuditTrailExecutionPlan;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.throttle.AbstractThrottledSubmissionHandlerInterceptorAdapter;
import org.apereo.cas.throttle.AuthenticationThrottlingExecutionPlan;
import org.apereo.cas.throttle.AuthenticationThrottlingExecutionPlanConfigurer;
import org.apereo.cas.throttle.ConcurrentThrottledSubmissionsStore;
import org.apereo.cas.throttle.DefaultAuthenticationThrottlingExecutionPlan;
import org.apereo.cas.throttle.DefaultThrottledSubmissionHandlerInterceptorAdapter;
import org.apereo.cas.throttle.ThrottledRequestExecutor;
import org.apereo.cas.throttle.ThrottledRequestFilter;
import org.apereo.cas.throttle.ThrottledRequestResponseHandler;
import org.apereo.cas.throttle.ThrottledSubmissionHandlerConfigurationContext;
import lombok.Getter;
import lombok.val;
import org.apache.hc.core5.http.HttpStatus;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.config.TaskManagementConfigUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit test for {@link DefaultThrottledSubmissionHandlerInterceptorAdapter}.
 *
 * @author Marvin S. Addison
 * @since 3.0.0
 */

@Tag("AuthenticationThrottling")
@ExtendWith(CasTestExtension.class)
class DefaultThrottledSubmissionHandlerInterceptorAdapterTests {

    /**
     * A submission that the cleaner removes while a request is being checked counts as none, instead of failing the
     * request: the store reports the key, but the submission is gone by the time it is read.
     */
    @Test
    @SuppressWarnings("unchecked")
    void verifySubmissionRemovedWhileChecked() {
        val store = (ThrottledSubmissionsStore<ThrottledSubmission>) mock(ThrottledSubmissionsStore.class);
        when(store.contains(anyString())).thenReturn(true);
        when(store.get(anyString())).thenReturn(null);
        val casProperties = new CasConfigurationProperties();
        casProperties.getAuthn().getThrottle().getFailure().setThreshold(3).setRangeSeconds(3);
        val previous = ClientInfoHolder.getClientInfo();
        try (val applicationContext = new StaticApplicationContext()) {
            applicationContext.refresh();
            val context = ThrottledSubmissionHandlerConfigurationContext.builder()
                .casProperties(casProperties)
                .applicationContext(applicationContext)
                .throttledSubmissionStore(store)
                .build();
            val adapter = new DefaultThrottledSubmissionHandlerInterceptorAdapter(context);
            adapter.afterPropertiesSet();
            val request = new MockHttpServletRequest(HttpMethod.POST.name(), "/cas/login");
            request.setRemoteAddr("10.60.0.1");
            ClientInfoHolder.setClientInfo(ClientInfo.from(request));
            assertFalse(adapter.exceedsThreshold(request));
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * A request that read a failure before a concurrent request throttled it does not hand the submission to the
     * receivers again: the store finds the key already locked when this request tries to lock it. The client is still
     * told to wait for the lock window, which outlasts the wait the failure rate asks for. The failure window is long enough
     * that the failure still throttles however slowly the test gets to the request.
     */
    @Test
    @SuppressWarnings("unchecked")
    void verifyReceiversSkipFailureThrottledConcurrently() {
        val store = (ThrottledSubmissionsStore<ThrottledSubmission>) mock(ThrottledSubmissionsStore.class);
        val failure = ThrottledSubmission.builder().id(UUID.randomUUID().toString()).key("10.60.0.3").failures(3).build();
        when(store.get(anyString())).thenReturn(failure);
        when(store.lock(any(), any())).thenReturn(null);
        val casProperties = new CasConfigurationProperties();
        casProperties.getAuthn().getThrottle().getFailure().setThreshold(3).setRangeSeconds(30).setThrottleWindowSeconds("PT60S");
        val plan = new DefaultAuthenticationThrottlingExecutionPlan().registerAuthenticationThrottleFilter(ThrottledRequestFilter.httpPost());
        val provider = (ObjectProvider<AuthenticationThrottlingExecutionPlan>) mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(plan);
        val receiver = (ThrottledSubmissionReceiver<ThrottledSubmission>) mock(ThrottledSubmissionReceiver.class);
        val previous = ClientInfoHolder.getClientInfo();
        try (val applicationContext = new StaticApplicationContext()) {
            applicationContext.getBeanFactory().registerSingleton("throttledSubmissionReceiver", receiver);
            applicationContext.refresh();
            val context = ThrottledSubmissionHandlerConfigurationContext.builder()
                .casProperties(casProperties)
                .applicationContext(applicationContext)
                .throttledSubmissionStore(store)
                .authenticationThrottlingExecutionPlan(provider)
                .auditTrailExecutionPlan(mock(AuditTrailExecutionPlan.class))
                .throttledRequestResponseHandler(mock(ThrottledRequestResponseHandler.class))
                .build();
            val adapter = new DefaultThrottledSubmissionHandlerInterceptorAdapter(context);
            adapter.afterPropertiesSet();
            val request = new MockHttpServletRequest(HttpMethod.POST.name(), "/cas/login");
            request.setRemoteAddr("10.60.0.3");
            ClientInfoHolder.setClientInfo(ClientInfo.from(request));
            val response = new MockHttpServletResponse();
            assertFalse(adapter.preHandle(request, response, new Object()));
            verify(store).lock(eq(failure), any(ZonedDateTime.class));
            verifyNoInteractions(receiver);
            val retryAfter = Long.parseLong(Objects.requireNonNull(response.getHeader(HttpHeaders.RETRY_AFTER)));
            assertTrue(retryAfter >= 59 && retryAfter <= 60, () -> "Retry-After is " + retryAfter);
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * Without a lock window, failures that reach the threshold still lock the key once, so that the receivers run and
     * the lock is counted, but the store is not written again for every refused request: the closed lock is left as it
     * is, and the client waits for the window of its failures.
     */
    @Test
    @SuppressWarnings("unchecked")
    void verifyZeroLockWindowLocksOnce() throws Exception {
        val casProperties = new CasConfigurationProperties();
        casProperties.getAuthn().getThrottle().getFailure().setThreshold(3).setRangeSeconds(30);
        val store = spy(new ConcurrentThrottledSubmissionsStore(casProperties));
        val address = "10.60.0.5";
        store.put(ThrottledSubmission.builder().id(UUID.randomUUID().toString()).key(address).clientIpAddress(address).failures(3).build());
        val plan = new DefaultAuthenticationThrottlingExecutionPlan().registerAuthenticationThrottleFilter(ThrottledRequestFilter.httpPost());
        val provider = (ObjectProvider<AuthenticationThrottlingExecutionPlan>) mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(plan);
        val receiver = (ThrottledSubmissionReceiver<ThrottledSubmission>) mock(ThrottledSubmissionReceiver.class);
        val previous = ClientInfoHolder.getClientInfo();
        try (val applicationContext = new StaticApplicationContext()) {
            applicationContext.getBeanFactory().registerSingleton("throttledSubmissionReceiver", receiver);
            applicationContext.refresh();
            val context = ThrottledSubmissionHandlerConfigurationContext.builder()
                .casProperties(casProperties)
                .applicationContext(applicationContext)
                .throttledSubmissionStore(store)
                .authenticationThrottlingExecutionPlan(provider)
                .auditTrailExecutionPlan(mock(AuditTrailExecutionPlan.class))
                .throttledRequestResponseHandler(mock(ThrottledRequestResponseHandler.class))
                .build();
            val adapter = new DefaultThrottledSubmissionHandlerInterceptorAdapter(context);
            adapter.afterPropertiesSet();
            for (var attempt = 0; attempt < 3; attempt++) {
                val request = new MockHttpServletRequest(HttpMethod.POST.name(), "/cas/login");
                request.setRemoteAddr(address);
                ClientInfoHolder.setClientInfo(ClientInfo.from(request));
                val response = new MockHttpServletResponse();
                assertFalse(adapter.preHandle(request, response, new Object()));
                val retryAfter = Long.parseLong(Objects.requireNonNull(response.getHeader(HttpHeaders.RETRY_AFTER)));
                assertTrue(retryAfter >= 29 && retryAfter <= 30, () -> "Retry-After is " + retryAfter);
            }
            verify(store, times(1)).lock(any(), any());
            verify(receiver, times(1)).receive(any());
            val locked = Objects.requireNonNull(store.get(address));
            assertEquals(1, locked.getLocks());
            assertFalse(locked.isStillInExpirationWindow());
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * A key locked before, while its locks are remembered, is locked for longer each time: the lock window doubles with
     * every earlier lock, up to the maximum lock window, and the client is told to wait as long.
     */
    @Test
    @SuppressWarnings("unchecked")
    void verifyLockGrowsWithEarlierLocks() {
        val casProperties = new CasConfigurationProperties();
        casProperties.getAuthn().getThrottle().getFailure().setThreshold(3).setRangeSeconds(3).setThrottleWindowSeconds("PT60S");
        for (val expected : Map.of(0, 60L, 2, 240L, 10, 3600L).entrySet()) {
            val store = (ThrottledSubmissionsStore<ThrottledSubmission>) mock(ThrottledSubmissionsStore.class);
            val failure = ThrottledSubmission.builder().id(UUID.randomUUID().toString()).key("10.60.0.4")
                .failures(3).locks(expected.getKey()).build();
            when(store.get(anyString())).thenReturn(failure);
            when(store.lock(any(), any())).thenAnswer(invocation -> failure.withExpiration(invocation.getArgument(1)));
            val plan = new DefaultAuthenticationThrottlingExecutionPlan().registerAuthenticationThrottleFilter(ThrottledRequestFilter.httpPost());
            val provider = (ObjectProvider<AuthenticationThrottlingExecutionPlan>) mock(ObjectProvider.class);
            when(provider.getObject()).thenReturn(plan);
            val previous = ClientInfoHolder.getClientInfo();
            try (val applicationContext = new StaticApplicationContext()) {
                applicationContext.refresh();
                val context = ThrottledSubmissionHandlerConfigurationContext.builder()
                    .casProperties(casProperties)
                    .applicationContext(applicationContext)
                    .throttledSubmissionStore(store)
                    .authenticationThrottlingExecutionPlan(provider)
                    .auditTrailExecutionPlan(mock(AuditTrailExecutionPlan.class))
                    .throttledRequestResponseHandler(mock(ThrottledRequestResponseHandler.class))
                    .build();
                val adapter = new DefaultThrottledSubmissionHandlerInterceptorAdapter(context);
                adapter.afterPropertiesSet();
                val request = new MockHttpServletRequest(HttpMethod.POST.name(), "/cas/login");
                request.setRemoteAddr("10.60.0.4");
                ClientInfoHolder.setClientInfo(ClientInfo.from(request));
                val response = new MockHttpServletResponse();
                assertFalse(adapter.preHandle(request, response, new Object()));
                val lockedUntil = ArgumentCaptor.forClass(ZonedDateTime.class);
                verify(store).lock(eq(failure), lockedUntil.capture());
                val window = Duration.between(ZonedDateTime.now(ZoneOffset.UTC), lockedUntil.getValue()).toSeconds();
                assertTrue(Math.abs(expected.getValue() - window) <= 1, () -> "Lock window is " + window + " seconds");
                val retryAfter = Long.parseLong(Objects.requireNonNull(response.getHeader(HttpHeaders.RETRY_AFTER)));
                assertTrue(Math.abs(expected.getValue() - retryAfter) <= 1, () -> "Retry-After is " + retryAfter);
            } finally {
                ClientInfoHolder.setClientInfo(previous);
            }
        }
    }

    /**
     * The summary logged when the throttle starts says what throttling does: the failure settings, where failed attempts
     * are kept and whether they expire on their own, what the key is made of and how often cleanup runs; a store that
     * relies on a cleanup that is turned off is called out.
     */
    @Test
    @SuppressWarnings("unchecked")
    void verifyThrottlingSummary() {
        val casProperties = new CasConfigurationProperties();
        casProperties.getAuthn().getThrottle().getFailure().setThreshold(3).setRangeSeconds(10).setThrottleWindowSeconds("PT5M");
        casProperties.getAuthn().getThrottle().getCore().setHeaderName("X-Throttle");
        casProperties.getAuthn().getThrottle().getSchedule().setEnabled(false);
        try (val applicationContext = new StaticApplicationContext()) {
            applicationContext.refresh();
            val contextBuilder = ThrottledSubmissionHandlerConfigurationContext.builder()
                .casProperties(casProperties)
                .applicationContext(applicationContext);
            val database = new DefaultThrottledSubmissionHandlerInterceptorAdapter(contextBuilder
                .throttledSubmissionStore(mock(ThrottledSubmissionsStore.class)).build());
            val summary = database.getThrottlingSummary();
            assertTrue(summary.contains("failure throttling [on] with a threshold of [3] failures in [10] seconds"), summary);
            assertTrue(summary.contains("lock window of [PT5M]"), summary);
            assertTrue(summary.contains("capacity throttling [off]"), summary);
            assertTrue(summary.contains("which removes them only when cleanup runs"), summary);
            assertTrue(summary.contains("keyed on the client address, username and header [X-Throttle]"), summary);
            assertTrue(summary.endsWith("scheduled cleanup [off]"), summary);
            assertDoesNotThrow(database::afterPropertiesSet);

            val memory = new DefaultThrottledSubmissionHandlerInterceptorAdapter(contextBuilder
                .throttledSubmissionStore(new ConcurrentThrottledSubmissionsStore(casProperties)).build());
            assertTrue(memory.getThrottlingSummary().contains("kept in [ConcurrentThrottledSubmissionsStore], which expires them on its own"),
                memory::getThrottlingSummary);
        }
    }

    /**
     * The client address and the value of the throttle header take at most a fixed number of characters of the key,
     * whatever their length, so that keys stay small.
     */
    @Test
    void verifyKeyComponentsAreCapped() {
        val casProperties = new CasConfigurationProperties();
        casProperties.getAuthn().getThrottle().getFailure().setThreshold(1).setRangeSeconds(1);
        casProperties.getAuthn().getThrottle().getCore().setHeaderName("X-Throttle");
        val previous = ClientInfoHolder.getClientInfo();
        try (val applicationContext = new StaticApplicationContext()) {
            applicationContext.refresh();
            val context = ThrottledSubmissionHandlerConfigurationContext.builder()
                .casProperties(casProperties)
                .applicationContext(applicationContext)
                .throttledSubmissionStore(new ConcurrentThrottledSubmissionsStore(casProperties))
                .build();
            val adapter = new DefaultThrottledSubmissionHandlerInterceptorAdapter(context);
            val request = new MockHttpServletRequest(HttpMethod.POST.name(), "/cas/login");
            request.setRemoteAddr("10.60.0.6-" + "a".repeat(5_000));
            request.addHeader("X-Throttle", "B".repeat(5_000));
            request.addParameter("username", "casuser");
            ClientInfoHolder.setClientInfo(ClientInfo.from(request));
            val key = adapter.constructKey(request);
            assertEquals(256 + ";casuser;".length() + 256, key.length());
            assertTrue(key.endsWith(';' + "b".repeat(256)));
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * Requests turned away for capacity are audited once per client address within the audit interval, rather than
     * once each, while another address is audited on its own.
     */
    @Test
    @SuppressWarnings("unchecked")
    void verifyCapacityThrottlesAuditedOncePerAddress() {
        val casProperties = new CasConfigurationProperties();
        val plan = new DefaultAuthenticationThrottlingExecutionPlan().registerAuthenticationThrottleFilter(ThrottledRequestFilter.httpPost());
        val provider = (ObjectProvider<AuthenticationThrottlingExecutionPlan>) mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(plan);
        val executor = mock(ThrottledRequestExecutor.class);
        when(executor.throttle(any(), any())).thenReturn(true);
        val auditTrailExecutionPlan = mock(AuditTrailExecutionPlan.class);
        val previous = ClientInfoHolder.getClientInfo();
        try (val applicationContext = new StaticApplicationContext()) {
            applicationContext.refresh();
            val context = ThrottledSubmissionHandlerConfigurationContext.builder()
                .casProperties(casProperties)
                .applicationContext(applicationContext)
                .throttledSubmissionStore(mock(ThrottledSubmissionsStore.class))
                .authenticationThrottlingExecutionPlan(provider)
                .throttledRequestExecutor(executor)
                .auditTrailExecutionPlan(auditTrailExecutionPlan)
                .throttledRequestResponseHandler(mock(ThrottledRequestResponseHandler.class))
                .build();
            val adapter = new DefaultThrottledSubmissionHandlerInterceptorAdapter(context);
            adapter.afterPropertiesSet();
            for (val address : List.of("10.60.0.4", "10.60.0.4", "10.60.0.4", "10.60.0.5")) {
                val request = new MockHttpServletRequest(HttpMethod.POST.name(), "/cas/login");
                request.setRemoteAddr(address);
                request.addParameter("username", UUID.randomUUID().toString());
                ClientInfoHolder.setClientInfo(ClientInfo.from(request));
                assertFalse(adapter.preHandle(request, new MockHttpServletResponse(), new Object()));
            }
            verify(auditTrailExecutionPlan, times(2)).record(any());
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * The throttle asks the plan the provider resolves for each request whether to throttle it, so that a plan rebuilt
     * by a configuration refresh takes over at once.
     */
    @Test
    @SuppressWarnings("unchecked")
    void verifyRequestFilterFollowsCurrentPlan() {
        val store = (ThrottledSubmissionsStore<ThrottledSubmission>) mock(ThrottledSubmissionsStore.class);
        when(store.reserve(any(), anyInt())).thenReturn(true);
        val casProperties = new CasConfigurationProperties();
        casProperties.getAuthn().getThrottle().getFailure().setThreshold(3).setRangeSeconds(3);
        val plans = new ArrayDeque<AuthenticationThrottlingExecutionPlan>(List.of(
            new DefaultAuthenticationThrottlingExecutionPlan(),
            new DefaultAuthenticationThrottlingExecutionPlan().registerAuthenticationThrottleFilter(ThrottledRequestFilter.httpPost())));
        val provider = (ObjectProvider<AuthenticationThrottlingExecutionPlan>) mock(ObjectProvider.class);
        when(provider.getObject()).thenAnswer(_ -> plans.size() > 1 ? plans.poll() : plans.peek());
        val previous = ClientInfoHolder.getClientInfo();
        try (val applicationContext = new StaticApplicationContext()) {
            applicationContext.refresh();
            val context = ThrottledSubmissionHandlerConfigurationContext.builder()
                .casProperties(casProperties)
                .applicationContext(applicationContext)
                .throttledSubmissionStore(store)
                .authenticationThrottlingExecutionPlan(provider)
                .build();
            val adapter = new DefaultThrottledSubmissionHandlerInterceptorAdapter(context);
            adapter.afterPropertiesSet();
            clearInvocations(store);
            val request = new MockHttpServletRequest(HttpMethod.POST.name(), "/cas/login");
            request.setRemoteAddr("10.60.0.2");
            ClientInfoHolder.setClientInfo(ClientInfo.from(request));
            val response = new MockHttpServletResponse();
            assertTrue(adapter.preHandle(request, response, new Object()));
            verifyNoInteractions(store);
            assertTrue(adapter.preHandle(request, response, new Object()));
            verify(store, times(2)).get(anyString());
            verify(provider, times(2)).getObject();
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    /**
     * A failure threshold without its range, or a range without its threshold, is refused rather than throttling
     * after a single failure or being turned off without notice. Defining neither turns failure throttling off.
     */
    @Test
    void verifyHalfConfigurationIsRefused() {
        val casProperties = new CasConfigurationProperties();
        val failure = casProperties.getAuthn().getThrottle().getFailure();
        failure.setThreshold(3);
        assertThrows(IllegalStateException.class,
            () -> AbstractThrottledSubmissionHandlerInterceptorAdapter.verifyFailureThrottlingSettings(casProperties));
        failure.setThreshold(-1).setRangeSeconds(5);
        assertThrows(IllegalStateException.class,
            () -> AbstractThrottledSubmissionHandlerInterceptorAdapter.verifyFailureThrottlingSettings(casProperties));
        failure.setRangeSeconds(-1);
        assertDoesNotThrow(() -> AbstractThrottledSubmissionHandlerInterceptorAdapter.verifyFailureThrottlingSettings(casProperties));
        failure.setThreshold(3).setRangeSeconds(5);
        assertDoesNotThrow(() -> AbstractThrottledSubmissionHandlerInterceptorAdapter.verifyFailureThrottlingSettings(casProperties));
    }

    @Nested
    @EnableScheduling
    @SpringBootTest(classes = BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class,
        properties = {
            "cas.authn.throttle.core.username-parameter=username",
            "cas.authn.throttle.core.header-name=User-Agent",
            "cas.authn.throttle.failure.range-seconds=3",
            "cas.authn.throttle.failure.threshold=3"
        }
    )
    @Getter
    class WithUsername extends BaseThrottledSubmissionHandlerInterceptorAdapterTests {
        @Autowired
        @Qualifier(ThrottledSubmissionHandlerInterceptor.BEAN_NAME)
        private ThrottledSubmissionHandlerInterceptor throttle;
    }

    /**
     * A cron expression schedules the cleanup by itself, in place of the start delay and repeat interval, which a
     * scheduled task cannot have together with a cron expression.
     */
    @Nested
    @EnableScheduling
    @SpringBootTest(classes = BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class,
        properties = {
            "cas.authn.throttle.failure.range-seconds=3",
            "cas.authn.throttle.failure.threshold=3",
            "cas.authn.throttle.schedule.cron-expression=0 0 * * * *"
        })
    class WithCronSchedule {
        @Autowired
        @Qualifier(TaskManagementConfigUtils.SCHEDULED_ANNOTATION_PROCESSOR_BEAN_NAME)
        private ScheduledTaskHolder scheduledTaskHolder;

        @Test
        void verifyCleanupScheduledByCron() {
            assertTrue(scheduledTaskHolder.getScheduledTasks().stream()
                .map(ScheduledTask::getTask)
                .anyMatch(task -> task instanceof final CronTask cronTask && "0 0 * * * *".equals(cronTask.getExpression())));
        }
    }

    /**
     * Capacity throttling applies without failure throttling, and failures are then not tracked. The wait a
     * throttled request is told comes from its bucket, not from failures.
     */
    @Nested
    @SpringBootTest(classes = {
        CapacityThrottlingTestConfiguration.class,
        BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class
    }, properties = "cas.authn.throttle.bucket4j.bandwidth[0].capacity=1")
    class WithCapacityOnly {
        @Autowired
        @Qualifier(ThrottledSubmissionHandlerInterceptor.BEAN_NAME)
        private ThrottledSubmissionHandlerInterceptor throttle;

        @Autowired
        @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
        private ThrottledSubmissionsStore<ThrottledSubmission> throttleSubmissionStore;

        @Test
        void verifyCapacityIsThrottled() {
            val address = "10.50.0.1";
            val request = new MockHttpServletRequest(HttpMethod.POST.name(), "/cas/login");
            request.setRemoteAddr(address);
            request.setLocalAddr(address);
            val previous = ClientInfoHolder.getClientInfo();
            try {
                ClientInfoHolder.setClientInfo(ClientInfo.from(request));
                val response = new MockHttpServletResponse();
                assertFalse(throttle.preHandle(request, response, throttle));
                assertEquals(HttpStatus.SC_TOO_MANY_REQUESTS, response.getStatus());
                assertNull(response.getHeader(HttpHeaders.RETRY_AFTER));

                val failed = new MockHttpServletResponse();
                failed.setStatus(HttpStatus.SC_UNAUTHORIZED);
                throttle.afterCompletion(request, failed, throttle, null);
                assertFalse(throttleSubmissionStore.contains(address));
            } finally {
                ClientInfoHolder.setClientInfo(previous);
            }
        }
    }

    /**
     * Basic authentication checks the credentials of a {@code GET} to the login endpoint, so such a request is
     * throttled when Basic credentials come with it, keyed by their username, and told to wait until its last failure
     * falls out of the failure range.
     */
    @Nested
    @SpringBootTest(classes = {
        BasicLoginThrottlingTestConfiguration.class,
        BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class
    }, properties = {
        "cas.authn.throttle.failure.range-seconds=60",
        "cas.authn.throttle.failure.threshold=1"
    })
    class WithBasicAuthentication {
        @Autowired
        @Qualifier(ThrottledSubmissionHandlerInterceptor.BEAN_NAME)
        private ThrottledSubmissionHandlerInterceptor throttle;

        @Autowired
        @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
        private ThrottledSubmissionsStore<ThrottledSubmission> throttleSubmissionStore;

        @Test
        void verifyBasicLoginByGetIsThrottled() {
            val address = "10.70.0.1";
            val request = new MockHttpServletRequest(HttpMethod.GET.name(), "/cas/login");
            request.setServletPath(CasProtocolConstants.ENDPOINT_LOGIN);
            request.setRemoteAddr(address);
            request.setLocalAddr(address);
            val previous = ClientInfoHolder.getClientInfo();
            try {
                ClientInfoHolder.setClientInfo(ClientInfo.from(request));
                val unclaimed = new MockHttpServletResponse();
                unclaimed.setStatus(HttpStatus.SC_UNAUTHORIZED);
                throttle.afterCompletion(request, unclaimed, throttle, null);
                assertFalse(throttleSubmissionStore.contains(address));

                request.addHeader(HttpHeaders.AUTHORIZATION, "Basic "
                    + Base64.getEncoder().encodeToString("CasUser:badpassword".getBytes(StandardCharsets.UTF_8)));
                assertTrue(throttle.preHandle(request, new MockHttpServletResponse(), throttle));
                ThrottledSubmissionHandlerInterceptor.markFailedUsernames(request, List.of("CasUser"));
                val failed = new MockHttpServletResponse();
                failed.setStatus(HttpStatus.SC_UNAUTHORIZED);
                throttle.afterCompletion(request, failed, throttle, null);
                assertTrue(throttleSubmissionStore.contains(address + ";casuser"));

                val response = new MockHttpServletResponse();
                assertFalse(throttle.preHandle(request, response, throttle));
                assertEquals(HttpStatus.SC_TOO_MANY_REQUESTS, response.getStatus());
                val retryAfter = Long.parseLong(Objects.requireNonNull(response.getHeader(HttpHeaders.RETRY_AFTER)));
                assertTrue(retryAfter >= 1 && retryAfter <= 60);

                request.setParameter(CasProtocolConstants.PARAMETER_USERNAME, "someone-else");
                val renamed = new MockHttpServletResponse();
                assertFalse(throttle.preHandle(request, renamed, throttle));
                assertEquals(HttpStatus.SC_TOO_MANY_REQUESTS, renamed.getStatus());
            } finally {
                ClientInfoHolder.setClientInfo(previous);
            }
        }
    }

    @TestConfiguration(value = "BasicLoginThrottlingTestConfiguration", proxyBeanMethods = false)
    static class BasicLoginThrottlingTestConfiguration {
        @Bean
        public AuthenticationThrottlingExecutionPlanConfigurer basicLoginThrottlingExecutionPlanConfigurer() {
            return plan -> plan.registerAuthenticationThrottleFilter(ThrottledRequestFilter.httpBasicLogin());
        }
    }

    @TestConfiguration(value = "CapacityThrottlingTestConfiguration", proxyBeanMethods = false)
    static class CapacityThrottlingTestConfiguration {
        @Bean
        public ThrottledRequestExecutor throttledRequestExecutor() {
            return new ThrottledRequestExecutor() {
                @Override
                public boolean throttle(final HttpServletRequest request, final HttpServletResponse response) {
                    return true;
                }
            };
        }
    }
}
