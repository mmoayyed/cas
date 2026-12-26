package org.apereo.cas.oidc.web.flow;

import module java.base;
import org.apereo.cas.CasProtocolConstants;
import org.apereo.cas.authentication.AuthenticationException;
import org.apereo.cas.authentication.MultifactorAuthenticationProviderAbsentException;
import org.apereo.cas.oidc.AbstractOidcTests;
import org.apereo.cas.services.UnauthorizedServiceException;
import org.apereo.cas.util.MockRequestContext;
import org.apereo.cas.web.flow.CasWebflowConstants;
import org.apereo.cas.web.flow.authentication.CasWebflowExceptionHandler;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link OidcUnmetAuthenticationRequirementWebflowExceptionHandlerTests}.
 *
 * @author Misagh Moayyed
 * @since 7.0.0
 */
@Tag("OIDCWeb")
class OidcUnmetAuthenticationRequirementWebflowExceptionHandlerTests extends AbstractOidcTests {
    @Autowired
    @Qualifier("oidcUnmetAuthenticationRequirementWebflowExceptionHandler")
    private CasWebflowExceptionHandler oidcUnmetAuthenticationRequirementWebflowExceptionHandler;

    @Test
    void verifyOperation() throws Throwable {
        val context = MockRequestContext.create(applicationContext);

        servicesManager.save(getOidcRegisteredService());
        val serviceUrl = "https://localhost:8443/cas?client_id=clientid&redirect_uri=https://oauth.example.org";
        context.setParameter(CasProtocolConstants.PARAMETER_SERVICE, serviceUrl);

        val authException = new AuthenticationException(new MultifactorAuthenticationProviderAbsentException());
        assertTrue(oidcUnmetAuthenticationRequirementWebflowExceptionHandler.supports(authException, context));

        val event = oidcUnmetAuthenticationRequirementWebflowExceptionHandler.handle(authException, context);
        assertEquals(CasWebflowConstants.TRANSITION_ID_REDIRECT, event.getId());
        val url = context.getRequestScope().get("url").toString();
        assertTrue(url.startsWith("https://oauth.example.org?error=unmet_authentication_requirements&iss="), url);
    }

    @Test
    void verifyStateIsReturned() throws Throwable {
        val context = MockRequestContext.create(applicationContext);
        servicesManager.save(getOidcRegisteredService());
        context.setParameter(CasProtocolConstants.PARAMETER_SERVICE,
            "https://localhost:8443/cas?client_id=clientid&redirect_uri=https://oauth.example.org&state=af0ifjsldkj");

        val authException = new AuthenticationException(new MultifactorAuthenticationProviderAbsentException());
        oidcUnmetAuthenticationRequirementWebflowExceptionHandler.handle(authException, context);
        val url = context.getRequestScope().get("url").toString();
        assertTrue(url.startsWith("https://oauth.example.org?error=unmet_authentication_requirements&state=af0ifjsldkj&iss="), url);
    }

    /**
     * A response type that returns tokens from the authorization endpoint gets the error in the fragment by default, where
     * the client reads its answer, and the query of the redirect URI is kept.
     */
    @Test
    void verifyErrorInFragmentForImplicitResponseType() throws Throwable {
        val context = MockRequestContext.create(applicationContext);
        servicesManager.save(getOidcRegisteredService());
        context.setParameter(CasProtocolConstants.PARAMETER_SERVICE,
            "https://localhost:8443/cas?client_id=clientid&redirect_uri=https://oauth.example.org&state=af0&response_type=id_token%20token");
        val event = oidcUnmetAuthenticationRequirementWebflowExceptionHandler.handle(
            new AuthenticationException(new MultifactorAuthenticationProviderAbsentException()), context);
        assertEquals(CasWebflowConstants.TRANSITION_ID_REDIRECT, event.getId());
        val url = context.getRequestScope().get("url").toString();
        assertTrue(url.startsWith("https://oauth.example.org#error=unmet_authentication_requirements&state=af0&iss="), url);
    }

    /**
     * The response mode the request asked for decides how the error is sent: with {@code form_post}, through the view
     * that posts it.
     */
    @Test
    void verifyErrorPostedForFormPostResponseMode() throws Throwable {
        val context = MockRequestContext.create(applicationContext);
        servicesManager.save(getOidcRegisteredService());
        context.setParameter(CasProtocolConstants.PARAMETER_SERVICE,
            "https://localhost:8443/cas?client_id=clientid&redirect_uri=https://oauth.example.org&state=af0&response_type=code&response_mode=form_post");
        val event = oidcUnmetAuthenticationRequirementWebflowExceptionHandler.handle(
            new AuthenticationException(new MultifactorAuthenticationProviderAbsentException()), context);
        assertEquals(CasWebflowConstants.TRANSITION_ID_POST, event.getId());
        assertEquals("https://oauth.example.org", context.getRequestScope().get("originalUrl"));
        val parameters = (Map<?, ?>) context.getRequestScope().get("parameters");
        assertEquals("unmet_authentication_requirements", parameters.get("error"));
        assertEquals("af0", parameters.get("state"));
    }

