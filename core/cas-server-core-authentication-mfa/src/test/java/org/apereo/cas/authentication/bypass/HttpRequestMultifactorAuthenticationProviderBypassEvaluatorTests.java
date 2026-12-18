package org.apereo.cas.authentication.bypass;

import module java.base;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.authentication.mfa.TestMultifactorAuthenticationProvider;
import org.apereo.cas.configuration.model.support.mfa.MultifactorAuthenticationProviderBypassProperties;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link HttpRequestMultifactorAuthenticationProviderBypassEvaluatorTests}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@Tag("MFATrigger")
class HttpRequestMultifactorAuthenticationProviderBypassEvaluatorTests {

    @Test
    void verifyShouldProceed() {
        val properties = new MultifactorAuthenticationProviderBypassProperties();

        val applicationContext = new StaticApplicationContext();
        applicationContext.refresh();

        val provider = TestMultifactorAuthenticationProvider.registerProviderIntoApplicationContext(applicationContext);
        val eval = new HttpRequestMultifactorAuthenticationProviderBypassEvaluator(properties, provider.getId(), applicationContext);

        val principal = CoreAuthenticationTestUtils.getPrincipal(Map.of("cn", List.of("example")));
        val authentication = CoreAuthenticationTestUtils.getAuthentication(principal);
        val registeredService = CoreAuthenticationTestUtils.getRegisteredService();

        val request = new MockHttpServletRequest();
        assertTrue(eval.shouldMultifactorAuthenticationProviderExecute(authentication, registeredService,
            provider, request, CoreAuthenticationTestUtils.getService()));

    }

    @Test
    void verifyBypassByRemoteAddressMatchesEntireAddress() {
        val applicationContext = new StaticApplicationContext();
        applicationContext.refresh();
        val provider = TestMultifactorAuthenticationProvider.registerProviderIntoApplicationContext(applicationContext);
        val principal = CoreAuthenticationTestUtils.getPrincipal(Map.of("cn", List.of("example")));
        val authentication = CoreAuthenticationTestUtils.getAuthentication(principal);
        val registeredService = CoreAuthenticationTestUtils.getRegisteredService();

        for (val entry : Map.of("127.+", "127.0.0.9", "10.0.0.0/8", "10.1.2.3").entrySet()) {
            val properties = new MultifactorAuthenticationProviderBypassProperties().setHttpRequestRemoteAddress(entry.getKey());
            val eval = new HttpRequestMultifactorAuthenticationProviderBypassEvaluator(properties, provider.getId(), applicationContext);
            val bypassed = new MockHttpServletRequest();
            bypassed.setRemoteAddr(entry.getValue());
            bypassed.setRemoteHost(entry.getValue());
            assertFalse(eval.shouldMultifactorAuthenticationProviderExecute(authentication, registeredService,
                provider, bypassed, CoreAuthenticationTestUtils.getService()));
            val request = new MockHttpServletRequest();
            request.setRemoteAddr("110.127.1.2");
            request.setRemoteHost("110.127.1.2");
            assertTrue(eval.shouldMultifactorAuthenticationProviderExecute(authentication, registeredService,
                provider, request, CoreAuthenticationTestUtils.getService()));
        }

        val request = new MockHttpServletRequest();
        request.setRemoteAddr("110.127.1.2");
        request.setRemoteHost("cas.example.org");
        for (val entry : Map.of(".+\\.example\\.org", Boolean.FALSE, "example\\.org", Boolean.TRUE, "10.0.0.0/8", Boolean.TRUE).entrySet()) {
            val properties = new MultifactorAuthenticationProviderBypassProperties().setHttpRequestRemoteAddress(entry.getKey());
            val eval = new HttpRequestMultifactorAuthenticationProviderBypassEvaluator(properties, provider.getId(), applicationContext);
            assertEquals(entry.getValue(), eval.shouldMultifactorAuthenticationProviderExecute(authentication, registeredService,
                provider, request, CoreAuthenticationTestUtils.getService()));
        }
    }

}
