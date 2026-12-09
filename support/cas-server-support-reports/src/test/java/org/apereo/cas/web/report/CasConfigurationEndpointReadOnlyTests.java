package org.apereo.cas.web.report;

import module java.base;
import org.apereo.cas.config.CasCoreEnvironmentBootstrapAutoConfiguration;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.util.JsonUtils;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * This is {@link CasConfigurationEndpointReadOnlyTests}, which asserts that a read-only configuration endpoint still
 * encrypts a value, a mapping marked as a read operation, and refuses to decrypt, find or update values.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Tag("ActuatorEndpoint")
@ImportAutoConfiguration(CasCoreEnvironmentBootstrapAutoConfiguration.class)
@ExtendWith(CasTestExtension.class)
@AutoConfigureMockMvc
@SpringBootTest(classes = {
    CasConfigurationEndpointTests.CasConfigurationTestConfiguration.class,
    AbstractCasEndpointTests.SharedTestConfiguration.class
},
    properties = {
        "cas.standalone.configuration-security.psw=Q7M9w4NjYnBxb2#mW",
        "management.endpoints.web.exposure.include=*",
        "management.endpoint.casConfig.access=READ_ONLY"
    },
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CasConfigurationEndpointReadOnlyTests extends AbstractCasEndpointTests {

    @Test
    void verifyReadOperationsOnly() throws Throwable {
        val value = UUID.randomUUID().toString();
        val encrypted = mockMvc.perform(post("/actuator/casConfig/encrypt")
                .content(value)
                .contentType(MediaType.TEXT_PLAIN_VALUE))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
        assertNotEquals(value, encrypted);

        mockMvc.perform(post("/actuator/casConfig/decrypt")
                .content(encrypted)
                .contentType(MediaType.TEXT_PLAIN_VALUE))
            .andExpect(status().is4xxClientError());
        mockMvc.perform(post("/actuator/casConfig/retrieve")
                .content(JsonUtils.render(Map.of("name", ".*", "value", StringUtils.EMPTY)))
                .contentType(MediaType.APPLICATION_JSON_VALUE))
            .andExpect(status().is4xxClientError());
        mockMvc.perform(post("/actuator/casConfig/update")
                .content(JsonUtils.render(List.of(Map.of("name", "cas.server.prefix", "value", "https://sso.example.org/cas"))))
                .contentType(MediaType.APPLICATION_JSON_VALUE))
            .andExpect(status().is4xxClientError());
    }
}
