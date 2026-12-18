package org.apereo.cas.oidc.web;

import module java.base;
import org.apereo.cas.CasProtocolConstants;
import org.apereo.cas.mock.MockTicketGrantingTicket;
import org.apereo.cas.oidc.AbstractOidcTests;
import org.apereo.cas.oidc.OidcConstants;
import org.apereo.cas.oidc.ticket.OidcPushedAuthorizationRequest;
import org.apereo.cas.oidc.ticket.OidcPushedAuthorizationRequestFactory;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.support.oauth.profile.DefaultOAuth20UserProfile;
import org.apereo.cas.support.oauth.profile.OAuth20UserProfile;
import org.apereo.cas.support.oauth.web.OAuth20CasCallbackUrlResolver;
import org.apereo.cas.support.oauth.web.response.accesstoken.ext.AccessTokenRequestContext;
import org.apereo.cas.ticket.TicketGrantingTicket;
import org.apereo.cas.util.RandomUtils;
import org.apereo.cas.web.cookie.CasCookieBuilder;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import lombok.val;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link OidcCasAuthenticationInterceptorTests}.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@Tag("OIDC")
class OidcCasAuthenticationInterceptorTests extends AbstractOidcTests {
    @Autowired
    @Qualifier("casCallbackUrlResolver")
    private OAuth20CasCallbackUrlResolver casCallbackUrlResolver;

    private TicketGrantingTicket ticketGrantingTicket;

    private CasCookieBuilder cookieBuilder;

    private MockHttpServletRequest request;

    private MockHttpServletResponse response;

    @Override
    @BeforeEach
    protected void initialize() throws Throwable {
        super.initialize();
        cookieBuilder = mock(CasCookieBuilder.class);
        ticketGrantingTicket = new MockTicketGrantingTicket("casuser");
        ticketRegistry.addTicket(ticketGrantingTicket);
        request = new MockHttpServletRequest();
        response = new MockHttpServletResponse();
    }

    @Test
    void verifyOperation() throws Throwable {
        when(cookieBuilder.retrieveCookieValue(request)).thenReturn(ticketGrantingTicket.getId());
        storeProfileIntoSession(request, profileForTicket());
        val interceptor = newInterceptor();
        assertTrue(interceptor.preHandle(request, response, new Object()));

        request.removeAttribute(OAuth20Constants.REQUEST_ATTRIBUTE_AUTHENTICATED_PROFILE);
        request.setQueryString("prompt=login");
        request.addParameter(OAuth20Constants.PROMPT, OidcConstants.PROMPT_LOGIN);
        assertRedirectsToLogin(interceptor);
    }

    @Test
    void verifyPromptLoginInPostBody() throws Throwable {
        when(cookieBuilder.retrieveCookieValue(request)).thenReturn(ticketGrantingTicket.getId());
        storeProfileIntoSession(request, profileForTicket());
        request.setMethod(HttpMethod.POST.name());
        request.addParameter(OAuth20Constants.PROMPT, OidcConstants.PROMPT_LOGIN);
        assertRedirectsToLogin(newInterceptor());
        assertTrue(response.getHeader(HttpHeaders.LOCATION).contains(CasProtocolConstants.PARAMETER_RENEW + "=true"));
    }

    @Test
    void verifyMaxAgeOperation() throws Throwable {
        request.addParameter(OidcConstants.MAX_AGE, "5");
        when(cookieBuilder.retrieveCookieValue(request)).thenReturn(ticketGrantingTicket.getId());
        val profile = profileForTicket();
        profile.addAuthenticationAttribute(CasProtocolConstants.VALIDATION_CAS_MODEL_ATTRIBUTE_NAME_AUTHENTICATION_DATE,
            ZonedDateTime.now(Clock.systemUTC()).minusSeconds(30));
        storeProfileIntoSession(request, profile);
        val interceptor = newInterceptor();
        assertRedirectsToLogin(interceptor);

        request.setParameter(OidcConstants.MAX_AGE, "60");
        response = new MockHttpServletResponse();
        assertTrue(interceptor.preHandle(request, response, new Object()));
        assertEquals(profile.getId(), ((OAuth20UserProfile) request.getAttribute(OAuth20Constants.REQUEST_ATTRIBUTE_AUTHENTICATED_PROFILE)).getId());
    }

    /**
     * {@code prompt=login} of a pushed authorization request cannot be removed from it once the end-user logged in again:
     * the login is met by an authentication at or after the instant the request first asked for it.
     */
    @Test
    void verifyPromptLoginOfPushedAuthorizationRequest() throws Throwable {
        val clientId = pushAuthorizationRequest(Map.of(OAuth20Constants.PROMPT, OidcConstants.PROMPT_LOGIN));
        when(cookieBuilder.retrieveCookieValue(request)).thenReturn(ticketGrantingTicket.getId());
        storeProfileIntoSession(request, profileAuthenticatedAt(clientId, ZonedDateTime.now(Clock.systemUTC()).minusSeconds(30)));
        val interceptor = newInterceptor();
        assertRedirectsToLogin(interceptor);
        assertTrue(response.getHeader(HttpHeaders.LOCATION).contains(CasProtocolConstants.PARAMETER_RENEW + "=true"));

        storeProfileIntoSession(request, profileAuthenticatedAt(clientId, ZonedDateTime.now(Clock.systemUTC()).plusSeconds(1)));
        response = new MockHttpServletResponse();
        assertTrue(interceptor.preHandle(request, response, new Object()));
        response = new MockHttpServletResponse();
        assertTrue(interceptor.preHandle(request, response, new Object()));
    }

