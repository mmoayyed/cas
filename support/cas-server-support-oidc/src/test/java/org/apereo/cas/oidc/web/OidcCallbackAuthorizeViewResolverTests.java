package org.apereo.cas.oidc.web;

import module java.base;
import org.apereo.cas.CasProtocolConstants;
import org.apereo.cas.oidc.AbstractOidcTests;
import org.apereo.cas.oidc.OidcConstants;
import org.apereo.cas.oidc.ticket.OidcPushedAuthorizationRequest;
import org.apereo.cas.oidc.ticket.OidcPushedAuthorizationRequestFactory;
import org.apereo.cas.oidc.util.OidcEmbeddedFreshLogin;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseModeTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.support.oauth.profile.DefaultOAuth20UserProfile;
import org.apereo.cas.support.oauth.web.response.accesstoken.ext.AccessTokenRequestContext;
import org.apereo.cas.util.RandomUtils;
import org.apereo.cas.util.http.HttpRequestUtils;
import org.apereo.cas.web.flow.CasWebflowConstants;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import lombok.val;
import org.apache.hc.core5.net.URIBuilder;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.view.RedirectView;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link OidcCallbackAuthorizeViewResolverTests}.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@Tag("OIDCWeb")
class OidcCallbackAuthorizeViewResolverTests extends AbstractOidcTests {

    @Test
    void verifyRedirect() {
        val request = new MockHttpServletRequest();
        val response = new MockHttpServletResponse();
        val profile = new DefaultOAuth20UserProfile("casuser");

        val mv = callbackAuthorizeViewResolver.resolve(request, response, profile, "https://github.com");
        assertNotNull(mv);
        assertInstanceOf(RedirectView.class, mv.getView());
    }

    @Test
    void verifyPromptNoneWithProfile() {
        val request = new MockHttpServletRequest();
        val url = "https://cas.org/something?" + OAuth20Constants.PROMPT + "=none";
        val response = new MockHttpServletResponse();
        val profile = new DefaultOAuth20UserProfile("casuser");
        val sessionOnly = callbackAuthorizeViewResolver.resolve(request, response, profile, url);
        assertEquals(OidcConstants.LOGIN_REQUIRED, sessionOnly.getModel().get(OAuth20Constants.ERROR));

        request.setAttribute(OAuth20Constants.REQUEST_ATTRIBUTE_AUTHENTICATED_PROFILE, profile);
        val mv = callbackAuthorizeViewResolver.resolve(request, response, profile, url);
        assertNotNull(mv);
        assertInstanceOf(RedirectView.class, mv.getView());
    }

    @Test
    void verifyPromptNoneWithProfileNotFreshEnough() {
        val request = new MockHttpServletRequest();
        val response = new MockHttpServletResponse();
        val profile = new DefaultOAuth20UserProfile("casuser");
        profile.addAttribute(CasProtocolConstants.VALIDATION_CAS_MODEL_ATTRIBUTE_NAME_AUTHENTICATION_DATE,
            ZonedDateTime.now(ZoneOffset.UTC).minusHours(1).toString());
        request.setAttribute(OAuth20Constants.REQUEST_ATTRIBUTE_AUTHENTICATED_PROFILE, profile);
        val urls = List.of(
            "https://cas.org/something?" + OAuth20Constants.PROMPT + "=none&" + OidcConstants.MAX_AGE + "=0",
            "https://cas.org/something?" + OAuth20Constants.PROMPT + "=none&" + OidcConstants.MAX_AGE + "=60",
            "https://cas.org/something?" + OAuth20Constants.PROMPT + "=none+login");
        urls.forEach(url -> assertEquals(OidcConstants.LOGIN_REQUIRED,
            callbackAuthorizeViewResolver.resolve(request, response, profile, url).getModel().get(OAuth20Constants.ERROR)));

        val fresh = "https://cas.org/something?" + OAuth20Constants.PROMPT + "=none&" + OidcConstants.MAX_AGE + "=7200";
        assertInstanceOf(RedirectView.class, callbackAuthorizeViewResolver.resolve(request, response, profile, fresh).getView());
    }

    @Test
    void verifyPromptNoneWithoutProfile() {
        val request = new MockHttpServletRequest();
        val url = "https://cas.org/something?" + OAuth20Constants.PROMPT + "=none";
        val response = new MockHttpServletResponse();
        val mv = callbackAuthorizeViewResolver.resolve(request, response, null, url);
        assertNotNull(mv);
        assertEquals(OidcConstants.LOGIN_REQUIRED, mv.getModel().get(OAuth20Constants.ERROR));
    }

