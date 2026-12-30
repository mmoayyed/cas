package org.apereo.cas.oidc.web.controllers.authorize;

import module java.base;
import org.apereo.cas.mock.MockTicketGrantingTicket;
import org.apereo.cas.oidc.AbstractOidcTests;
import org.apereo.cas.oidc.OidcConstants;
import org.apereo.cas.oidc.jwks.OidcJsonWebKeyCacheKey;
import org.apereo.cas.oidc.jwks.OidcJsonWebKeyUsage;
import org.apereo.cas.oidc.util.OidcEmbeddedFreshLogin;
import org.apereo.cas.services.OidcRegisteredService;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20ResponseModeTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.support.oauth.profile.DefaultOAuth20UserProfile;
import org.apereo.cas.support.oauth.profile.OAuth20UserProfile;
import org.apereo.cas.ticket.TicketGrantingTicket;
import org.apereo.cas.ticket.accesstoken.OAuth20AccessToken;
import org.apereo.cas.ticket.code.OAuth20Code;
import org.apereo.cas.util.jwt.JsonWebTokenSigner;
import org.apereo.cas.validation.CasProtocolViewFactory;
import org.apereo.cas.web.flow.CasWebflowConstants;
import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jwt.JWTClaimsSet;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.jose4j.jwk.PublicJsonWebKey;
import org.jose4j.jwt.JwtClaims;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.View;
import org.springframework.web.servlet.view.RedirectView;
import org.springframework.web.util.UriUtils;
import jakarta.servlet.http.Cookie;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * This is {@link OidcAuthorizeEndpointControllerTests}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@Tag("OIDCWeb")
class OidcAuthorizeEndpointControllerTests {

    @Nested
    @TestPropertySource(properties = "cas.authn.oidc.discovery.require-pushed-authorization-requests=true")
    class PushedAuthorizationRequests extends AbstractOidcTests {
        @Test
        void verifyBadEndpointRequest() throws Exception {
            val id = UUID.randomUUID().toString();
            val result = mockMvc.perform(get("/cas/oidc/" + OidcConstants.AUTHORIZE_URL)
                    .param(OAuth20Constants.CLIENT_ID, id)
                    .with(withHttpRequestProcessor()))
                .andReturn();
            assertEquals(HttpStatus.FORBIDDEN.value(), result.getResponse().getStatus());
        }

        /**
         * Pushed authorization requests are required at every path that reaches the authorization endpoint, an encoded
         * one or the OAuth one under the OpenID Connect base path included, for a valid authorization request of a
         * registered client; a path with path parameters is refused too, by the issuer check, which does not accept it.
         */
        @Test
        void verifyEncodedAndOAuthEndpointRequests() throws Exception {
            val id = UUID.randomUUID().toString();
            servicesManager.save(getOidcRegisteredService(id));
            for (val uri : List.of("/cas/oidc/oidcAuthoriz%65", "/cas/oidc/" + OAuth20Constants.AUTHORIZE_URL)) {
                val result = mockMvc.perform(get(URI.create(uri))
                        .param(OAuth20Constants.CLIENT_ID, id)
                        .param(OAuth20Constants.REDIRECT_URI, "https://oauth.example.org/callback")
                        .param(OAuth20Constants.RESPONSE_TYPE, OAuth20Constants.CODE)
                        .param(OAuth20Constants.SCOPE, OidcConstants.StandardScopes.OPENID.getScope())
                        .with(withHttpRequestProcessor()))
                    .andReturn();
                assertEquals(HttpStatus.FORBIDDEN.value(), result.getResponse().getStatus(), uri);
            }
            val decorated = mockMvc.perform(get(URI.create("/cas/oidc/" + OidcConstants.AUTHORIZE_URL + ";x=y"))
                    .param(OAuth20Constants.CLIENT_ID, id)
                    .param(OAuth20Constants.REDIRECT_URI, "https://oauth.example.org/callback")
                    .param(OAuth20Constants.RESPONSE_TYPE, OAuth20Constants.CODE)
                    .param(OAuth20Constants.SCOPE, OidcConstants.StandardScopes.OPENID.getScope())
                    .with(withHttpRequestProcessor()))
                .andReturn();
            assertEquals(HttpStatus.BAD_REQUEST.value(), decorated.getResponse().getStatus());
            assertNull(decorated.getResponse().getHeader(HttpHeaders.LOCATION));
        }

        /**
         * The OAuth authorization endpoint outside of the OpenID Connect base path does not let an OpenID Connect client
         * skip a pushed authorization request, with a GET or a POST.
         */
        @Test
        void verifyOAuthEndpointRequestsOfOidcClients() throws Exception {
            val id = UUID.randomUUID().toString();
            servicesManager.save(getOidcRegisteredService(id));
            for (val request : List.of(get("/cas" + OAuth20Constants.BASE_OAUTH20_URL + '/' + OAuth20Constants.AUTHORIZE_URL),
                post("/cas" + OAuth20Constants.BASE_OAUTH20_URL + '/' + OAuth20Constants.AUTHORIZE_URL))) {
                val result = mockMvc.perform(request
                        .param(OAuth20Constants.CLIENT_ID, id)
                        .param(OAuth20Constants.REDIRECT_URI, "https://oauth.example.org/callback")
                        .param(OAuth20Constants.RESPONSE_TYPE, OAuth20Constants.CODE)
                        .param(OAuth20Constants.SCOPE, OidcConstants.StandardScopes.OPENID.getScope())
                        .with(withHttpRequestProcessor()))
                    .andReturn();
                assertEquals(HttpStatus.FORBIDDEN.value(), result.getResponse().getStatus());
            }
        }

    }

