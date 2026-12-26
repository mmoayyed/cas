package org.apereo.cas.heimdall;

import module java.base;
import org.apereo.cas.util.EncodingUtils;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link HeimdallThrottledRequestFilterTests}.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@Tag("Authorization")
class HeimdallThrottledRequestFilterTests {

    @ParameterizedTest
    @CsvSource({
        "POST,/cas/heimdall/authorize,true",
        "POST,/cas/heimdall/authzen,true",
        "GET,/cas/heimdall/authorize,false",
        "POST,/cas/heimdall/other,false"
    })
    void verifyOperation(final String method, final String uri, final boolean supported) {
        val request = new MockHttpServletRequest(method, uri);
        assertEquals(supported, new HeimdallThrottledRequestFilter().supports(request, new MockHttpServletResponse()));
    }

    /**
     * The caller of a Heimdall endpoint that authenticates with HTTP Basic credentials, a CAS user or a client, is named
     * as the username the request authenticates, so that it is throttled by address and username; other requests name
     * none.
     *
     * @param method   the method
     * @param uri      the uri
     * @param username the username named, if any
     */
    @ParameterizedTest
    @CsvSource({
        "POST,/cas/heimdall/authorize,casuser",
        "POST,/cas/heimdall/authzen,heimdall-pep",
        "POST,/cas/heimdall/authzen/evaluations,heimdall-pep",
        "GET,/cas/heimdall/authorize,",
        "POST,/cas/heimdall/other,"
    })
    void verifyUsernameOfBasicCredentials(final String method, final String uri, final String username) {
        val filter = new HeimdallThrottledRequestFilter();
        val request = new MockHttpServletRequest(method, uri);
        assertNull(filter.getUsername(request));
        request.addHeader(HttpHeaders.AUTHORIZATION, "Basic " + EncodingUtils.encodeBase64(Objects.requireNonNullElse(username, "casuser") + ":secret"));
        assertEquals(username, filter.getUsername(request));
        val bearer = new MockHttpServletRequest(method, uri);
        bearer.addHeader(HttpHeaders.AUTHORIZATION, "Bearer token");
        assertNull(filter.getUsername(bearer));
    }

    /**
     * The CAS user of {@code /heimdall/authorize} is an account, whose failures count from every client address, while
     * the client id of an AuthZEN caller is not, so that nobody can lock a policy enforcement point out by its id.
     *
     * @param uri     the uri
     * @param account whether the username is an account
     */
    @ParameterizedTest
    @CsvSource({
        "/cas/heimdall/authorize,true",
        "/cas/heimdall/authzen,false",
        "/cas/heimdall/authzen/evaluations,false",
        "/cas/heimdall/other,true"
    })
    void verifyClientIdIsNoAccount(final String uri, final boolean account) {
        val request = new MockHttpServletRequest("POST", uri);
        request.addHeader(HttpHeaders.AUTHORIZATION, "Basic " + EncodingUtils.encodeBase64("heimdall-pep:secret"));
        assertEquals(account, new HeimdallThrottledRequestFilter().isAccountUsername(request));
    }
}