    @Test
    void verifyPromptNoneWithoutProfileWithPostResponseMode() throws Throwable {
        val registeredService = getOidcRegisteredService(UUID.randomUUID().toString(), "^https://google\\.com.*");
        servicesManager.save(registeredService);
        val request = new MockHttpServletRequest();
        val response = new MockHttpServletResponse();
        request.addParameter(OAuth20Constants.CLIENT_ID, registeredService.getClientId());
        request.addParameter(OAuth20Constants.REDIRECT_URI, "https://google.com");
        request.addParameter(OAuth20Constants.STATE, "randomState");
        request.addParameter(OAuth20Constants.NONCE, "nonce");
        request.addParameter(OAuth20Constants.RESPONSE_MODE, OAuth20ResponseModeTypes.FORM_POST.getType());
        request.addParameter(OAuth20Constants.PROMPT, "none");
        val builder = new URIBuilder();
        request.getParameterMap().forEach((key, values) -> builder.addParameter(key, values[0]));
        request.setQueryString(builder.build().getQuery());
        val url = HttpRequestUtils.getFullRequestUrl(request);
        val mv = callbackAuthorizeViewResolver.resolve(request, response, null, url);
        assertNotNull(mv);
        assertEquals(CasWebflowConstants.VIEW_ID_POST_RESPONSE, mv.getViewName());
        assertTrue(mv.getModel().containsKey("originalUrl"));
        var parameters = (Map<String, String>) mv.getModel().get("parameters");
        assertEquals(request.getParameter(OAuth20Constants.STATE), parameters.get(OAuth20Constants.STATE));
        assertFalse(parameters.containsKey(OAuth20Constants.NONCE));
    }

    @Test
    void verifyPromptNoneWithoutProfileWithRedirectParam() {
        val request = new MockHttpServletRequest();
        request.addParameter(OAuth20Constants.REDIRECT_URI, "https://google.com");
        val url = "https://cas.org/something?" + OAuth20Constants.PROMPT + "=none";
        val response = new MockHttpServletResponse();
        val mv = callbackAuthorizeViewResolver.resolve(request, response, null, url);
        assertNotNull(mv);
        assertEquals(OidcConstants.LOGIN_REQUIRED, mv.getModel().get(OAuth20Constants.ERROR));
    }

    @Test
    void verifyPromptNoneWithoutProfileRedirectsOnce() {
        val registeredService = getOidcRegisteredService(UUID.randomUUID().toString(), "^https://client\\.example\\.org/cb.*");
        servicesManager.save(registeredService);
        val request = new MockHttpServletRequest();
        request.addParameter(OAuth20Constants.CLIENT_ID, registeredService.getClientId());
        request.addParameter(OAuth20Constants.REDIRECT_URI, "https://client.example.org/cb?x=1");
        request.addParameter(OAuth20Constants.STATE, "s1");
        request.addParameter(OAuth20Constants.PROMPT, OidcConstants.PROMPT_NONE);
        val url = "https://cas.org/something?" + OAuth20Constants.PROMPT + "=none";
        val mv = callbackAuthorizeViewResolver.resolve(request, new MockHttpServletResponse(), null, url);
        val view = assertInstanceOf(RedirectView.class, mv.getView());
        assertEquals("https://client.example.org/cb?x=1", view.getUrl());
        assertEquals(OidcConstants.LOGIN_REQUIRED, mv.getModel().get(OAuth20Constants.ERROR));
        assertEquals("s1", mv.getModel().get(OAuth20Constants.STATE));

        val unregistered = new MockHttpServletRequest();
        unregistered.addParameter(OAuth20Constants.CLIENT_ID, registeredService.getClientId());
        unregistered.addParameter(OAuth20Constants.REDIRECT_URI, "https://attacker.example.org/cb");
        unregistered.addParameter(OAuth20Constants.PROMPT, OidcConstants.PROMPT_NONE);
        val refused = callbackAuthorizeViewResolver.resolve(unregistered, new MockHttpServletResponse(), null, url);
        assertFalse(refused.getView() instanceof RedirectView);
        assertEquals(OidcConstants.LOGIN_REQUIRED, refused.getModel().get(OAuth20Constants.ERROR));
    }