    /**
     * The view that answers a client with a form posted to its redirect URI, as {@code CasValidationAutoConfiguration}
     * defines it outside of tests, so that a {@code form_post} response renders here as it does in CAS.
     */
    @TestConfiguration(value = "PostResponseViewTestConfiguration", proxyBeanMethods = false)
    static class PostResponseViewTestConfiguration {
        @Bean
        public View casPostResponseView(
            @Qualifier(CasProtocolViewFactory.BEAN_NAME_THYMELEAF_VIEW_FACTORY)
            final CasProtocolViewFactory casProtocolViewFactory,
            final ConfigurableApplicationContext applicationContext) {
            return casProtocolViewFactory.create(applicationContext, "protocol/" + CasWebflowConstants.VIEW_ID_POST_RESPONSE);
        }
    }

    /**
     * Denying consent answers the client with {@code access_denied} at the redirect URI of the authorization request, as
     * granting it would: the pushed authorization request or the request object decides the redirect URI, the state and
     * the response mode, and the issuer is sent as in any other authorization response (RFC 9207). Granting it issues a
     * code bound to the redirect URI that the pushed authorization request or the request object named, which the token
     * request must then repeat.
     */
    @Nested
    @Import(PostResponseViewTestConfiguration.class)
    @TestPropertySource(properties = "cas.authn.oidc.discovery.authorization-response-issuer-parameter-supported=true")
    class ConsentDenialRequests extends AbstractOidcTests {
        private static final String ISSUER = "https://sso.example.org/cas/oidc";

        private static final String STATE = "D3n!ed state";

        @Test
        void verifyDeniedPushedAuthorizationRequest() throws Throwable {
            val id = UUID.randomUUID().toString();
            val service = getOidcRegisteredService(id);
            service.setBypassApprovalPrompt(false);
            servicesManager.save(service);

            val pushed = mockMvc.perform(post("/cas/oidc/" + OidcConstants.PUSHED_AUTHORIZE_URL)
                    .param(OAuth20Constants.CLIENT_ID, id)
                    .param(OAuth20Constants.CLIENT_SECRET, service.getClientSecrets().getFirst().getValue())
                    .param(OAuth20Constants.REDIRECT_URI, "https://oauth.example.org/pushed")
                    .param(OAuth20Constants.RESPONSE_TYPE, OAuth20ResponseTypes.CODE.getType())
                    .param(OAuth20Constants.RESPONSE_MODE, OAuth20ResponseModeTypes.FORM_POST.getType())
                    .param(OAuth20Constants.SCOPE, "openid profile")
                    .param(OAuth20Constants.STATE, STATE)
                    .with(withHttpRequestProcessor()))
                .andReturn();
            assertEquals(HttpStatus.CREATED.value(), pushed.getResponse().getStatus());
            val requestUri = JsonPath.read(pushed.getResponse().getContentAsString(), "$.request_uri").toString();

            val session = seedAuthenticatedSession(id);
            val authorizeUrl = "https://sso.example.org/cas/oidc/%s?client_id=%s&request_uri=%s".formatted(
                OidcConstants.AUTHORIZE_URL, id, URLEncoder.encode(requestUri, StandardCharsets.UTF_8));
            val result = followDenialLink(authorizeUrl, session);

            val modelAndView = Objects.requireNonNull(result.getModelAndView());
            assertEquals(CasWebflowConstants.VIEW_ID_POST_RESPONSE, modelAndView.getViewName());
            assertEquals("https://oauth.example.org/pushed", modelAndView.getModel().get("originalUrl"));
            val parameters = (Map<?, ?>) modelAndView.getModel().get("parameters");
            assertEquals(OAuth20Constants.ACCESS_DENIED, parameters.get(OAuth20Constants.ERROR));
            assertEquals(STATE, parameters.get(OAuth20Constants.STATE));
            assertEquals(ISSUER, parameters.get(OidcConstants.ISS));
            assertFalse(parameters.containsKey(OAuth20Constants.CODE));
        }

