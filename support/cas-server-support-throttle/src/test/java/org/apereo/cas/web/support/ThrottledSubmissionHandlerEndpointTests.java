package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.audit.AuditTrailExecutionPlan;
import org.apereo.cas.throttle.AuthenticationThrottlingExecutionPlanConfigurer;
import org.apereo.cas.throttle.AuthenticationThrottlingMetrics;
import org.apereo.cas.throttle.ThrottledSubmissionHandlerEndpoint;
import org.apereo.cas.util.serialization.JacksonObjectMapperFactory;
import org.apereo.cas.web.report.AbstractCasEndpointTests;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.val;
import org.apache.commons.lang3.RandomUtils;
import org.apereo.inspektr.audit.AuditActionContext;
import org.apereo.inspektr.audit.AuditTrailManager;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.servlet.HandlerInterceptor;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * This is {@link ThrottledSubmissionHandlerEndpointTests}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@TestPropertySource(properties = {
    "cas.authn.throttle.failure.range-seconds=5",
    "cas.authn.throttle.failure.threshold=1",
    "management.endpoint.throttles.access=UNRESTRICTED"
})
@Import({
    ThrottledSubmissionHandlerEndpointTests.OtherInterceptorTestConfiguration.class,
    BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class
})
@Tag("ActuatorEndpoint")
class ThrottledSubmissionHandlerEndpointTests extends AbstractCasEndpointTests {
    private static final ObjectMapper MAPPER = JacksonObjectMapperFactory.builder()
        .defaultTypingEnabled(false).build().toObjectMapper();

    @Autowired
    @Qualifier(ThrottledSubmissionHandlerInterceptor.BEAN_NAME)
    private ThrottledSubmissionHandlerInterceptor throttle;

    @Autowired
    @Qualifier(AuditTrailExecutionPlan.BEAN_NAME)
    private AuditTrailExecutionPlan auditTrailExecutionPlan;

    @Autowired
    @Qualifier("simpleMeterRegistry")
    private MeterRegistry meterRegistry;

    @Test
    void verifyOperation() throws Throwable {
        val username = UUID.randomUUID().toString();
        assertTrue(recordsOf(username).isEmpty());
        throttle.recordSubmissionFailure(newFailedRequest(username, "1.2.3.4"));

        val records = MAPPER.readValue(mockMvc.perform(get("/actuator/throttles")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
            )
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(), new TypeReference<List<ThrottledSubmission>>() {
        });
        assertTrue(records.stream().anyMatch(submission -> username.equals(submission.getUsername())));

        val own = recordsOf(username);
        assertFalse(own.isEmpty());
        assertTrue(own.stream().allMatch(submission -> username.equals(submission.getUsername())));
        assertEquals(own.size(), recordsOf(username.toUpperCase(Locale.ENGLISH)).size());
        assertTrue(recordsOf(UUID.randomUUID().toString()).isEmpty());

        mockMvc.perform(delete("/actuator/throttles")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .queryParam("key", own.getFirst().getKey())
            )
            .andExpect(status().isOk());
        val removedKey = own.getFirst().getKey();
        assertTrue(recordsOf(username).stream().noneMatch(submission -> removedKey.equals(submission.getKey())));
        assertTrue(releasesAudited().anyMatch(record -> ("key=" + removedKey).equals(record.getResourceOperatedUpon())));

        mockMvc.perform(delete("/actuator/throttles")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .queryParam("clear", "false")
            )
            .andExpect(status().isOk());
        assertTrue(releasesAudited().anyMatch(record -> "released records that no longer throttle".equals(record.getResourceOperatedUpon())));
    }

