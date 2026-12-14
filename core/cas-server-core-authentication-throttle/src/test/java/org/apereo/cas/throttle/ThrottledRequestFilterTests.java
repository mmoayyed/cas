package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.web.flow.CasWebflowConstants;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link ThrottledRequestFilterTests}.
 *
 * @author Misagh Moayyed
 * @since 6.4.0
 */
@Tag("AuthenticationThrottling")
class ThrottledRequestFilterTests {

    @Test
    void verifyOperation() {
        val filter = mock(ThrottledRequestFilter.class);
        when(filter.getOrder()).thenCallRealMethod();
        assertEquals(Ordered.HIGHEST_PRECEDENCE, filter.getOrder());
    }

    @Test
    void verifyHttpBasicLogin() {
        val filter = ThrottledRequestFilter.httpBasicLogin();
        val request = basicLoginRequest("/login", null);
        assertFalse(filter.supports(request, new MockHttpServletResponse()));
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer token");
        assertFalse(filter.supports(request, new MockHttpServletResponse()));
        assertNull(ThrottledRequestFilter.getBasicLoginUsername(request));

        for (val header : List.of("basic Y2FzdXNlcjpNZWxsb24=", "BasicXY2FzdXNlcjpNZWxsb24=",
            "Basic\tY2FzdXNlcjpNZWxsb24=", "  Basic Y2FzdXNlcjpNZWxsb24=  ")) {
            val basic = basicLoginRequest("/login", header);
            assertTrue(filter.supports(basic, new MockHttpServletResponse()), header);
            assertEquals("casuser", ThrottledRequestFilter.getBasicLoginUsername(basic), header);
        }
        for (val path : List.of("/login.html", "/tenants/shire/login", "/login ", "/ login", "/login#x", "/tenants/shire/login ")) {
            val basic = basicLoginRequest(path, "Basic Y2FzdXNlcjpNZWxsb24=");
            assertTrue(filter.supports(basic, new MockHttpServletResponse()), path);
            assertEquals("casuser", ThrottledRequestFilter.getBasicLoginUsername(basic), path);
        }

        val resumed = basicLoginRequest("/login", "Basic Y2FzdXNlcjpNZWxsb24=");
        resumed.addParameter(CasWebflowConstants.PARAMETER_FLOW_EXECUTION_KEY, "e1s1");
        assertFalse(filter.supports(resumed, new MockHttpServletResponse()));
        assertNull(ThrottledRequestFilter.getBasicLoginUsername(resumed));

        val other = basicLoginRequest("/oauth2.0/accessToken", "Basic Y2FzdXNlcjpNZWxsb24=");
        assertFalse(filter.supports(other, new MockHttpServletResponse()));
        assertNull(ThrottledRequestFilter.getBasicLoginUsername(other));

        assertNull(ThrottledRequestFilter.getBasicLoginUsername(basicLoginRequest("/login", "Basic")));
        assertNull(ThrottledRequestFilter.getBasicLoginUsername(basicLoginRequest("/login", "Basic !!!")));
        assertNull(ThrottledRequestFilter.getBasicLoginUsername(basicLoginRequest("/login", "Basic Y2FzdXNlcg==")));
    }

    private static MockHttpServletRequest basicLoginRequest(final String servletPath, final String authorization) {
        val request = new MockHttpServletRequest(HttpMethod.GET.name(), "/cas" + servletPath);
        request.setServletPath(servletPath);
        if (authorization != null) {
            request.addHeader(HttpHeaders.AUTHORIZATION, authorization);
        }
        return request;
    }
}