        @Test
        void verifyDeniedRequestObject() throws Throwable {
            val id = UUID.randomUUID().toString();
            val service = getOidcRegisteredService(id);
            service.setBypassApprovalPrompt(false);
            servicesManager.save(service);

            val claims = new JWTClaimsSet.Builder()
                .issuer(id)
                .audience(ISSUER)
                .claim(OAuth20Constants.CLIENT_ID, id)
                .claim(OAuth20Constants.REDIRECT_URI, "https://oauth.example.org/request-object")
                .claim(OAuth20Constants.RESPONSE_TYPE, OAuth20ResponseTypes.CODE.getType())
                .claim(OAuth20Constants.SCOPE, "openid profile")
                .claim(OAuth20Constants.STATE, STATE)
                .build();
            val session = seedAuthenticatedSession(id);
            val authorizeUrl = "https://sso.example.org/cas/oidc/%s?client_id=%s&response_type=code&scope=openid&request=%s".formatted(
                OidcConstants.AUTHORIZE_URL, id, signWithServiceKey(service, claims));
            val redirectUrl = followDenialLink(authorizeUrl, session).getResponse().getRedirectedUrl();
            assertNotNull(redirectUrl);
            val uri = URI.create(redirectUrl);
            assertEquals("https://oauth.example.org/request-object", uri.getScheme() + "://" + uri.getAuthority() + uri.getPath());
            val parameters = getQueryParameters(uri);
            assertEquals(OAuth20Constants.ACCESS_DENIED, parameters.get(OAuth20Constants.ERROR));
            assertEquals(STATE, parameters.get(OAuth20Constants.STATE));
            assertEquals(ISSUER, parameters.get(OidcConstants.ISS));
            assertFalse(parameters.containsKey(OAuth20Constants.CODE));
        }

        @Test
        void verifyPushedAuthorizationRequestBindsRedirectUriToCode() throws Throwable {
            val id = UUID.randomUUID().toString();
            val service = getOidcRegisteredService(id);
            service.setBypassApprovalPrompt(true);
            servicesManager.save(service);

            val pushed = mockMvc.perform(post("/cas/oidc/" + OidcConstants.PUSHED_AUTHORIZE_URL)
                    .param(OAuth20Constants.CLIENT_ID, id)
                    .param(OAuth20Constants.CLIENT_SECRET, service.getClientSecrets().getFirst().getValue())
                    .param(OAuth20Constants.REDIRECT_URI, "https://oauth.example.org/pushed")
                    .param(OAuth20Constants.RESPONSE_TYPE, OAuth20ResponseTypes.CODE.getType())
                    .param(OAuth20Constants.SCOPE, "openid profile")
                    .param(OAuth20Constants.STATE, STATE)
                    .with(withHttpRequestProcessor()))
                .andReturn();
            assertEquals(HttpStatus.CREATED.value(), pushed.getResponse().getStatus());
            val requestUri = JsonPath.read(pushed.getResponse().getContentAsString(), "$.request_uri").toString();

            val authorizeUrl = "https://sso.example.org/cas/oidc/%s?client_id=%s&request_uri=%s".formatted(
                OidcConstants.AUTHORIZE_URL, id, URLEncoder.encode(requestUri, StandardCharsets.UTF_8));
            val code = getIssuedCode(perform(authorizeUrl, seedAuthenticatedSession(id)), "https://oauth.example.org/pushed");
            assertEquals(List.of("https://oauth.example.org/pushed"), code.getAuthentication().getAttributes().get(OAuth20Constants.REDIRECT_URI));
        }

        @Test
        void verifyRequestObjectBindsRedirectUriToCode() throws Throwable {
            val id = UUID.randomUUID().toString();
            val service = getOidcRegisteredService(id);
            service.setBypassApprovalPrompt(true);
            servicesManager.save(service);

            val claims = new JWTClaimsSet.Builder()
                .issuer(id)
                .audience(ISSUER)
                .claim(OAuth20Constants.CLIENT_ID, id)
                .claim(OAuth20Constants.REDIRECT_URI, "https://oauth.example.org/request-object")
                .claim(OAuth20Constants.RESPONSE_TYPE, OAuth20ResponseTypes.CODE.getType())
                .claim(OAuth20Constants.SCOPE, "openid profile")
                .claim(OAuth20Constants.STATE, STATE)
                .jwtID(UUID.randomUUID().toString())
                .build();
            val authorizeUrl = "https://sso.example.org/cas/oidc/%s?client_id=%s&response_type=code&scope=openid&request=%s".formatted(
                OidcConstants.AUTHORIZE_URL, id, signWithServiceKey(service, claims));
            val code = getIssuedCode(perform(authorizeUrl, seedAuthenticatedSession(id)), "https://oauth.example.org/request-object");
            assertEquals(List.of("https://oauth.example.org/request-object"),
                code.getAuthentication().getAttributes().get(OAuth20Constants.REDIRECT_URI));

            val reused = perform(authorizeUrl, seedAuthenticatedSession(id)).getResponse().getRedirectedUrl();
            assertNotNull(reused);
            val parameters = getQueryParameters(URI.create(reused));
            assertEquals(OAuth20Constants.INVALID_REQUEST_OBJECT, parameters.get(OAuth20Constants.ERROR));
            assertFalse(parameters.containsKey(OAuth20Constants.CODE));
        }