    /**
     * Unlocking a user is recorded in the audit trail with the user that called the endpoint and how many records were
     * removed, and the removed records are counted as released by an administrator.
     *
     * @throws Throwable the throwable
     */
    @Test
    void verifyUnlockUser() throws Throwable {
        val username = "jos\u00E9-" + UUID.randomUUID();
        throttle.recordSubmissionFailure(newFailedRequest(username, "1.2.3.5"));
        val recorded = recordsOf(username).size();
        assertTrue(recorded > 0);
        assertEquals(recorded, recordsOf(' ' + username.replace('\u00E9', 'e').toUpperCase(Locale.ENGLISH)).size());
        val releasedBefore = meterRegistry.counter(AuthenticationThrottlingMetrics.RELEASED, "source", "admin").count();

        val removed = MAPPER.readValue(mockMvc.perform(delete("/actuator/throttles")
                .queryParam("username", ' ' + username.replace('\u00E9', 'e').toUpperCase(Locale.ENGLISH))
                .with(user("casadmin"))
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(), new TypeReference<Map<String, Integer>>() {
        });
        assertEquals(recorded, removed.get("removed"));
        assertTrue(recordsOf(username).isEmpty());
        assertTrue(meterRegistry.counter(AuthenticationThrottlingMetrics.RELEASED, "source", "admin").count() - releasedBefore >= recorded);
        val resource = "username=%s, removed=%s".formatted(username.replace('\u00E9', 'e').toUpperCase(Locale.ENGLISH), recorded);
        assertTrue(releasesAudited().anyMatch(record -> "casadmin".equals(record.getPrincipal())
            && resource.equals(record.getResourceOperatedUpon())));
    }

    /**
     * Records are listed and removed by client address, alone or with a username; unlocking an address removes every
     * record submitted from it, keeps those of other addresses and the count of each username from every address, and
     * is audited and counted like unlocking a user.
     *
     * @throws Throwable the throwable
     */
    @Test
    void verifyUnlockAddress() throws Throwable {
        val address = "10.%s.%s.8".formatted(RandomUtils.nextInt(1, 250), RandomUtils.nextInt(1, 250));
        val first = UUID.randomUUID().toString();
        val second = UUID.randomUUID().toString();
        throttle.recordSubmissionFailure(newFailedRequest(first, address));
        throttle.recordSubmissionFailure(newFailedRequest(second, address));
        throttle.recordSubmissionFailure(newFailedRequest(first, "1.2.3.9"));

        val fromAddress = recordsOf(Map.of("address", ' ' + address + ' '));
        assertFalse(fromAddress.isEmpty());
        assertTrue(fromAddress.stream().allMatch(submission -> address.equals(submission.getClientIpAddress())));
        assertTrue(fromAddress.stream().anyMatch(submission -> second.equals(submission.getUsername())));
        val ofFirst = recordsOf(Map.of("address", address, "username", first));
        assertFalse(ofFirst.isEmpty());
        assertTrue(ofFirst.stream().allMatch(submission -> first.equals(submission.getUsername())
            && address.equals(submission.getClientIpAddress())));
        val firstEverywhere = recordsOf(Map.of("username", first)).size();
        val releasedBefore = meterRegistry.counter(AuthenticationThrottlingMetrics.RELEASED, "source", "admin").count();

        val removed = MAPPER.readValue(mockMvc.perform(delete("/actuator/throttles")
                .queryParam("address", address)
                .with(user("casadmin"))
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(), new TypeReference<Map<String, Integer>>() {
        });
        assertEquals(fromAddress.size(), removed.get("removed"));
        assertTrue(recordsOf(Map.of("address", address)).isEmpty());
        assertEquals(firstEverywhere - ofFirst.size(), recordsOf(Map.of("username", first)).size());
        assertTrue(recordsOf(Map.of("address", "1.2.3.9", "username", first)).stream().findAny().isPresent());
        assertTrue(recordsOf(Map.of("address", "1.2.3.9", "username", "\u200B")).isEmpty());
        assertTrue(meterRegistry.counter(AuthenticationThrottlingMetrics.RELEASED, "source", "admin").count() - releasedBefore >= fromAddress.size());
        val resource = "address=%s, removed=%s".formatted(address, fromAddress.size());
        assertTrue(releasesAudited().anyMatch(record -> "casadmin".equals(record.getPrincipal())
            && resource.equals(record.getResourceOperatedUpon())));
    }

    private Stream<AuditActionContext> releasesAudited() {
        return auditTrailExecutionPlan.getAuditRecords(Map.of(AuditTrailManager.WhereClauseFields.DATE, LocalDateTime.now(ZoneOffset.UTC).minusHours(1)))
            .stream()
            .filter(record -> ThrottledSubmissionHandlerEndpoint.ACTION_THROTTLED_LOGIN_RELEASE.equals(record.getActionPerformed()));
    }

    private static MockHttpServletRequest newFailedRequest(final String username, final String remoteAddress) {
        val request = new MockHttpServletRequest();
        request.setRemoteAddr(remoteAddress);
        request.setLocalAddr("4.5.6.7");
        request.addParameter("username", username);
        request.addHeader(HttpHeaders.USER_AGENT, "Firefox");
        ThrottledSubmissionHandlerInterceptor.markFailedUsernames(request, List.of(username));
        ClientInfoHolder.setClientInfo(ClientInfo.from(request));
        return request;
    }

    private List<ThrottledSubmission> recordsOf(final String username) throws Exception {
        return recordsOf(Map.of("username", username));
    }

    private List<ThrottledSubmission> recordsOf(final Map<String, String> criteria) throws Exception {
        val request = get("/actuator/throttles");
        criteria.forEach(request::queryParam);
        return MAPPER.readValue(mockMvc.perform(request
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
            )
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(), new TypeReference<>() {
        });
    }

    /**
     * Clearing removes every record of the store, so it runs against a store of its own: a context no other test
     * shares, whose range differs from that of the enclosing class.
     */
    @Nested
    @Import(BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class)
    @TestPropertySource(properties = "cas.authn.throttle.failure.range-seconds=7")
    class ClearTests extends AbstractCasEndpointTests {
        @Autowired
        @Qualifier(ThrottledSubmissionHandlerInterceptor.BEAN_NAME)
        private ThrottledSubmissionHandlerInterceptor throttle;

        @Test
        void verifyClear() throws Throwable {
            throttle.recordSubmissionFailure(newFailedRequest(UUID.randomUUID().toString(), "1.2.3.6"));
            mockMvc.perform(delete("/actuator/throttles")
                    .accept(MediaType.APPLICATION_JSON)
                    .queryParam("clear", "true"))
                .andExpect(status().isOk());
            val records = MAPPER.readValue(mockMvc.perform(get("/actuator/throttles")
                    .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(), List.class);
            assertTrue(records.isEmpty());
        }
    }

    /**
     * The throttling plan also carries an interceptor that is not a throttle, which releasing must skip.
     */
    @TestConfiguration(value = "OtherInterceptorTestConfiguration", proxyBeanMethods = false)
    static class OtherInterceptorTestConfiguration {
        @Bean
        public AuthenticationThrottlingExecutionPlanConfigurer otherInterceptorThrottlingExecutionPlanConfigurer() {
            return plan -> plan.registerAuthenticationThrottleInterceptor(new HandlerInterceptor() {
            });
        }
    }
}
