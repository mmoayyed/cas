package org.apereo.cas.web.flow;

import module java.base;
import org.apereo.cas.DefaultMessageDescriptor;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.authentication.AuthenticationResult;
import org.apereo.cas.authentication.AuthenticationResultBuilder;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.authentication.Credential;
import org.apereo.cas.authentication.DefaultAuthenticationBuilder;
import org.apereo.cas.authentication.DefaultAuthenticationHandlerExecutionResult;
import org.apereo.cas.authentication.credential.BasicIdentifiableCredential;
import org.apereo.cas.authentication.credential.OneTimeTokenCredential;
import org.apereo.cas.authentication.credential.UsernamePasswordCredential;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.mock.MockTicketGrantingTicket;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.ticket.TicketGrantingTicket;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.MockRequestContext;
import org.apereo.cas.web.support.WebUtils;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.webflow.execution.Action;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link CreateTicketGrantingTicketActionTests}.
 *
 * @author Misagh Moayyed
 * @since 5.3.0
 */
@Tag("WebflowActions")
class CreateTicketGrantingTicketActionTests extends AbstractWebflowActionsTests {
    @Autowired
    @Qualifier(CasWebflowConstants.ACTION_ID_CREATE_TICKET_GRANTING_TICKET)
    private Action action;
    
    @Test
    void verifySkipTgt() throws Throwable {
        val context = MockRequestContext.create(applicationContext);

        val tgt = new MockTicketGrantingTicket("casuser-new");
        val added = (TicketGrantingTicket) getTicketRegistry().addTicket(tgt);
        WebUtils.putTicketGrantingTicketInScopes(context, added);
        WebUtils.putRegisteredService(context, RegisteredServiceTestUtils.getRegisteredService());
        
        prepareRequestContextForAuthentication(context, added.getAuthentication());
        assertEquals(CasWebflowConstants.TRANSITION_ID_SUCCESS, action.execute(context).getId());
    }

    @Test
    void verifyCreateTgt() throws Throwable {
        val context = MockRequestContext.create(applicationContext);

        val authentication = CoreAuthenticationTestUtils.getAuthentication();
        prepareRequestContextForAuthentication(context, authentication);
        val tgt = mock(TicketGrantingTicket.class);
        when(tgt.getId()).thenReturn("TGT-123456");
        WebUtils.putTicketGrantingTicketInScopes(context, tgt);

        assertEquals(CasWebflowConstants.TRANSITION_ID_SUCCESS, action.execute(context).getId());
    }

    /**
     * The ticket forgets the password of the credential it keeps, which is the flow's own object; actions that run
     * after the ticket in the same flow (principal provisioning, a password change) still read the flow's credential
     * whole, and a credential kept from an earlier failed attempt of the conversation is dropped.
     */
    @Test
    void verifyFlowCredentialKeepsPasswordAfterTicket() throws Throwable {
        val context = MockRequestContext.create(applicationContext);
        val credential = new UsernamePasswordCredential("casuser", "P@ssw0rd");
        val principal = CoreAuthenticationTestUtils.getPrincipal("casuser");
        val authentication = DefaultAuthenticationBuilder.newInstance(principal)
            .addCredential(credential)
            .addSuccess("handler", new DefaultAuthenticationHandlerExecutionResult("handler", credential, principal, new ArrayList<>()))
            .build();
        prepareRequestContextForAuthentication(context, authentication);
        WebUtils.putCredential(context, credential);
        context.getConversationScope().put(Credential.class.getName(), new UsernamePasswordCredential("someone-else", "Wr0ng"));

        assertEquals(CasWebflowConstants.TRANSITION_ID_SUCCESS, action.execute(context).getId());

        val ticket = getTicketRegistry().getTicket(WebUtils.getTicketGrantingTicketId(context), TicketGrantingTicket.class);
        val kept = (UsernamePasswordCredential) ticket.getAuthentication().getCredentials().getFirst();
        assertEquals(0, kept.getPassword().length);
        val flowCredential = Objects.requireNonNull(WebUtils.getCredential(context, UsernamePasswordCredential.class));
        assertEquals("casuser", flowCredential.getId());
        assertEquals("P@ssw0rd", flowCredential.toPassword());
        assertNull(context.getConversationScope().get(Credential.class.getName()));
    }

