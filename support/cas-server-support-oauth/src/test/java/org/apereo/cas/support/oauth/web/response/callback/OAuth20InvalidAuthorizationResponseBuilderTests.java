package org.apereo.cas.support.oauth.web.response.callback;

import module java.base;
import org.apereo.cas.AbstractOAuth20Tests;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20ResponseModeTypes;
import org.apereo.cas.web.flow.CasWebflowConstants;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.view.RedirectView;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link OAuth20InvalidAuthorizationResponseBuilderTests}.
 *
 * @author Julien Huon
 * @since 6.4.0
 */
@Tag("OAuth")
class OAuth20InvalidAuthorizationResponseBuilderTests extends AbstractOAuth20Tests {
    private static final String STATE = "a&b=c#d e/f?g+h %25 é€ {x}";

    private static final String DESCRIPTION = "Bad & worse = #1";

    @Autowired
    @Qualifier("oauthInvalidAuthorizationBuilder")
    private OAuth20InvalidAuthorizationResponseBuilder oauthInvalidAuthorizationBuilder;

    @Test
    void verifyRequestWithoutCallback() throws Throwable {
        val request = new MockHttpServletRequest();

        assertFalse(oauthInvalidAuthorizationBuilder.supports(request));

        request.setAttribute(OAuth20Constants.ERROR, OAuth20Constants.INVALID_REQUEST);
        assertTrue(oauthInvalidAuthorizationBuilder.supports(request));
        assertEquals(CasWebflowConstants.VIEW_ID_SERVICE_ERROR,
            oauthInvalidAuthorizationBuilder.build(request).getViewName());

        request.setAttribute(OAuth20Constants.ERROR_WITH_CALLBACK, false);
        assertEquals(CasWebflowConstants.VIEW_ID_SERVICE_ERROR,
            oauthInvalidAuthorizationBuilder.build(request).getViewName());
    }

    @Test
    void verifyUnregisteredCallbackIsRefused() throws Throwable {
        val service = addRegisteredService();
        val request = new MockHttpServletRequest();
        request.addParameter(OAuth20Constants.CLIENT_ID, service.getClientId());
        request.addParameter(OAuth20Constants.REDIRECT_URI, OTHER_REDIRECT_URI);
        request.setAttribute(OAuth20Constants.ERROR, OAuth20Constants.UNSUPPORTED_RESPONSE_TYPE);
        request.setAttribute(OAuth20Constants.ERROR_WITH_CALLBACK, true);

        assertEquals(CasWebflowConstants.VIEW_ID_SERVICE_ERROR,
            oauthInvalidAuthorizationBuilder.build(request).getViewName());
    }

    @Test
    void verifyCallbackFromRequestObject() throws Throwable {
        val service = addRegisteredService();
        val request = new MockHttpServletRequest();
        val claims = """
            {"client_id":"%s","redirect_uri":"%s"}""".formatted(service.getClientId(), REDIRECT_URI);
        request.addParameter(OAuth20Constants.REQUEST, accessTokenJwtBuilder.getDefaultTokenCipherExecutor().encode(withRequestObjectClaims(service.getClientId(), claims)));
        request.addParameter(OAuth20Constants.CLIENT_ID, service.getClientId());
        request.addParameter(OAuth20Constants.REDIRECT_URI, OTHER_REDIRECT_URI);
        request.setAttribute(OAuth20Constants.ERROR, OAuth20Constants.UNSUPPORTED_RESPONSE_TYPE);
        request.setAttribute(OAuth20Constants.ERROR_WITH_CALLBACK, true);

        val mv = oauthInvalidAuthorizationBuilder.build(request);
        assertEquals(REDIRECT_URI, assertInstanceOf(RedirectView.class, mv.getView()).getUrl());
    }

    /**
     * The {@code state} of the request object wins over the one of the URL, as the redirect URI does (RFC 9101, section
     * 6.3); without one in the request object, the state of the URL comes back as it was sent.
     *
     * @throws Throwable the throwable
     */
    @Test
    void verifyStateFromRequestObjectWins() throws Throwable {
        val service = addRegisteredService();
        val request = new MockHttpServletRequest();
        val claims = """
            {"client_id":"%s","redirect_uri":"%s","state":"from-request-object"}""".formatted(service.getClientId(), REDIRECT_URI);
        request.addParameter(OAuth20Constants.REQUEST, accessTokenJwtBuilder.getDefaultTokenCipherExecutor().encode(withRequestObjectClaims(service.getClientId(), claims)));
        request.addParameter(OAuth20Constants.CLIENT_ID, service.getClientId());
        request.addParameter(OAuth20Constants.REDIRECT_URI, OTHER_REDIRECT_URI);
        request.addParameter(OAuth20Constants.STATE, "from-query");
        request.setAttribute(OAuth20Constants.ERROR, OAuth20Constants.INVALID_REQUEST);
        request.setAttribute(OAuth20Constants.ERROR_WITH_CALLBACK, true);
        assertEquals("from-request-object", oauthInvalidAuthorizationBuilder.build(request).getModel().get(OAuth20Constants.STATE));

        val withoutState = new MockHttpServletRequest();
        val stateless = """
            {"client_id":"%s","redirect_uri":"%s"}""".formatted(service.getClientId(), REDIRECT_URI);
        withoutState.addParameter(OAuth20Constants.REQUEST, accessTokenJwtBuilder.getDefaultTokenCipherExecutor().encode(withRequestObjectClaims(service.getClientId(), stateless)));
        withoutState.addParameter(OAuth20Constants.CLIENT_ID, service.getClientId());
        withoutState.addParameter(OAuth20Constants.STATE, STATE);
        withoutState.setAttribute(OAuth20Constants.ERROR, OAuth20Constants.INVALID_REQUEST);
        withoutState.setAttribute(OAuth20Constants.ERROR_WITH_CALLBACK, true);
        assertEquals(STATE, oauthInvalidAuthorizationBuilder.build(withoutState).getModel().get(OAuth20Constants.STATE));
    }

