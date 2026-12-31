package org.apereo.cas.web.saml2;

import module java.base;
import org.apereo.cas.authentication.principal.ServiceFactory;
import org.apereo.cas.logout.LogoutConfirmationResolver;
import org.apereo.cas.pac4j.client.DelegatedIdentityProviders;
import org.apereo.cas.support.pac4j.authentication.DelegatedAuthenticationClientLogoutRequest;
import org.apereo.cas.support.saml.OpenSamlConfigBean;
import org.apereo.cas.support.saml.SamlProtocolConstants;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.ticket.TicketFactory;
import org.apereo.cas.ticket.TransientSessionTicket;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.util.MockRequestContext;
import org.apereo.cas.web.flow.CasWebflowConstants;
import org.apereo.cas.web.flow.DelegationWebflowUtils;
import org.apereo.cas.web.flow.actions.logout.DelegatedSaml2ClientFinishLogoutAction;
import org.apereo.cas.web.support.WebUtils;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.pac4j.core.context.CallContext;
import org.pac4j.core.credentials.extractor.CredentialsExtractor;
import org.pac4j.core.exception.http.AutomaticFormPostAction;
import org.pac4j.core.exception.http.FoundAction;
import org.pac4j.core.exception.http.WithLocationAction;
import org.pac4j.core.logout.processor.LogoutProcessor;
import org.pac4j.jee.context.JEEContext;
import org.pac4j.jee.context.session.JEESessionStore;
import org.pac4j.saml.client.SAML2Client;
import org.pac4j.saml.credentials.SAML2Credentials;
import org.pac4j.saml.profile.SAML2Profile;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.webflow.execution.Action;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link DelegatedAuthenticationClientFinishLogoutActionTests}.
 *
 * @author Misagh Moayyed
 * @since 6.4.0
 */
@SpringBootTest(classes = BaseSaml2DelegatedAuthenticationTests.SharedTestConfiguration.class)
@Tag("Delegation")
@ExtendWith(CasTestExtension.class)
class DelegatedAuthenticationClientFinishLogoutActionTests {
    
    @Autowired
    @Qualifier(CasWebflowConstants.ACTION_ID_DELEGATED_AUTHENTICATION_SAML2_CLIENT_FINISH_LOGOUT)
    private Action delegatedAuthenticationClientFinishLogoutAction;

    @Autowired
    @Qualifier(DelegatedIdentityProviders.BEAN_NAME)
    private DelegatedIdentityProviders identityProviders;

    @Autowired
    private ConfigurableApplicationContext applicationContext;

    @Test
    void verifyOperationWithRedirect() throws Throwable {
        val context = MockRequestContext.create(applicationContext).withUserAgent().setClientInfo();
        DelegationWebflowUtils.putDelegatedAuthenticationClientName(context, "SAML2Client");
        WebUtils.putLogoutRedirectUrl(context, "https://google.com");

        val webContext = new JEEContext(context.getHttpServletRequest(), context.getHttpServletResponse());
        val samlClient = (SAML2Client) identityProviders.findClient("SAML2RedirectLogoutClient", webContext).orElseThrow();
        samlClient.init();
        val userProfile = new SAML2Profile();
        userProfile.setId("casuser");

        val callContext = new CallContext(new JEEContext(context.getHttpServletRequest(), context.getHttpServletResponse()), new JEESessionStore());
        val action = (WithLocationAction) samlClient.getLogoutActionBuilder()
            .getLogoutAction(callContext, userProfile, "https://google.com")
            .orElseThrow();

        val logoutRequest = DelegatedAuthenticationClientLogoutRequest.builder()
            .target("https://google.com")
            .location(action.getLocation())
            .status(302)
            .build();
        DelegationWebflowUtils.putDelegatedAuthenticationLogoutRequest(context, logoutRequest);

        val result = delegatedAuthenticationClientFinishLogoutAction.execute(context);
        assertNull(result);
        assertNull(WebUtils.getLogoutRedirectUrl(context, String.class));
        assertNotNull(DelegationWebflowUtils.getDelegatedAuthenticationLogoutRequestTicket(context));
        assertTrue(context.getExternalContext().isResponseComplete());
    }

