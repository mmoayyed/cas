package org.apereo.cas.web.security.authentication;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.model.core.monitor.ActuatorEndpointProperties;
import org.apereo.cas.test.CasTestExtension;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.autoconfigure.RefreshAutoConfiguration;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link IpAddressAuthorizationManagerTests}.
 *
 * @author Misagh Moayyed
 * @since 7.0.0
 */
@SpringBootTest(classes = RefreshAutoConfiguration.class)
@ExtendWith(CasTestExtension.class)
@EnableConfigurationProperties(CasConfigurationProperties.class)
@Tag("WebApp")
class IpAddressAuthorizationManagerTests {

    @Autowired
    private CasConfigurationProperties casProperties;

    @Test
    void verifyOperationBadPattern() {
        val results = getAuthorizationDecision(List.of(".***"), "127.0.0.1");
        assertFalse(results.isGranted());
    }

    @Test
    void verifyOperationFails() {
        val results = getAuthorizationDecision(List.of("192.+"), "127.0.0.1");
        assertFalse(results.isGranted());
    }

    @Test
    void verifyOperationPassesPattern() {
        val results = getAuthorizationDecision(List.of("127.+"), "127.0.0.1");
        assertTrue(results.isGranted());
    }

    @Test
    void verifyOperationPasses() {
        val results = getAuthorizationDecision(List.of("127.0.0.1"), "127.0.0.1");
        assertTrue(results.isGranted());
    }

    @Test
    void verifyOperationCIDR() {
        val results = getAuthorizationDecision(List.of("192.168.0.0/24"), "192.168.0.1");
        assertTrue(results.isGranted());
    }

    @Test
    void verifyForwardedHeaderIgnoredByDefault() {
        val request = new MockHttpServletRequest();
        request.setRemoteAddr("203.0.113.9");
        request.addHeader("X-Forwarded-For", "127.0.0.1");
        val results = getAuthorizationDecision(casProperties, List.of("127.+"), request);
        assertFalse(results.isGranted());
    }

    @Test
    void verifyDefinedHeaderUsed() {
        val properties = new CasConfigurationProperties();
        properties.getAudit().getEngine().setAlternateClientAddrHeaderName("X-Forwarded-For");
        val request = new MockHttpServletRequest();
        request.setRemoteAddr("203.0.113.9");
        request.addHeader("X-Forwarded-For", "127.0.0.1");
        assertTrue(getAuthorizationDecision(properties, List.of("127.+"), request).isGranted());
        assertFalse(getAuthorizationDecision(properties, List.of("203.+"), request).isGranted());
    }

    private AuthorizationResult getAuthorizationDecision(final List<String> addresses, final String remoteAddr) {
        val request = new MockHttpServletRequest();
        request.setRemoteAddr(remoteAddr);
        return getAuthorizationDecision(casProperties, addresses, request);
    }

    private static AuthorizationResult getAuthorizationDecision(final CasConfigurationProperties properties,
                                                                final List<String> addresses,
                                                                final MockHttpServletRequest request) {
        val manager = new IpAddressAuthorizationManager(properties,
            new ActuatorEndpointProperties().setRequiredIpAddresses(addresses));
        return manager.authorize(() -> new TestingAuthenticationToken("cas", "cas"), new RequestAuthorizationContext(request));
    }
}