    /**
     * The {@code login_required} answer to an implicit {@code prompt=none} request goes to the fragment, where the client
     * of a token response type reads its answer, unless the request asks for another response mode.
     */
    @Test
    void verifyPromptNoneWithoutProfileAnswersImplicitRequestInFragment() {
        val registeredService = getOidcRegisteredService(UUID.randomUUID().toString(), "^https://client\\.example\\.org/cb.*");
        servicesManager.save(registeredService);
        val request = new MockHttpServletRequest();
        request.addParameter(OAuth20Constants.CLIENT_ID, registeredService.getClientId());
        request.addParameter(OAuth20Constants.REDIRECT_URI, "https://client.example.org/cb");
        request.addParameter(OAuth20Constants.RESPONSE_TYPE, "id_token token");
        request.addParameter(OAuth20Constants.STATE, "s1");
        request.addParameter(OAuth20Constants.PROMPT, OidcConstants.PROMPT_NONE);
        val url = "https://cas.org/something?" + OAuth20Constants.PROMPT + "=none";
        val mv = callbackAuthorizeViewResolver.resolve(request, new MockHttpServletResponse(), null, url);
        val view = assertInstanceOf(RedirectView.class, mv.getView());
        assertTrue(mv.getModel().isEmpty());
        val fragment = URI.create(Objects.requireNonNull(view.getUrl())).getRawFragment();
        assertTrue(fragment.startsWith("error=login_required&state=s1"), fragment);

        request.addParameter(OAuth20Constants.RESPONSE_MODE, OAuth20ResponseModeTypes.FORM_POST.getType());
        val posted = callbackAuthorizeViewResolver.resolve(request, new MockHttpServletResponse(), null, url);
        assertEquals(CasWebflowConstants.VIEW_ID_POST_RESPONSE, posted.getViewName());
    }

    @Test
    void verifyPromptNoneWithoutProfileToLoopbackRedirectUriOnAnotherPort() {
        val registeredService = getOidcRegisteredService(UUID.randomUUID().toString(), "http://127.0.0.1:8080/callback");
        servicesManager.save(registeredService);
        val request = new MockHttpServletRequest();
        request.addParameter(OAuth20Constants.CLIENT_ID, registeredService.getClientId());
        request.addParameter(OAuth20Constants.REDIRECT_URI, "http://127.0.0.1:53111/callback");
        request.addParameter(OAuth20Constants.PROMPT, OidcConstants.PROMPT_NONE);
        val url = "https://cas.org/something?" + OAuth20Constants.PROMPT + "=none";
        val mv = callbackAuthorizeViewResolver.resolve(request, new MockHttpServletResponse(), null, url);
        val view = assertInstanceOf(RedirectView.class, mv.getView());
        assertEquals("http://127.0.0.1:53111/callback", view.getUrl());
        assertEquals(OidcConstants.LOGIN_REQUIRED, mv.getModel().get(OAuth20Constants.ERROR));
    }

    /**
     * The authorize URL of a request object carries no prompt; the callback carries the request object, whose
     * {@code prompt=none} is answered with {@code login_required} at its redirect URI instead of another gateway login.
     */
    @Test
    void verifyPromptNoneOfRequestObjectWithoutProfile() throws Throwable {
        val registeredService = getOidcRegisteredService(UUID.randomUUID().toString(), "^https://client\\.example\\.org/cb.*");
        registeredService.setClientSecrets(new ArrayList<>());
        registeredService.setClientSecret(RandomUtils.randomAlphanumeric(64));
        servicesManager.save(registeredService);
        val claims = withRequestObjectClaims(registeredService.getClientId(), new JWTClaimsSet.Builder()
            .claim(OAuth20Constants.CLIENT_ID, registeredService.getClientId())
            .claim(OAuth20Constants.REDIRECT_URI, "https://client.example.org/cb")
            .claim(OAuth20Constants.STATE, "s1")
            .claim(OAuth20Constants.PROMPT, OidcConstants.PROMPT_NONE)
            .build());
        val jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(registeredService.getClientSecret().getBytes(StandardCharsets.UTF_8)));