    /**
     * A multifactor action puts its own credential in the request, and when its subflow ends the login flow builds the
     * ticket in the same request: the login form's password credential kept in the flow scope, which the
     * authentication shares, keeps its password too, an object kept under two names gets one shared copy, and a
     * credential without secrets is not copied.
     */
    @Test
    void verifyEveryFlowCredentialKeepsSecretAfterTicket() throws Throwable {
        val context = MockRequestContext.create(applicationContext);
        val password = new UsernamePasswordCredential("casuser", "P@ssw0rd");
        val token = new OneTimeTokenCredential("123456");
        val principal = CoreAuthenticationTestUtils.getPrincipal("casuser");
        val authentication = DefaultAuthenticationBuilder.newInstance(principal)
            .addCredential(password)
            .addCredential(token)
            .addSuccess("password", new DefaultAuthenticationHandlerExecutionResult("password", password, principal, new ArrayList<>()))
            .addSuccess("token", new DefaultAuthenticationHandlerExecutionResult("token", token, principal, new ArrayList<>()))
            .build();
        prepareRequestContextForAuthentication(context, authentication);
        context.getFlowScope().put(CasWebflowConstants.VAR_ID_CREDENTIAL, password);
        context.getFlowScope().put("otherName", password);
        context.getRequestScope().put(CasWebflowConstants.VAR_ID_CREDENTIAL, token);
        val identifiable = new BasicIdentifiableCredential("casuser");
        context.getFlowScope().put("identifiable", identifiable);

        assertEquals(CasWebflowConstants.TRANSITION_ID_SUCCESS, action.execute(context).getId());

        val ticket = getTicketRegistry().getTicket(WebUtils.getTicketGrantingTicketId(context), TicketGrantingTicket.class);
        val credentials = ticket.getAuthentication().getCredentials();
        assertEquals(0, ((UsernamePasswordCredential) credentials.getFirst()).getPassword().length);
        assertTrue(((OneTimeTokenCredential) credentials.get(1)).getToken().isEmpty());
        val flowCredential = (UsernamePasswordCredential) context.getFlowScope().get(CasWebflowConstants.VAR_ID_CREDENTIAL);
        assertEquals("P@ssw0rd", flowCredential.toPassword());
        assertSame(flowCredential, context.getFlowScope().get("otherName"));
        assertSame(identifiable, context.getFlowScope().get("identifiable"));
        assertEquals("123456", ((OneTimeTokenCredential) context.getRequestScope().get(CasWebflowConstants.VAR_ID_CREDENTIAL)).getToken());
    }

    @Test
    void verifyCreateTgtWithWarnings() throws Throwable {
        val context = MockRequestContext.create(applicationContext);

        val authentication = CoreAuthenticationTestUtils.getAuthentication();
        val handlerResult = new DefaultAuthenticationHandlerExecutionResult();
        handlerResult.getWarnings().addAll(CollectionUtils.wrapList(new DefaultMessageDescriptor("some.authn.message")));
        authentication.getSuccesses().putAll(CollectionUtils.wrap("handler", handlerResult));

        prepareRequestContextForAuthentication(context, authentication);
        val tgt = new MockTicketGrantingTicket(authentication);
        getTicketRegistry().addTicket(tgt);
        WebUtils.putTicketGrantingTicketInScopes(context, tgt);
        assertEquals(CasWebflowConstants.TRANSITION_ID_SUCCESS_WITH_WARNINGS, action.execute(context).getId());
    }


    private static void prepareRequestContextForAuthentication(final MockRequestContext context,
                                                               final Authentication authentication)
            throws Throwable {
        val builder = mock(AuthenticationResultBuilder.class);
        when(builder.getInitialAuthentication()).thenReturn(Optional.of(authentication));
        when(builder.collect(any(Authentication.class))).thenReturn(builder);

        val result = mock(AuthenticationResult.class);
        when(result.getAuthentication()).thenReturn(authentication);

        when(builder.build()).thenReturn(result);
        when(builder.build(any(Service.class))).thenReturn(result);

        WebUtils.putAuthenticationResultBuilder(builder, context);
        WebUtils.putServiceIntoFlowScope(context, CoreAuthenticationTestUtils.getWebApplicationService());
    }

}