    @Test
    void verifyRequestWithCallbackAndDescription() throws Throwable {
        val service = addRegisteredService();
        val request = new MockHttpServletRequest();
        request.addParameter(OAuth20Constants.CLIENT_ID, service.getClientId());
        request.addParameter(OAuth20Constants.REDIRECT_URI, REDIRECT_URI);

        assertFalse(oauthInvalidAuthorizationBuilder.supports(request));

        request.setAttribute(OAuth20Constants.ERROR, OAuth20Constants.INVALID_REQUEST);
        request.setAttribute(OAuth20Constants.ERROR_DESCRIPTION, "Invalid Request Description");
        request.setAttribute(OAuth20Constants.ERROR_WITH_CALLBACK, true);
        assertTrue(oauthInvalidAuthorizationBuilder.supports(request));

        val mv = oauthInvalidAuthorizationBuilder.build(request);
        assertInstanceOf(RedirectView.class, mv.getView());
        val mvView = (RedirectView) mv.getView();
        assertEquals(REDIRECT_URI, mvView.getUrl());
        assertTrue(mv.getModel().containsKey(OAuth20Constants.ERROR));
        assertTrue(mv.getModel().containsKey(OAuth20Constants.ERROR_DESCRIPTION));
        assertFalse(mv.getModel().containsKey(OAuth20Constants.STATE));

        val error = mv.getModel().get(OAuth20Constants.ERROR).toString();
        assertEquals(OAuth20Constants.INVALID_REQUEST, error);
        val errorDescription = mv.getModel().get(OAuth20Constants.ERROR_DESCRIPTION).toString();
        assertEquals("Invalid Request Description", errorDescription);
    }

    @Test
    void verifyRequestWithCallbackWithoutDescription() throws Throwable {
        val service = addRegisteredService();
        val request = new MockHttpServletRequest();
        request.addParameter(OAuth20Constants.CLIENT_ID, service.getClientId());
        request.addParameter(OAuth20Constants.REDIRECT_URI, REDIRECT_URI);
        request.addParameter(OAuth20Constants.STATE, "abcdefgh");
        request.addParameter(OAuth20Constants.RESPONSE_MODE, OAuth20ResponseModeTypes.FORM_POST.getType());
        request.addParameter("ParameterWhichShouldNotComingBack", "notAtAll");

        assertFalse(oauthInvalidAuthorizationBuilder.supports(request));

        request.setAttribute(OAuth20Constants.ERROR, OAuth20Constants.INVALID_REQUEST);
        request.setAttribute(OAuth20Constants.ERROR_WITH_CALLBACK, true);
        assertTrue(oauthInvalidAuthorizationBuilder.supports(request));

        val mv = oauthInvalidAuthorizationBuilder.build(request);
        assertEquals(CasWebflowConstants.VIEW_ID_POST_RESPONSE, mv.getViewName());
        assertTrue(mv.getModel().containsKey("originalUrl"));
        assertTrue(mv.getModel().containsKey("parameters"));

        val originalUrl = mv.getModel().get("originalUrl");
        assertEquals(REDIRECT_URI, originalUrl);
        val parameters = (Map) mv.getModel().get("parameters");

        assertTrue(parameters.containsKey(OAuth20Constants.ERROR));
        assertFalse(parameters.containsKey(OAuth20Constants.ERROR_DESCRIPTION));
        assertTrue(parameters.containsKey(OAuth20Constants.STATE));
        assertEquals(OAuth20Constants.INVALID_REQUEST, parameters.get(OAuth20Constants.ERROR));
        assertEquals("abcdefgh", parameters.get(OAuth20Constants.STATE));
    }