    /**
     * With the POST binding, the logout request is a form the browser posts to the identity provider. Its SAML request
     * is kept with the form, the redirect after logout waits for the identity provider's answer and returns to the address
     * CAS was about to redirect to, and the response that carries the form is not replaced by that redirect.
     */
    @Test
    void verifyOperationWithPostBinding() throws Throwable {
        val context = MockRequestContext.create(applicationContext).withUserAgent().setClientInfo();
        DelegationWebflowUtils.putDelegatedAuthenticationClientName(context, "SAML2Client");
        val logoutRedirect = "https://localhost:9859/anything/redirect?state=1234567890";
        WebUtils.putLogoutRedirectUrl(context, logoutRedirect);

        val webContext = new JEEContext(context.getHttpServletRequest(), context.getHttpServletResponse());
        val samlClient = (SAML2Client) identityProviders.findClient("SAML2Client", webContext).orElseThrow();
        samlClient.init();
        val userProfile = new SAML2Profile();
        userProfile.setId("casuser");
        val callContext = new CallContext(webContext, new JEESessionStore());
        val action = (AutomaticFormPostAction) samlClient.getLogoutActionBuilder()
            .getLogoutAction(callContext, userProfile, "https://google.com")
            .orElseThrow();
        assertTrue(action.getData().containsKey(SamlProtocolConstants.PARAMETER_SAML_REQUEST));

        val logoutRequest = DelegatedAuthenticationClientLogoutRequest.builder()
            .target("https://google.com")
            .data(action.getData())
            .status(200)
            .build();
        DelegationWebflowUtils.putDelegatedAuthenticationLogoutRequest(context, logoutRequest);

        assertNull(delegatedAuthenticationClientFinishLogoutAction.execute(context));
        assertNull(WebUtils.getLogoutRedirectUrl(context, String.class));
        assertTrue(context.getExternalContext().isResponseComplete());
        val ticket = (TransientSessionTicket) DelegationWebflowUtils.getDelegatedAuthenticationLogoutRequestTicket(context);
        assertNotNull(ticket);
        val deferred = (DelegatedAuthenticationClientLogoutRequest) ticket.getProperties().get(DelegatedAuthenticationClientLogoutRequest.class.getName());
        assertEquals(logoutRedirect, deferred.getTarget());
    }

    @Test
    void verifyOperationNoLogoutRedirectUrl() throws Throwable {
        val context = MockRequestContext.create(applicationContext).withUserAgent().setClientInfo();
        DelegationWebflowUtils.putDelegatedAuthenticationClientName(context, "SAML2Client");
        val logoutRequest = DelegatedAuthenticationClientLogoutRequest.builder().status(200).build();
        DelegationWebflowUtils.putDelegatedAuthenticationLogoutRequest(context, logoutRequest);
        val result = delegatedAuthenticationClientFinishLogoutAction.execute(context);
        assertNull(result);
        assertNull(WebUtils.getLogoutRedirectUrl(context, String.class));
        assertFalse(context.getExternalContext().isResponseComplete());
    }

    @Test
    void verifyOperationWithRelay() throws Throwable {
        val context = MockRequestContext.create(applicationContext).withUserAgent().setClientInfo();
        context.setParameter(SamlProtocolConstants.PARAMETER_SAML_RELAY_STATE, "SAML2Client");
        val result = delegatedAuthenticationClientFinishLogoutAction.execute(context);
        assertNull(result);
    }

    @Test
    void verifyOperationFailsWithError() throws Throwable {
        val context = MockRequestContext.create(applicationContext).withUserAgent().setClientInfo();
        context.setParameter(SamlProtocolConstants.PARAMETER_SAML_RELAY_STATE, "SAML2Client");

        val samlClient = mock(SAML2Client.class);
        when(samlClient.getName()).thenReturn("SAML2Client");
        val handler = mock(LogoutProcessor.class);
        when(handler.processLogout(any(), any())).thenReturn(new FoundAction("https://google.com"));
        when(samlClient.getLogoutProcessor()).thenReturn(handler);

        val credentialExtractor = mock(CredentialsExtractor.class);
        when(credentialExtractor.extract(any())).thenReturn(Optional.of(mock(SAML2Credentials.class)));
        when(samlClient.getCredentialsExtractor()).thenReturn(credentialExtractor);

        val logoutConfirmationResolver = mock(LogoutConfirmationResolver.class);
        when(logoutConfirmationResolver.isLogoutRequestConfirmed(any())).thenReturn(true);
        val action = new DelegatedSaml2ClientFinishLogoutAction((_, _) -> List.of(samlClient),
            new JEESessionStore(), mock(OpenSamlConfigBean.class), mock(TicketRegistry.class),
            mock(TicketFactory.class), mock(ServiceFactory.class), logoutConfirmationResolver);

        val result = action.execute(context);
        assertNull(result);
        assertEquals(HttpStatus.FOUND.value(), context.getHttpServletResponse().getStatus());
        assertEquals("https://google.com", context.getHttpServletResponse().getHeader("Location"));
    }

}