        @Test
        void verifyPromptNoneAnswersConsentRequired() throws Throwable {
            val id = UUID.randomUUID().toString();
            val service = getOidcRegisteredService(id);
            service.setBypassApprovalPrompt(false);
            servicesManager.save(service);

            val session = seedAuthenticatedSession(id);
            val authorizeUrl = "https://sso.example.org/cas/oidc/%s?client_id=%s&redirect_uri=%s&response_type=code&scope=openid&prompt=none&state=%s"
                .formatted(OidcConstants.AUTHORIZE_URL, id, URLEncoder.encode("https://oauth.example.org/silent", StandardCharsets.UTF_8),
                    UriUtils.encodeQueryParam(STATE, StandardCharsets.UTF_8));
            val result = perform(authorizeUrl, session);
            assertNotEquals(OidcConstants.CONFIRM_VIEW, Optional.ofNullable(result.getModelAndView()).map(ModelAndView::getViewName).orElse(null));
            val redirectUrl = result.getResponse().getRedirectedUrl();
            assertNotNull(redirectUrl);
            val uri = URI.create(redirectUrl);
            assertEquals("https://oauth.example.org/silent", uri.getScheme() + "://" + uri.getAuthority() + uri.getPath());
            val parameters = getQueryParameters(uri);
            assertEquals(OidcConstants.CONSENT_REQUIRED, parameters.get(OAuth20Constants.ERROR));
            assertEquals(STATE, parameters.get(OAuth20Constants.STATE));
            assertEquals(ISSUER, parameters.get(OidcConstants.ISS));
            assertFalse(parameters.containsKey(OAuth20Constants.CODE));

            val oauthAuthorizeUrl = "https://sso.example.org/cas%s/%s?client_id=%s&redirect_uri=%s&response_type=code&scope=openid&prompt=none&state=%s"
                .formatted(OAuth20Constants.BASE_OAUTH20_URL, OAuth20Constants.AUTHORIZE_URL, id,
                    URLEncoder.encode("https://oauth.example.org/silent", StandardCharsets.UTF_8), UriUtils.encodeQueryParam(STATE, StandardCharsets.UTF_8));
            val oauthResult = perform(oauthAuthorizeUrl, seedAuthenticatedSession(id));
            assertNotEquals(OidcConstants.CONFIRM_VIEW, Optional.ofNullable(oauthResult.getModelAndView()).map(ModelAndView::getViewName).orElse(null));
            val oauthRedirectUrl = oauthResult.getResponse().getRedirectedUrl();
            assertNotNull(oauthRedirectUrl);
            val oauthParameters = getQueryParameters(URI.create(oauthRedirectUrl));
            assertEquals(OidcConstants.CONSENT_REQUIRED, oauthParameters.get(OAuth20Constants.ERROR));
            assertEquals(STATE, oauthParameters.get(OAuth20Constants.STATE));
            assertFalse(oauthParameters.containsKey(OAuth20Constants.CODE));
        }

        /**
         * The request object asks for a fresh login, which a new login met; the record of it is removed once the request
         * is answered, here denied, so the same request object asks for a login again.
         */
        @Test
        void verifyFreshLoginRecordIsRemovedOnceAnswered() throws Throwable {
            val id = UUID.randomUUID().toString();
            val service = getOidcRegisteredService(id);
            service.setBypassApprovalPrompt(false);
            servicesManager.save(service);

            val claims = new JWTClaimsSet.Builder()
                .issuer(id)
                .audience(ISSUER)
                .claim(OAuth20Constants.CLIENT_ID, id)
                .claim(OAuth20Constants.REDIRECT_URI, "https://oauth.example.org/request-object")
                .claim(OAuth20Constants.RESPONSE_TYPE, OAuth20ResponseTypes.CODE.getType())
                .claim(OAuth20Constants.SCOPE, "openid profile")
                .claim(OAuth20Constants.STATE, STATE)
                .claim(OAuth20Constants.PROMPT, OidcConstants.PROMPT_LOGIN)
                .build();
            val requestObject = signWithServiceKey(service, claims);
            val session = seedAuthenticatedSession(id);
            val sessionRequest = new MockHttpServletRequest();
            sessionRequest.setSession(session.session());
            sessionRequest.addParameter(OAuth20Constants.CLIENT_ID, id);
            sessionRequest.addParameter(OAuth20Constants.REQUEST, requestObject);
            val key = OidcEmbeddedFreshLogin.getKey(sessionRequest).orElseThrow();
            OidcEmbeddedFreshLogin.recordMet(sessionRequest, new MockHttpServletResponse(), oauthDistributedSessionStore);
            assertTrue(oauthDistributedSessionStore.get(sessionRequest, key).isPresent());

            val authorizeUrl = "https://sso.example.org/cas/oidc/%s?client_id=%s&response_type=code&scope=openid&request=%s".formatted(
                OidcConstants.AUTHORIZE_URL, id, requestObject);
            val redirectUrl = followDenialLink(authorizeUrl, session).getResponse().getRedirectedUrl();
            assertNotNull(redirectUrl);
            assertEquals(OAuth20Constants.ACCESS_DENIED, getQueryParameters(URI.create(redirectUrl)).get(OAuth20Constants.ERROR));
            assertTrue(oauthDistributedSessionStore.get(sessionRequest, key).isEmpty());
        }

