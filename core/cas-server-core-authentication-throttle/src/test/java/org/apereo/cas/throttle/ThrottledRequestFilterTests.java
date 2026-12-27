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

    /**
     * The executor of the login flow runs the login flow and the password reset flow, also at a path of its own; only the
     * login flow is the login flow, which HTTP Basic credentials start.
     */
    @Test
    void verifyLoginFlowExecutorRequests() {
        for (val path : List.of("/login", "/tenants/shire/login", "/pswdreset", "/tenants/shire/pswdreset.html")) {
            assertTrue(ThrottledRequestFilter.isLoginFlowExecutorRequest(basicLoginRequest(path, null)), path);
        }
        assertFalse(ThrottledRequestFilter.isLoginFlowRequest(basicLoginRequest("/pswdreset", null)));
        assertNull(ThrottledRequestFilter.getBasicLoginUsername(basicLoginRequest("/pswdreset", "Basic Y2FzdXNlcjpNZWxsb24=")));
        for (val path : List.of("/logout", "/oauth2.0/accessToken", "/pswdreset/other", "/xpswdreset")) {
            assertFalse(ThrottledRequestFilter.isLoginFlowExecutorRequest(basicLoginRequest(path, null)), path);
        }
    }

    /**
     * A filter for an endpoint that checks HTTP Basic credentials on its own supports its requests that carry them and
     * names their username whatever the path, while other filters name none.
     */
    @Test
    void verifyHttpBasicEndpoint() {
        val filter = ThrottledRequestFilter.httpBasic(request -> request.getRequestURI().endsWith("/idp/profile/SAML2/SOAP/ECP"));
        val request = new MockHttpServletRequest(HttpMethod.POST.name(), "/cas/idp/profile/SAML2/SOAP/ECP");
        assertFalse(filter.supports(request, new MockHttpServletResponse()));
        assertNull(filter.getUsername(request));
        request.addHeader(HttpHeaders.AUTHORIZATION, "Basic Y2FzdXNlcjpNZWxsb24=");
        assertTrue(filter.supports(request, new MockHttpServletResponse()));
        assertEquals("casuser", filter.getUsername(request));
        assertEquals("casuser", ThrottledRequestFilter.getBasicUsername(request));
        assertNull(ThrottledRequestFilter.getBasicLoginUsername(request));
        assertNull(ThrottledRequestFilter.httpPost().getUsername(request));

        val other = new MockHttpServletRequest(HttpMethod.POST.name(), "/cas/idp/profile/SAML2/POST/SSO");
        other.addHeader(HttpHeaders.AUTHORIZATION, "Basic Y2FzdXNlcjpNZWxsb24=");
        assertFalse(filter.supports(other, new MockHttpServletResponse()));
        assertNull(filter.getUsername(other));
    }

    @Test
    void verifyUsernameNormalization() {
        assertNull(ThrottledRequestFilter.normalizeUsername(" \u200B\t "));
        assertEquals("Jos\u00E9 Smith", ThrottledRequestFilter.normalizeUsername("\u00A0Jose\u0301\u0001  Smith\n"));
        assertEquals(512, Objects.requireNonNull(ThrottledRequestFilter.normalizeUsername("a".repeat(600))).length());
        assertTrue(ThrottledRequestFilter.usernameMatcher("jos\u00E9").test(" JOSE "));
        assertTrue(ThrottledRequestFilter.usernameMatcher("stra\u00DFe").test("STRASSE"));
        assertTrue(ThrottledRequestFilter.usernameMatcher("\uFF41lice").test("alice\u200B"));
        assertFalse(ThrottledRequestFilter.usernameMatcher("alice").test("alicia"));
        assertFalse(ThrottledRequestFilter.usernameMatcher(null).test("alice"));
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
