package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.throttle.AuthenticationThrottlingExecutionPlanConfigurer;
import org.apereo.cas.util.serialization.JacksonObjectMapperFactory;
import org.apereo.cas.web.report.AbstractCasEndpointTests;
import lombok.val;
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

        mockMvc.perform(delete("/actuator/throttles")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .queryParam("clear", "false")
            )
            .andExpect(status().isOk());
    }

    @Test
    void verifyUnlockUser() throws Throwable {
        val username = "jos\u00E9-" + UUID.randomUUID();
        throttle.recordSubmissionFailure(newFailedRequest(username, "1.2.3.5"));
        val recorded = recordsOf(username).size();
        assertTrue(recorded > 0);
        assertEquals(recorded, recordsOf(' ' + username.replace('\u00E9', 'e').toUpperCase(Locale.ENGLISH)).size());

        val removed = MAPPER.readValue(mockMvc.perform(delete("/actuator/throttles")
                .queryParam("username", ' ' + username.replace('\u00E9', 'e').toUpperCase(Locale.ENGLISH))
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(), new TypeReference<Map<String, Integer>>() {
        });
        assertEquals(recorded, removed.get("removed"));
        assertTrue(recordsOf(username).isEmpty());
    }

    private static MockHttpServletRequest newFailedRequest(final String username, final String remoteAddress) {
        val request = new MockHttpServletRequest();
        request.setRemoteAddr(remoteAddress);
        request.setLocalAddr("4.5.6.7");
        request.addParameter("username", username);
        request.addHeader(HttpHeaders.USER_AGENT, "Firefox");
        ClientInfoHolder.setClientInfo(ClientInfo.from(request));
        return request;
    }

    private List<ThrottledSubmission> recordsOf(final String username) throws Exception {
        return MAPPER.readValue(mockMvc.perform(get("/actuator/throttles")
                .queryParam("username", username)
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