        @Test
        void verifyPromptNoneOfRequestObjectAnswersConsentRequired() throws Throwable {
            val id = UUID.randomUUID().toString();
            val service = getOidcRegisteredService(id);
            service.setBypassApprovalPrompt(false);
            servicesManager.save(service);

            val claims = new JWTClaimsSet.Builder()
                .issuer(id)
                .audience(ISSUER)
                .claim(OAuth20Constants.CLIENT_ID, id)
                .claim(OAuth20Constants.REDIRECT_URI, "https://oauth.example.org/request-object")
                .claim(OAuth20Constants.RESPONSE_TYPE, OAuth20ResponseTypes.CODE.getType())
                .claim(OAuth20Constants.SCOPE, "openid profile")
                .claim(OAuth20Constants.STATE, STATE)
                .claim(OAuth20Constants.PROMPT, OidcConstants.PROMPT_NONE)
                .build();
            val session = seedAuthenticatedSession(id);
            val authorizeUrl = "https://sso.example.org/cas/oidc/%s?client_id=%s&response_type=code&scope=openid&request=%s".formatted(
                OidcConstants.AUTHORIZE_URL, id, signWithServiceKey(service, claims));
            val redirectUrl = perform(authorizeUrl, session).getResponse().getRedirectedUrl();
            assertNotNull(redirectUrl);
            val uri = URI.create(redirectUrl);
            assertEquals("https://oauth.example.org/request-object", uri.getScheme() + "://" + uri.getAuthority() + uri.getPath());
            val parameters = getQueryParameters(uri);
            assertEquals(OidcConstants.CONSENT_REQUIRED, parameters.get(OAuth20Constants.ERROR));
            assertEquals(STATE, parameters.get(OAuth20Constants.STATE));
            assertFalse(parameters.containsKey(OAuth20Constants.CODE));
        }

        @Test
        void verifyPushedRequestOfAnotherClientIsRefused() throws Throwable {
            val pusherId = UUID.randomUUID().toString();
            val pusher = getOidcRegisteredService(pusherId);
            servicesManager.save(pusher);
            val trustedId = UUID.randomUUID().toString();
            val trusted = getOidcRegisteredService(trustedId);
            trusted.setBypassApprovalPrompt(true);
            servicesManager.save(trusted);

            val pushed = mockMvc.perform(post("/cas/oidc/" + OidcConstants.PUSHED_AUTHORIZE_URL)
                    .param(OAuth20Constants.CLIENT_ID, pusherId)
                    .param(OAuth20Constants.CLIENT_SECRET, pusher.getClientSecrets().getFirst().getValue())
                    .param(OAuth20Constants.REDIRECT_URI, "https://oauth.example.org/pusher")
                    .param(OAuth20Constants.RESPONSE_TYPE, OAuth20ResponseTypes.CODE.getType())
                    .param(OAuth20Constants.SCOPE, "openid profile")
                    .param(OAuth20Constants.STATE, STATE)
                    .with(withHttpRequestProcessor()))
                .andReturn();
            assertEquals(HttpStatus.CREATED.value(), pushed.getResponse().getStatus());
            val requestUri = JsonPath.read(pushed.getResponse().getContentAsString(), "$.request_uri").toString();

            val session = seedAuthenticatedSession(trustedId);
            val authorizeUrl = "https://sso.example.org/cas/oidc/%s?client_id=%s&request_uri=%s".formatted(
                OidcConstants.AUTHORIZE_URL, trustedId, URLEncoder.encode(requestUri, StandardCharsets.UTF_8));
            val result = perform(authorizeUrl, session);
            val redirectUrl = Objects.toString(result.getResponse().getRedirectedUrl(), StringUtils.EMPTY);
            assertFalse(redirectUrl.startsWith("https://oauth.example.org/pusher"), redirectUrl);
            assertFalse(redirectUrl.contains(OAuth20Constants.CODE + '='), redirectUrl);
            Optional.ofNullable(result.getModelAndView()).ifPresent(modelAndView -> {
                assertNotEquals(CasWebflowConstants.VIEW_ID_POST_RESPONSE, modelAndView.getViewName());
                assertNotEquals("https://oauth.example.org/pusher", modelAndView.getModel().get("originalUrl"));
            });
        }

        private OAuth20Code getIssuedCode(final MvcResult result, final String redirectUri) {
            val redirectUrl = result.getResponse().getRedirectedUrl();
            assertNotNull(redirectUrl, () -> "%s %s".formatted(result.getResponse().getStatus(), result.getModelAndView()));
            val uri = URI.create(redirectUrl);
            assertEquals(redirectUri, uri.getScheme() + "://" + uri.getAuthority() + uri.getPath());
            val parameters = getQueryParameters(uri);
            assertEquals(STATE, parameters.get(OAuth20Constants.STATE));
            val code = ticketRegistry.getTicket(parameters.get(OAuth20Constants.CODE), OAuth20Code.class);
            assertNotNull(code);
            return code;
        }

        private static Map<String, String> getQueryParameters(final URI uri) {
            return Arrays.stream(uri.getRawQuery().split("&"))
                .map(entry -> entry.split("=", 2))
                .collect(Collectors.toMap(entry -> entry[0], entry -> URLDecoder.decode(entry[1], StandardCharsets.UTF_8)));
        }

