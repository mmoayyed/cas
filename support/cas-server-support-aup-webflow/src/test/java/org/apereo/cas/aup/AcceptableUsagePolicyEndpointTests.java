package org.apereo.cas.aup;

import module java.base;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.config.CasAcceptableUsagePolicyWebflowAutoConfiguration;
import org.apereo.cas.config.CasCoreMultitenancyAutoConfiguration;
import org.apereo.cas.web.report.AbstractCasEndpointTests;
import lombok.val;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * This is {@link AcceptableUsagePolicyEndpointTests}.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Tag("ActuatorEndpoint")
class AcceptableUsagePolicyEndpointTests {

    @Nested
    @TestPropertySource(properties = "management.endpoint.acceptableUsagePolicy.access=UNRESTRICTED")
    @ImportAutoConfiguration({
        CasCoreMultitenancyAutoConfiguration.class,
        CasAcceptableUsagePolicyWebflowAutoConfiguration.class
    })
    class StatusTests extends AbstractCasEndpointTests {
        @Autowired
        @Qualifier(AcceptableUsagePolicyRepository.BEAN_NAME)
        private AcceptableUsagePolicyRepository acceptableUsagePolicyRepository;

        @Test
        void verifyStatusAndReset() throws Throwable {
            val username = UUID.randomUUID().toString();
            mockMvc.perform(get("/actuator/acceptableUsagePolicy/{username}", username).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(username))
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.status").value("denied"))
                .andExpect(jsonPath("$.byAttribute").value(false))
                .andExpect(jsonPath("$.kept").value(true))
                .andExpect(jsonPath("$.terms").doesNotExist());

            val request = AcceptableUsagePolicyRequest.builder()
                .principal(CoreAuthenticationTestUtils.getPrincipal(username))
                .build();
            assertTrue(acceptableUsagePolicyRepository.submit(request));
            mockMvc.perform(get("/actuator/acceptableUsagePolicy/{username}", username).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("accepted"));

            mockMvc.perform(delete("/actuator/acceptableUsagePolicy/{username}", username).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(username))
                .andExpect(jsonPath("$.reset").value(true));
            mockMvc.perform(get("/actuator/acceptableUsagePolicy/{username}", username).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("denied"));
            mockMvc.perform(delete("/actuator/acceptableUsagePolicy/{username}", username).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reset").value(false));
        }
    }

    @Nested
    @TestPropertySource(properties = {
        "management.endpoint.acceptableUsagePolicy.access=UNRESTRICTED",
        "cas.acceptable-usage-policy.core.aup-omit-if-attribute-missing=true"
    })
    @ImportAutoConfiguration({
        CasCoreMultitenancyAutoConfiguration.class,
        CasAcceptableUsagePolicyWebflowAutoConfiguration.class
    })
    class AcceptedByAttributeTests extends AbstractCasEndpointTests {
        @Test
        void verifyAcceptedByAttribute() throws Throwable {
            mockMvc.perform(get("/actuator/acceptableUsagePolicy/{username}", UUID.randomUUID().toString()).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("accepted"))
                .andExpect(jsonPath("$.byAttribute").value(true));
        }
    }

    @Nested
    @TestPropertySource(properties = {
        "management.endpoint.acceptableUsagePolicy.access=UNRESTRICTED",
        "cas.acceptable-usage-policy.core.enabled=false"
    })
    @ImportAutoConfiguration({
        CasCoreMultitenancyAutoConfiguration.class,
        CasAcceptableUsagePolicyWebflowAutoConfiguration.class
    })
    class DisabledTests extends AbstractCasEndpointTests {
        @Test
        void verifyPolicyTurnedOff() throws Throwable {
            mockMvc.perform(get("/actuator/acceptableUsagePolicy/{username}", UUID.randomUUID().toString()).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.status").value("skipped"))
                .andExpect(jsonPath("$.kept").value(false));
        }
    }
}
