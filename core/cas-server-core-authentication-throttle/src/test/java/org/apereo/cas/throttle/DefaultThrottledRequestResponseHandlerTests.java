package org.apereo.cas.throttle;

import module java.base;
import lombok.val;
import org.apache.hc.core5.http.HttpStatus;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoExtractionOptions;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link DefaultThrottledRequestResponseHandlerTests}.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@Tag("AuthenticationThrottling")
class DefaultThrottledRequestResponseHandlerTests {

    @Test
    void verifyOperation() {
        val request = new MockHttpServletRequest();
        request.addParameter("username", "casuser");
        val handler = new DefaultThrottledRequestResponseHandler("username");
        val response = new MockHttpServletResponse();
        assertFalse(handler.handle(request, response));
        assertEquals(HttpStatus.SC_TOO_MANY_REQUESTS, response.getStatus());
        assertTrue(Objects.requireNonNull(response.getErrorMessage()).contains("[casuser]"));
    }

    @Test
    void verifyMessageNamesBasicLoginUsername() {
        val request = new MockHttpServletRequest(HttpMethod.GET.name(), "/cas/login");
        request.setServletPath("/login");
        request.addParameter("username", "admin");
        request.addHeader(HttpHeaders.AUTHORIZATION, "Basic Y2FzdXNlcjpNZWxsb24=");
        val response = new MockHttpServletResponse();
        assertFalse(new DefaultThrottledRequestResponseHandler("username").handle(request, response));
        assertTrue(Objects.requireNonNull(response.getErrorMessage()).contains("[casuser]"));
    }

    /**
     * The message names the client address resolved for the request rather than the proxy's, and a username
     * carrying line breaks stays on one line.
     */
    @Test
    void verifyMessageUsesClientAddressAndOneLine() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val request = new MockHttpServletRequest();
            request.setRemoteAddr("10.0.0.1");
            request.addHeader("X-Forwarded-For", "203.0.113.9");
            request.addParameter("username", "casuser\r\n2026-12-12 INFO forged");
            ClientInfoHolder.setClientInfo(ClientInfo.from(request,
                ClientInfoExtractionOptions.builder().alternateLocalAddrHeaderName("X-Forwarded-For").build()));
            val response = new MockHttpServletResponse();
            assertFalse(new DefaultThrottledRequestResponseHandler("username").handle(request, response));
            assertEquals(HttpStatus.SC_TOO_MANY_REQUESTS, response.getStatus());
            val message = response.getErrorMessage();
            assertNotNull(message);
            assertTrue(message.contains("[casuser 2026-12-12 INFO forged]"));
            assertTrue(message.contains("[203.0.113.9]"));
            assertFalse(message.contains("10.0.0.1"));
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }
}