        private BrowserSession seedAuthenticatedSession(final String clientId) throws Throwable {
            val session = new MockHttpSession();
            val request = getHttpRequestForEndpoint(OidcConstants.AUTHORIZE_URL);
            request.setContextPath("/cas");
            request.setSession(session);
            val response = new MockHttpServletResponse();
            val ticket = new MockTicketGrantingTicket("casuser");
            ticketRegistry.addTicket(ticket);
            val profile = new DefaultOAuth20UserProfile("casuser", OAuth20UserProfile.BASIC_PROFILE_HANDLER_NAME);
            profile.addAttribute(TicketGrantingTicket.class.getName(), ticket.getId());
            profile.addAttribute(OAuth20Constants.PROFILE_ATTRIBUTE_CLIENT_ID, clientId);
            oauthDistributedSessionStore.set(request, response, OAuth20Constants.SESSION_ATTRIBUTE_AUTHENTICATED_PROFILE, profile);
            ClientInfoHolder.setClientInfo(ClientInfo.from(request));
            assertNotNull(ticketGrantingTicketCookieGenerator.addCookie(request, response, ticket.getId()));
            return new BrowserSession(session, List.of(response.getCookies()));
        }

        /**
         * Open the authorization request as a browser does, which shows the consent view, and follow its deny link as it is.
         *
         * @param authorizeUrl the authorization request
         * @param session      the session of the user
         * @return the result of the deny link
         * @throws Exception the exception
         */
        private MvcResult followDenialLink(final String authorizeUrl, final BrowserSession session) throws Exception {
            val consent = perform(authorizeUrl, session);
            val modelAndView = Objects.requireNonNull(consent.getModelAndView());
            assertEquals(OidcConstants.CONFIRM_VIEW, modelAndView.getViewName());
            val deniedUrl = modelAndView.getModel().get("deniedApprovalUrl").toString();
            assertTrue(deniedUrl.startsWith(authorizeUrl.substring(0, authorizeUrl.indexOf('?') + 1)), deniedUrl);
            assertTrue(deniedUrl.contains(OAuth20Constants.DENY_APPROVAL_PROMPT + "=true"), deniedUrl);
            assertTrue(deniedUrl.contains(OAuth20Constants.SCOPES_APPROVAL_KEY + '='), deniedUrl);
            assertFalse(deniedUrl.contains(modelAndView.getModel().get("approvalKey").toString()), deniedUrl);
            return perform(deniedUrl, session);
        }

        private MvcResult perform(final String url, final BrowserSession session) throws Exception {
            return mockMvc.perform(get(URI.create(url))
                    .session(session.session())
                    .cookie(session.cookies().toArray(Cookie[]::new))
                    .header(HttpHeaders.USER_AGENT, "MSIE")
                    .with(withHttpRequestProcessor()))
                .andReturn();
        }

        private String signWithServiceKey(final OidcRegisteredService service, final JWTClaimsSet claims) throws Exception {
            val serviceJsonWebKeys = oidcServiceJsonWebKeystoreCache.get(new OidcJsonWebKeyCacheKey(service, OidcJsonWebKeyUsage.SIGNING));
            val jsonWebKey = (PublicJsonWebKey) serviceJsonWebKeys.orElseThrow().getJsonWebKeys()
                .stream()
                .filter(key -> !OidcJsonWebKeyUsage.ENCRYPTION.is(key))
                .findFirst()
                .orElseThrow();
            return JsonWebTokenSigner
                .builder()
                .key(jsonWebKey.getPrivateKey())
                .algorithm(jsonWebKey.getAlgorithm())
                .build()
                .sign(JwtClaims.parse(withRequestObjectClaims(service.getClientId(), claims).toString()));
        }

        private record BrowserSession(MockHttpSession session, List<Cookie> cookies) {
        }
    }

    @Nested
    class DefaultAuthorizationRequests extends AbstractOidcTests {
        @Test
        void verifyBadEndpointRequest() throws Exception {
            val result = mockMvc.perform(get("/cas/unknown/" + OidcConstants.AUTHORIZE_URL)
                    .with(withHttpRequestProcessor()))
                .andReturn();
            assertEquals(HttpStatus.FORBIDDEN.value(), result.getResponse().getStatus());
        }

        @Test
        void verifyUnknownPrompt() throws Exception {
            val id = UUID.randomUUID().toString();
            val service = getOidcRegisteredService(id);
            service.setBypassApprovalPrompt(true);
            servicesManager.save(service);

            val result = mockMvc.perform(get("/cas/oidc/" + OidcConstants.AUTHORIZE_URL)
                    .param(OAuth20Constants.CLIENT_ID, id)
                    .param(OAuth20Constants.PROMPT, "unknown")
                    .with(withHttpRequestProcessor()))
                .andReturn();
            assertEquals(HttpStatus.BAD_REQUEST.value(), result.getResponse().getStatus());
            assertTrue(result.getResponse().getContentAsString().contains(OAuth20Constants.INVALID_REQUEST));
        }

