package org.apereo.cas.mfa.simple.web;

import module java.base;
import org.apereo.cas.authentication.AcceptUsersAuthenticationHandler;
import org.apereo.cas.authentication.AuthenticationEventExecutionPlanConfigurer;
import org.apereo.cas.authentication.credential.UsernamePasswordCredential;
import org.apereo.cas.config.CasAuthenticationEventExecutionPlanTestConfiguration;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.mfa.simple.BaseCasSimpleMultifactorAuthenticationTests;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.EncodingUtils;
import org.apereo.cas.web.report.AbstractCasEndpointTests;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * This is {@link CasSimpleMultifactorAuthenticationEndpointTests}.
 *
 * @author Misagh Moayyed
 * @since 7.0.0
 */
@Tag("ActuatorEndpoint")
@TestPropertySource(properties = "management.endpoint.mfaSimple.access=UNRESTRICTED")
@Import({
    CasAuthenticationEventExecutionPlanTestConfiguration.class,
    BaseCasSimpleMultifactorAuthenticationTests.SharedTestConfiguration.class,
    CasSimpleMultifactorAuthenticationEndpointTests.ColonPasswordTestConfiguration.class
})
class CasSimpleMultifactorAuthenticationEndpointTests extends AbstractCasEndpointTests {
    @Test
    void verifyGenerateToken() throws Throwable {
        val authorization = EncodingUtils.encodeBase64("casuser:casuser");
        mockMvc.perform(get("/actuator/mfaSimple")
                .param("service", RegisteredServiceTestUtils.CONST_TEST_URL)
                .header("Credential", authorization)
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").exists());
    }

    @Test
    void verifyPasswordWithColons() {
        val endpoint = new CasSimpleMultifactorAuthenticationEndpoint(new CasConfigurationProperties(), applicationContext);
        val credential = (UsernamePasswordCredential) endpoint.extractCredential(EncodingUtils.encodeBase64("casuser:pass:word:"));
        assertEquals("casuser", credential.getUsername());
        assertEquals("pass:word:", credential.toPassword());
    }

    @Test
    void verifyAuthFails() throws Throwable {
        val authorization = EncodingUtils.encodeBase64("casuser:unknown");
        mockMvc.perform(get("/actuator/mfaSimple")
                .param("service", RegisteredServiceTestUtils.CONST_TEST_URL)
                .header("Credential", authorization)
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isBadRequest());
    }
    @Test
    void verifyGenerateTokenWithColonsInPassword() throws Throwable {
        val authorization = EncodingUtils.encodeBase64("colonuser:pass:word:");
        mockMvc.perform(get("/actuator/mfaSimple")
                .param("service", RegisteredServiceTestUtils.CONST_TEST_URL)
                .header("Credential", authorization)
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").exists())
            .andExpect(jsonPath("$.principal").value("colonuser"));
    }

    @Test
    void verifyCredentialWithoutColon() throws Throwable {
        val authorization = EncodingUtils.encodeBase64("casuser");
        mockMvc.perform(get("/actuator/mfaSimple")
                .param("service", RegisteredServiceTestUtils.CONST_TEST_URL)
                .header("Credential", authorization)
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isBadRequest());
    }

    @TestConfiguration(value = "ColonPasswordTestConfiguration", proxyBeanMethods = false)
    static class ColonPasswordTestConfiguration {
        @Bean
        public AuthenticationEventExecutionPlanConfigurer colonPasswordAuthenticationEventExecutionPlanConfigurer() {
            return plan -> plan.registerAuthenticationHandler(
                new AcceptUsersAuthenticationHandler(CollectionUtils.wrap("colonuser", "pass:word:")));
        }
    }
}