    /**
     * The error goes where the response mode the request asks for puts it, else in the fragment for response types that
     * return tokens and in the query for the code (OAuth 2.0 Multiple Response Type Encoding Practices, sections 2.1 and
     * 5); tokens are never answered in the query, even when the request asks for it. Every value comes back to the client
     * as it was sent, with no parameter added.
     *
     * @param responseType the response type of the request
     * @param responseMode the response mode the request asks for, if any
     * @param expected     where the error is expected
     * @throws Throwable the throwable
     */
    @ParameterizedTest
    @CsvSource({
        "code,,query",
        "token,,fragment",
        "id_token,,fragment",
        "id_token token,,fragment",
        "code,query,query",
        "code,fragment,fragment",
        "code,form_post,form_post",
        "token,query,fragment",
        "token,fragment,fragment",
        "token,form_post,form_post"
    })
    void verifyErrorPlacementAndEncoding(final String responseType, final @Nullable String responseMode,
                                         final String expected)
            throws Throwable {
        val service = addRegisteredService();
        val request = new MockHttpServletRequest();
        request.addParameter(OAuth20Constants.CLIENT_ID, service.getClientId());
        request.addParameter(OAuth20Constants.REDIRECT_URI, REDIRECT_URI);
        request.addParameter(OAuth20Constants.RESPONSE_TYPE, responseType);
        if (responseMode != null) {
            request.addParameter(OAuth20Constants.RESPONSE_MODE, responseMode);
        }
        request.addParameter(OAuth20Constants.STATE, STATE);
        assertErrorDelivered(request, expected);
    }

    /**
     * The response mode the application registers is required: it wins over the one the request asks for, which applies
     * only when the application registers none. Tokens are still never answered in the query.
     *
     * @param registeredMode the response mode the application registers, if any
     * @param responseType   the response type of the request
     * @param responseMode   the response mode the request asks for, if any
     * @param expected       where the error is expected
     * @throws Throwable the throwable
     */
    @ParameterizedTest
    @CsvSource({
        "fragment,code,query,fragment",
        "form_post,code,fragment,form_post",
        "post,code,query,form_post",
        "query,code,fragment,query",
        "query,code,form_post,query",
        "query,token,,fragment",
        "query,token,form_post,fragment",
        ",code,fragment,fragment",
        ",code,form_post,form_post"
    })
    void verifyRegisteredResponseModeIsRequired(final @Nullable String registeredMode, final String responseType,
                                                final @Nullable String responseMode, final String expected)
            throws Throwable {
        val service = getRegisteredService(REDIRECT_URI, CLIENT_SECRET, Set.of());
        service.setResponseMode(registeredMode);
        servicesManager.save(service);
        val request = new MockHttpServletRequest();
        request.addParameter(OAuth20Constants.CLIENT_ID, service.getClientId());
        request.addParameter(OAuth20Constants.REDIRECT_URI, REDIRECT_URI);
        request.addParameter(OAuth20Constants.RESPONSE_TYPE, responseType);
        if (responseMode != null) {
            request.addParameter(OAuth20Constants.RESPONSE_MODE, responseMode);
        }
        request.addParameter(OAuth20Constants.STATE, STATE);
        assertErrorDelivered(request, expected);
    }

    private void assertErrorDelivered(final MockHttpServletRequest request, final String expected) throws Throwable {
        request.setAttribute(OAuth20Constants.ERROR, OAuth20Constants.INVALID_REQUEST);
        request.setAttribute(OAuth20Constants.ERROR_DESCRIPTION, DESCRIPTION);
        request.setAttribute(OAuth20Constants.ERROR_WITH_CALLBACK, true);

        val expectedParameters = Map.of(OAuth20Constants.ERROR, OAuth20Constants.INVALID_REQUEST,
            OAuth20Constants.ERROR_DESCRIPTION, DESCRIPTION, OAuth20Constants.STATE, STATE);
        val mv = oauthInvalidAuthorizationBuilder.build(request);
        if (OAuth20ResponseModeTypes.FORM_POST.getType().equals(expected)) {
            assertEquals(CasWebflowConstants.VIEW_ID_POST_RESPONSE, mv.getViewName());
            assertEquals(REDIRECT_URI, mv.getModel().get("originalUrl"));
            assertEquals(expectedParameters, mv.getModel().get("parameters"));
            return;
        }
        val response = new MockHttpServletResponse();
        Objects.requireNonNull(mv.getView()).render(mv.getModel(), new MockHttpServletRequest(), response);
        val location = URI.create(Objects.requireNonNull(response.getRedirectedUrl()));
        assertEquals(REDIRECT_URI, location.getScheme() + "://" + location.getRawAuthority() + location.getRawPath());
        val inQuery = OAuth20ResponseModeTypes.QUERY.getType().equals(expected);
        assertNull(inQuery ? location.getRawFragment() : location.getRawQuery(), location.toString());
        val parameters = Arrays.stream((inQuery ? location.getRawQuery() : location.getRawFragment()).split("&"))
            .map(pair -> pair.split("=", 2))
            .collect(Collectors.toMap(pair -> URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
                pair -> URLDecoder.decode(pair[1], StandardCharsets.UTF_8)));
        assertEquals(expectedParameters, parameters);
    }
}