        @Test
        void verify() throws Throwable {
            val id = UUID.randomUUID().toString();
            val mockRequest = getHttpRequestForEndpoint(OidcConstants.AUTHORIZE_URL);
            mockRequest.setMethod(HttpMethod.GET.name());
            mockRequest.setParameter(OAuth20Constants.CLIENT_ID, id);
            mockRequest.setParameter(OAuth20Constants.REDIRECT_URI, "https://oauth.example.org/");
            mockRequest.setParameter(OAuth20Constants.RESPONSE_TYPE, OAuth20ResponseTypes.TOKEN.name().toLowerCase(Locale.ENGLISH));
            mockRequest.setContextPath("/cas");
            val mockResponse = new MockHttpServletResponse();

            val oauthContext = oidcConfigurationContext;
            oauthContext.getCasProperties().getAuthn().getOauth().getSessionReplication().getCookie().setAutoConfigureCookiePath(false);
            oauthContext.getOauthDistributedSessionCookieGenerator().setCookiePath(StringUtils.EMPTY);

            val service = getOidcRegisteredService(id);
            service.setBypassApprovalPrompt(true);
            servicesManager.save(service);

            val profile = new DefaultOAuth20UserProfile("casuser", OAuth20UserProfile.BASIC_PROFILE_HANDLER_NAME);

            val ticket = new MockTicketGrantingTicket("casuser");
            ticketRegistry.addTicket(ticket);
            profile.addAttribute(TicketGrantingTicket.class.getName(), ticket.getId());
            seedAuthorizeRequest(mockRequest, mockResponse, profile, ticket.getId());

            val result = performAuthorizeFlow(mockRequest, mockResponse);
            val url = getRedirectUrl(result);
            assertNotNull(url);
            assertTrue(url.startsWith("https://oauth.example.org/"));
            val fragment = URI.create(url).getFragment();
            assertTrue(fragment.contains(OAuth20Constants.ACCESS_TOKEN));
            assertTrue(fragment.contains(OAuth20Constants.EXPIRES_IN));
            assertTrue(fragment.contains(OAuth20Constants.TOKEN_TYPE));
        }

        @Test
        void verifyRegistrationScopesNeedRegistration() throws Throwable {
            val withheld = authorizeWithScopes(Set.of());
            assertFalse(withheld.contains(OidcConstants.CLIENT_REGISTRATION_SCOPE));
            assertFalse(withheld.contains(OidcConstants.CLIENT_CONFIGURATION_SCOPE));
            assertTrue(withheld.contains(OidcConstants.StandardScopes.OPENID.getScope()));

            val granted = authorizeWithScopes(Set.of(OidcConstants.CLIENT_REGISTRATION_SCOPE));
            assertTrue(granted.contains(OidcConstants.CLIENT_REGISTRATION_SCOPE));
            assertFalse(granted.contains(OidcConstants.CLIENT_CONFIGURATION_SCOPE));
        }

        private Set<String> authorizeWithScopes(final Set<String> registeredScopes) throws Throwable {
            val id = UUID.randomUUID().toString();
            val mockRequest = getHttpRequestForEndpoint(OidcConstants.AUTHORIZE_URL);
            mockRequest.setMethod(HttpMethod.GET.name());
            mockRequest.setParameter(OAuth20Constants.CLIENT_ID, id);
            mockRequest.setParameter(OAuth20Constants.REDIRECT_URI, "https://oauth.example.org/");
            mockRequest.setParameter(OAuth20Constants.RESPONSE_TYPE, OAuth20ResponseTypes.TOKEN.name().toLowerCase(Locale.ENGLISH));
            mockRequest.setParameter(OAuth20Constants.SCOPE, String.join(" ", OidcConstants.StandardScopes.OPENID.getScope(),
                OidcConstants.CLIENT_REGISTRATION_SCOPE, OidcConstants.CLIENT_CONFIGURATION_SCOPE));
            mockRequest.setContextPath("/cas");
            val mockResponse = new MockHttpServletResponse();

            oidcConfigurationContext.getCasProperties().getAuthn().getOauth().getSessionReplication().getCookie().setAutoConfigureCookiePath(false);
            oidcConfigurationContext.getOauthDistributedSessionCookieGenerator().setCookiePath(StringUtils.EMPTY);

            val service = getOidcRegisteredService(id);
            service.setBypassApprovalPrompt(true);
            service.getScopes().addAll(registeredScopes);
            servicesManager.save(service);

            val profile = new DefaultOAuth20UserProfile("casuser", OAuth20UserProfile.BASIC_PROFILE_HANDLER_NAME);
            val ticket = new MockTicketGrantingTicket("casuser");
            ticketRegistry.addTicket(ticket);
            profile.addAttribute(TicketGrantingTicket.class.getName(), ticket.getId());
            seedAuthorizeRequest(mockRequest, mockResponse, profile, ticket.getId());

            val url = getRedirectUrl(performAuthorizeFlow(mockRequest, mockResponse));
            assertNotNull(url);
            val accessToken = Arrays.stream(URI.create(url).getFragment().split("&"))
                .map(entry -> entry.split("=", 2))
                .filter(entry -> entry.length == 2 && OAuth20Constants.ACCESS_TOKEN.equals(entry[0]))
                .map(entry -> URLDecoder.decode(entry[1], StandardCharsets.UTF_8))
                .findFirst()
                .orElseThrow();
            return Objects.requireNonNull(ticketRegistry.getTicket(accessToken, OAuth20AccessToken.class)).getScopes();
        }