        val request = new MockHttpServletRequest();
        request.addParameter(OAuth20Constants.CLIENT_ID, registeredService.getClientId());
        request.addParameter(OAuth20Constants.REQUEST, jwt.serialize());
        val url = "https://cas.org/something?" + OAuth20Constants.CLIENT_ID + '=' + registeredService.getClientId();
        val mv = callbackAuthorizeViewResolver.resolve(request, new MockHttpServletResponse(), null, url);
        assertEquals("https://client.example.org/cb", assertInstanceOf(RedirectView.class, mv.getView()).getUrl());
        assertEquals(OidcConstants.LOGIN_REQUIRED, mv.getModel().get(OAuth20Constants.ERROR));
        assertEquals("s1", mv.getModel().get(OAuth20Constants.STATE));
    }

    /**
     * The {@code prompt=none} of a pushed authorization request is answered with {@code login_required} at the redirect
     * URI and with the state of the pushed request, which the authorize URL does not carry. A {@code prompt} of the pushed
     * request replaces the one of the authorize URL.
     */
    @Test
    void verifyPromptNoneOfPushedAuthorizationRequestWithoutProfile() throws Throwable {
        val registeredService = getOidcRegisteredService(UUID.randomUUID().toString(), "^https://client\\.example\\.org/cb.*");
        servicesManager.save(registeredService);
        val holder = AccessTokenRequestContext.builder()
            .clientId(registeredService.getClientId())
            .service(RegisteredServiceTestUtils.getService())
            .authentication(RegisteredServiceTestUtils.getAuthentication("casuser", Map.of(OAuth20Constants.STATE, List.of("s2"))))
            .registeredService(registeredService)
            .grantType(OAuth20GrantTypes.AUTHORIZATION_CODE)
            .responseType(OAuth20ResponseTypes.CODE)
            .redirectUri("https://client.example.org/cb")
            .build();
        holder.getParameters().put(OAuth20Constants.PROMPT, OidcConstants.PROMPT_NONE);
        val ticket = ((OidcPushedAuthorizationRequestFactory) defaultTicketFactory.get(OidcPushedAuthorizationRequest.class)).create(holder);
        ticketRegistry.addTicket(ticket);

        val request = new MockHttpServletRequest();
        request.addParameter(OAuth20Constants.CLIENT_ID, registeredService.getClientId());
        request.addParameter(OidcConstants.REQUEST_URI, ticket.getId());
        val url = "https://cas.org/something?" + OAuth20Constants.CLIENT_ID + '=' + registeredService.getClientId();
        val mv = callbackAuthorizeViewResolver.resolve(request, new MockHttpServletResponse(), null, url);
        assertEquals("https://client.example.org/cb", assertInstanceOf(RedirectView.class, mv.getView()).getUrl());
        assertEquals(OidcConstants.LOGIN_REQUIRED, mv.getModel().get(OAuth20Constants.ERROR));
        assertEquals("s2", mv.getModel().get(OAuth20Constants.STATE));

        holder.getParameters().put(OidcConstants.MAX_AGE, "0");
        val freshLoginTicket = ((OidcPushedAuthorizationRequestFactory) defaultTicketFactory.get(OidcPushedAuthorizationRequest.class)).create(holder);
        ticketRegistry.addTicket(freshLoginTicket);
        val freshLoginRequest = new MockHttpServletRequest();
        freshLoginRequest.addParameter(OAuth20Constants.CLIENT_ID, registeredService.getClientId());
        freshLoginRequest.addParameter(OidcConstants.REQUEST_URI, freshLoginTicket.getId());
        val profile = new DefaultOAuth20UserProfile("casuser");
        freshLoginRequest.setAttribute(OAuth20Constants.REQUEST_ATTRIBUTE_AUTHENTICATED_PROFILE, profile);
        val refused = callbackAuthorizeViewResolver.resolve(freshLoginRequest, new MockHttpServletResponse(), profile, url);
        assertEquals(OidcConstants.LOGIN_REQUIRED, refused.getModel().get(OAuth20Constants.ERROR));

        holder.getParameters().put(OAuth20Constants.PROMPT, OidcConstants.PROMPT_CONSENT);
        holder.getParameters().remove(OidcConstants.MAX_AGE);
        val consentTicket = ((OidcPushedAuthorizationRequestFactory) defaultTicketFactory.get(OidcPushedAuthorizationRequest.class)).create(holder);
        ticketRegistry.addTicket(consentTicket);
        val consentRequest = new MockHttpServletRequest();
        consentRequest.addParameter(OAuth20Constants.CLIENT_ID, registeredService.getClientId());
        consentRequest.addParameter(OidcConstants.REQUEST_URI, consentTicket.getId());
        val promptNoneUrl = url + '&' + OAuth20Constants.PROMPT + '=' + OidcConstants.PROMPT_NONE;
        val resumed = callbackAuthorizeViewResolver.resolve(consentRequest, new MockHttpServletResponse(), null, promptNoneUrl);
        assertNull(resumed.getModel().get(OAuth20Constants.ERROR));
        assertEquals(promptNoneUrl, assertInstanceOf(RedirectView.class, resumed.getView()).getUrl());
    }

    /**
     * The callback of a new login meets the fresh login that a pushed request asked for, whether or not the profile carries
     * its authentication date.
     */
    @Test
    void verifyNewLoginMeetsFreshLoginOfPushedAuthorizationRequest() throws Throwable {
        val registeredService = getOidcRegisteredService(UUID.randomUUID().toString(), "^https://client\\.example\\.org/cb.*");
        servicesManager.save(registeredService);
        val holder = AccessTokenRequestContext.builder()
            .clientId(registeredService.getClientId())
            .service(RegisteredServiceTestUtils.getService())
            .authentication(RegisteredServiceTestUtils.getAuthentication())
            .registeredService(registeredService)
            .grantType(OAuth20GrantTypes.AUTHORIZATION_CODE)
            .responseType(OAuth20ResponseTypes.CODE)
            .redirectUri("https://client.example.org/cb")
            .build();
        holder.getParameters().put(OAuth20Constants.PROMPT, OidcConstants.PROMPT_LOGIN);
        val ticket = ((OidcPushedAuthorizationRequestFactory) defaultTicketFactory.get(OidcPushedAuthorizationRequest.class)).create(holder);
        ticketRegistry.addTicket(ticket);

        val request = new MockHttpServletRequest();
        request.addParameter(OAuth20Constants.CLIENT_ID, registeredService.getClientId());
        request.addParameter(OidcConstants.REQUEST_URI, ticket.getId());
        val response = new MockHttpServletResponse();
        OidcEmbeddedFreshLogin.recordRequested(request, response, oauthDistributedSessionStore);
        val profile = new DefaultOAuth20UserProfile("casuser");
        assertFalse(OidcEmbeddedFreshLogin.isMet(request, oauthDistributedSessionStore, profile));

        request.setAttribute(OAuth20Constants.REQUEST_ATTRIBUTE_NEW_LOGIN, Boolean.TRUE);
        val url = "https://cas.org/something?" + OAuth20Constants.CLIENT_ID + '=' + registeredService.getClientId();
        assertInstanceOf(RedirectView.class, callbackAuthorizeViewResolver.resolve(request, response, profile, url).getView());
        assertTrue(OidcEmbeddedFreshLogin.isMet(request, oauthDistributedSessionStore, profile));
    }

    @Test
    void verifyPromptLogin() {
        val request = new MockHttpServletRequest();
        val url = "https://cas.org/something?" + OAuth20Constants.PROMPT + "=login%20consent&" + OidcConstants.MAX_AGE + "=0";
        val response = new MockHttpServletResponse();
        val mv = callbackAuthorizeViewResolver.resolve(request, response, null, url);
        assertEquals(url, assertInstanceOf(RedirectView.class, mv.getView()).getUrl());

        val profile = new DefaultOAuth20UserProfile("casuser");
        request.setAttribute(OAuth20Constants.REQUEST_ATTRIBUTE_AUTHENTICATED_PROFILE, profile);
        request.setAttribute(OAuth20Constants.REQUEST_ATTRIBUTE_NEW_LOGIN, Boolean.FALSE);
        val afterSingleSignOn = callbackAuthorizeViewResolver.resolve(request, response, profile, url);
        assertEquals(url, assertInstanceOf(RedirectView.class, afterSingleSignOn.getView()).getUrl());

        request.setAttribute(OAuth20Constants.REQUEST_ATTRIBUTE_NEW_LOGIN, Boolean.TRUE);
        val afterLogin = callbackAuthorizeViewResolver.resolve(request, response, profile, url);
        assertEquals("https://cas.org/something?" + OAuth20Constants.PROMPT + "=consent",
            assertInstanceOf(RedirectView.class, afterLogin.getView()).getUrl());
    }
}