    /**
     * The {@code max_age} of a pushed authorization request applies, and replaces the one of the authorize URL.
     */
    @Test
    void verifyMaxAgeOfPushedAuthorizationRequest() throws Throwable {
        val clientId = pushAuthorizationRequest(Map.of(OidcConstants.MAX_AGE, "5"));
        when(cookieBuilder.retrieveCookieValue(request)).thenReturn(ticketGrantingTicket.getId());
        storeProfileIntoSession(request, profileAuthenticatedAt(clientId, ZonedDateTime.now(Clock.systemUTC()).minusSeconds(30)));
        assertRedirectsToLogin(newInterceptor());

        request.addParameter(OidcConstants.MAX_AGE, "0");
        storeProfileIntoSession(request, profileAuthenticatedAt(clientId, ZonedDateTime.now(Clock.systemUTC())));
        response = new MockHttpServletResponse();
        assertTrue(newInterceptor().preHandle(request, response, new Object()));
    }

    /**
     * A request object sent by value carries {@code max_age} as a JSON number; an authentication older than it is not used,
     * and the login it leads to renews the credentials.
     */
    @Test
    void verifyNumericMaxAgeOfRequestObject() throws Throwable {
        val service = getOidcRegisteredService(UUID.randomUUID().toString());
        service.setClientSecrets(new ArrayList<>());
        service.setClientSecret(RandomUtils.randomAlphanumeric(64));
        servicesManager.save(service);
        val claims = new JWTClaimsSet.Builder()
            .claim(OAuth20Constants.CLIENT_ID, service.getClientId())
            .claim(OidcConstants.MAX_AGE, 0)
            .build();
        val jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(service.getClientSecret().getBytes(StandardCharsets.UTF_8)));
        request.addParameter(OAuth20Constants.CLIENT_ID, service.getClientId());
        request.addParameter(OAuth20Constants.REQUEST, jwt.serialize());
        when(cookieBuilder.retrieveCookieValue(request)).thenReturn(ticketGrantingTicket.getId());
        storeProfileIntoSession(request, profileAuthenticatedAt(service.getClientId(), ZonedDateTime.now(Clock.systemUTC()).minusSeconds(30)));
        assertRedirectsToLogin(newInterceptor());
        assertTrue(response.getHeader(HttpHeaders.LOCATION).contains(CasProtocolConstants.PARAMETER_RENEW + "=true"));
    }

    @Test
    void verifyLoadNoProfileWhenNoTgtAvailable() throws Throwable {
        storeProfileIntoSession(request, profileForTicket());
        assertRedirectsToLogin(newInterceptor());
    }

    private String pushAuthorizationRequest(final Map<String, String> parameters) throws Throwable {
        val service = getOidcRegisteredService(UUID.randomUUID().toString());
        servicesManager.save(service);
        val holder = AccessTokenRequestContext.builder()
            .clientId(service.getClientId())
            .service(RegisteredServiceTestUtils.getService())
            .authentication(RegisteredServiceTestUtils.getAuthentication())
            .registeredService(service)
            .grantType(OAuth20GrantTypes.AUTHORIZATION_CODE)
            .responseType(OAuth20ResponseTypes.CODE)
            .build();
        holder.getParameters().putAll(parameters);
        val ticket = ((OidcPushedAuthorizationRequestFactory) defaultTicketFactory.get(OidcPushedAuthorizationRequest.class)).create(holder);
        ticketRegistry.addTicket(ticket);
        request.addParameter(OAuth20Constants.CLIENT_ID, service.getClientId());
        request.addParameter(OidcConstants.REQUEST_URI, ticket.getId());
        return service.getClientId();
    }

    private OAuth20UserProfile profileAuthenticatedAt(final String clientId, final ZonedDateTime authenticationDate) {
        val profile = profileForTicket();
        profile.addAttribute(OAuth20Constants.PROFILE_ATTRIBUTE_CLIENT_ID, clientId);
        profile.addAuthenticationAttribute(CasProtocolConstants.VALIDATION_CAS_MODEL_ATTRIBUTE_NAME_AUTHENTICATION_DATE, authenticationDate);
        return profile;
    }

    private DefaultOAuth20UserProfile profileForTicket() {
        val profile = new DefaultOAuth20UserProfile("casuser");
        profile.addAttribute(TicketGrantingTicket.class.getName(), ticketGrantingTicket.getId());
        return profile;
    }

    private OidcCasAuthenticationInterceptor newInterceptor() {
        return new OidcCasAuthenticationInterceptor(oauthDistributedSessionStore, cookieBuilder, ticketRegistry,
            servicesManager, oauthRequestParameterResolver, casCallbackUrlResolver, oauthCasClientRedirectActionBuilder);
    }

    private void assertRedirectsToLogin(final OidcCasAuthenticationInterceptor interceptor) throws Throwable {
        response = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(request, response, new Object()));
        assertEquals(HttpStatus.FOUND.value(), response.getStatus());
        val location = response.getHeader(HttpHeaders.LOCATION);
        assertNotNull(location);
        assertTrue(location.startsWith(casProperties.getServer().getLoginUrl() + '?' + CasProtocolConstants.PARAMETER_SERVICE + '='));
        assertNull(request.getAttribute(OAuth20Constants.REQUEST_ATTRIBUTE_AUTHENTICATED_PROFILE));
    }
}