        private MvcResult performRequest(final MockHttpServletRequest request,
                                         final MockHttpServletResponse response)
                throws Exception {
            val builder = request(HttpMethod.valueOf(request.getMethod()), request.getRequestURI())
                .with(mockRequest -> {
                    mockRequest.setScheme(request.getScheme());
                    mockRequest.setServerName(request.getServerName());
                    mockRequest.setServerPort(request.getServerPort());
                    mockRequest.setContextPath(request.getContextPath());
                    return mockRequest;
                });
            val parameterNames = request.getParameterNames();
            while (parameterNames.hasMoreElements()) {
                val parameterName = parameterNames.nextElement();
                val parameterValues = request.getParameterValues(parameterName);
                if (parameterValues != null) {
                    builder.param(parameterName, parameterValues);
                }
            }
            Optional.ofNullable(request.getHeader(HttpHeaders.USER_AGENT)).ifPresent(agent -> builder.header(HttpHeaders.USER_AGENT, agent));
            if (request.getSession(false) instanceof final MockHttpSession session) {
                builder.session(session);
            }
            if (request.getCookies() != null) {
                builder.cookie(request.getCookies());
            }
            if (response.getCookies().length > 0) {
                builder.cookie(response.getCookies());
            }
            return mockMvc.perform(builder).andReturn();
        }

        private MvcResult performAuthorizeFlow(final MockHttpServletRequest request,
                                               final MockHttpServletResponse response)
                throws Exception {
            var currentRequest = request;
            var currentResponse = response;
            var result = performRequest(currentRequest, currentResponse);
            for (var i = 0; i < 5; i++) {
                val redirectUrl = getRedirectUrl(result);
                if (!isInternalCasRedirect(redirectUrl)) {
                    return result;
                }
                currentRequest = buildRedirectRequest(currentRequest, redirectUrl);
                currentResponse = new MockHttpServletResponse();
                result = performRequest(currentRequest, currentResponse);
            }
            return result;
        }

        private void seedAuthorizeRequest(final MockHttpServletRequest request,
                                          final MockHttpServletResponse response,
                                          final OAuth20UserProfile profile,
                                          final String ticketGrantingTicketId) {
            Optional.ofNullable(request.getParameter(OAuth20Constants.CLIENT_ID))
                .ifPresent(clientId -> profile.addAttribute(OAuth20Constants.PROFILE_ATTRIBUTE_CLIENT_ID, clientId));
            oauthDistributedSessionStore.set(request, response, OAuth20Constants.SESSION_ATTRIBUTE_AUTHENTICATED_PROFILE, profile);
            ClientInfoHolder.setClientInfo(ClientInfo.from(request));
            val cookie = ticketGrantingTicketCookieGenerator.addCookie(request, response, ticketGrantingTicketId);
            assertNotNull(cookie);
            if (response.getCookies().length > 0) {
                request.setCookies(response.getCookies());
            }
        }

        private static @Nullable String getRedirectUrl(final MvcResult result) {
            val redirectedUrl = result.getResponse().getRedirectedUrl();
            if (StringUtils.isNotBlank(redirectedUrl)) {
                return redirectedUrl;
            }
            val modelAndView = result.getModelAndView();
            if (modelAndView != null) {
                if (modelAndView.getView() instanceof final RedirectView redirectView) {
                    return redirectView.getUrl();
                }
                if (modelAndView.getViewName() != null && modelAndView.getViewName().startsWith("redirect:")) {
                    return modelAndView.getViewName().substring("redirect:".length());
                }
            }
            return null;
        }

        private static boolean isInternalCasRedirect(final @Nullable String redirectUrl) {
            return StringUtils.isNotBlank(redirectUrl)
                && redirectUrl.startsWith("https://sso.example.org/cas/");
        }

        private static MockHttpServletRequest buildRedirectRequest(final MockHttpServletRequest originalRequest,
                                                                   final String redirectUrl) {
            val uri = URI.create(redirectUrl);
            val request = new MockHttpServletRequest(HttpMethod.GET.name(), uri.getPath());
            request.setScheme(uri.getScheme());
            request.setServerName(uri.getHost());
            request.setServerPort(uri.getPort());
            request.setContextPath("/cas");
            if (originalRequest.getSession(false) instanceof final MockHttpSession session) {
                request.setSession(session);
            }
            if (originalRequest.getCookies() != null) {
                request.setCookies(originalRequest.getCookies());
            }
            val query = uri.getRawQuery();
            if (StringUtils.isNotBlank(query)) {
                Arrays.stream(query.split("&"))
                    .map(entry -> entry.split("=", 2))
                    .filter(entry -> entry.length == 2)
                    .forEach(entry -> request.addParameter(
                        URLDecoder.decode(entry[0], StandardCharsets.UTF_8),
                        URLDecoder.decode(entry[1], StandardCharsets.UTF_8)));
            }
            return request;
        }
    }

}