    /**
     * A loopback redirect URI matches on any port; the client is found by its client id, so a redirect URI that another
     * client registered is never answered.
     */
    @Test
    void verifyLoopbackRedirectUriAndClientId() throws Throwable {
        val clientId = UUID.randomUUID().toString();
        servicesManager.save(getOidcRegisteredService(clientId, "http://127.0.0.1:8080/callback"));
        val context = MockRequestContext.create(applicationContext);
        context.setParameter(CasProtocolConstants.PARAMETER_SERVICE,
            "https://localhost:8443/cas?client_id=%s&redirect_uri=http://127.0.0.1:53111/callback&state=af0".formatted(clientId));
        val event = oidcUnmetAuthenticationRequirementWebflowExceptionHandler.handle(
            new AuthenticationException(new MultifactorAuthenticationProviderAbsentException()), context);
        assertEquals(CasWebflowConstants.TRANSITION_ID_REDIRECT, event.getId());
        val url = context.getRequestScope().get("url").toString();
        assertTrue(url.startsWith("http://127.0.0.1:53111/callback?error=unmet_authentication_requirements&state=af0"), url);

        servicesManager.save(getOidcRegisteredService());
        val otherContext = MockRequestContext.create(applicationContext);
        otherContext.setParameter(CasProtocolConstants.PARAMETER_SERVICE,
            "https://localhost:8443/cas?client_id=%s&redirect_uri=https://oauth.example.org&state=af0".formatted(clientId));
        assertThrows(UnauthorizedServiceException.class, () -> oidcUnmetAuthenticationRequirementWebflowExceptionHandler.handle(
            new AuthenticationException(new MultifactorAuthenticationProviderAbsentException()), otherContext));
        assertNull(otherContext.getRequestScope().get("url"));
    }

    /**
     * The response mode the client registers is required and wins over the one the request asks for, which only applies
     * when the client registers none; a token response type is never answered in the query, even when the client
     * registers it.
     *
     * @throws Throwable the throwable
     */
    @Test
    void verifyRegisteredResponseModeIsRequired() throws Throwable {
        val clientId = UUID.randomUUID().toString();
        val registeredService = getOidcRegisteredService(clientId, "https://oauth.example.org");
        registeredService.setResponseMode("fragment");
        servicesManager.save(registeredService);
        val service = "https://localhost:8443/cas?client_id=%s&redirect_uri=https://oauth.example.org&state=af0".formatted(clientId);

        val queryContext = MockRequestContext.create(applicationContext);
        queryContext.setParameter(CasProtocolConstants.PARAMETER_SERVICE, service + "&response_type=code&response_mode=query");
        oidcUnmetAuthenticationRequirementWebflowExceptionHandler.handle(
            new AuthenticationException(new MultifactorAuthenticationProviderAbsentException()), queryContext);
        val queryUrl = queryContext.getRequestScope().get("url").toString();
        assertTrue(queryUrl.startsWith("https://oauth.example.org#error=unmet_authentication_requirements&state=af0"), queryUrl);

        registeredService.setResponseMode(null);
        servicesManager.save(registeredService);
        val requestedContext = MockRequestContext.create(applicationContext);
        requestedContext.setParameter(CasProtocolConstants.PARAMETER_SERVICE, service + "&response_type=code&response_mode=fragment");
        oidcUnmetAuthenticationRequirementWebflowExceptionHandler.handle(
            new AuthenticationException(new MultifactorAuthenticationProviderAbsentException()), requestedContext);
        val requestedUrl = requestedContext.getRequestScope().get("url").toString();
        assertTrue(requestedUrl.startsWith("https://oauth.example.org#error=unmet_authentication_requirements&state=af0"), requestedUrl);

        registeredService.setResponseMode("query");
        servicesManager.save(registeredService);
        val tokenContext = MockRequestContext.create(applicationContext);
        tokenContext.setParameter(CasProtocolConstants.PARAMETER_SERVICE, service + "&response_type=token");
        oidcUnmetAuthenticationRequirementWebflowExceptionHandler.handle(
            new AuthenticationException(new MultifactorAuthenticationProviderAbsentException()), tokenContext);
        val tokenUrl = tokenContext.getRequestScope().get("url").toString();
        assertTrue(tokenUrl.startsWith("https://oauth.example.org#error=unmet_authentication_requirements&state=af0"), tokenUrl);
    }
}
