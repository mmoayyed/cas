package org.apereo.cas.web.report;

import module java.base;
import org.apereo.cas.CentralAuthenticationService;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.logout.slo.SingleLogoutRequestExecutor;
import org.apereo.cas.mock.MockServiceTicket;
import org.apereo.cas.mock.MockTicketGrantingTicket;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.ticket.AuthenticationAwareTicket;
import org.apereo.cas.ticket.ProxyGrantingTicketImpl;
import org.apereo.cas.ticket.TicketCatalog;
import org.apereo.cas.ticket.expiration.NeverExpiresExpirationPolicy;
import org.apereo.cas.ticket.proxy.ProxyGrantingTicket;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.ticket.registry.TicketRegistryQueryCriteria;
import org.apereo.cas.util.DefaultUniqueTicketIdGenerator;
import org.apereo.cas.util.serialization.JacksonObjectMapperFactory;
import org.apereo.cas.util.spring.DirectObjectProvider;
import lombok.val;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * This is {@link SingleSignOnSessionsEndpointTests}.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@TestPropertySource(properties = "management.endpoint.ssoSessions.access=UNRESTRICTED")
@Tag("ActuatorEndpoint")
class SingleSignOnSessionsEndpointTests extends AbstractCasEndpointTests {
    protected static final ObjectMapper MAPPER = JacksonObjectMapperFactory.builder()
        .defaultTypingEnabled(false).build().toObjectMapper();

    @Autowired
    @Qualifier(CentralAuthenticationService.BEAN_NAME)
    private CentralAuthenticationService centralAuthenticationService;

    @Autowired
    @Qualifier(TicketRegistry.BEAN_NAME)
    private TicketRegistry ticketRegistry;

    private String username;

    /**
     * Every request below is scoped to this principal, and the session it seeds is removed by
     * principal too, so the report and the removals never reach another test's sessions.
     *
     * @throws Throwable in case of failure
     */
    @BeforeEach
    void setup() throws Throwable {
        username = UUID.randomUUID().toString();
        val result = CoreAuthenticationTestUtils.getAuthenticationResult(CoreAuthenticationTestUtils.getAuthentication(username));
        val tgt = centralAuthenticationService.createTicketGrantingTicket(result);
        val st = centralAuthenticationService.grantServiceTicket(tgt.getId(),
            RegisteredServiceTestUtils.getService(), result);
        assertNotNull(st);
    }

    @AfterEach
    public void teardown() throws Exception {
        mockMvc.perform(delete("/actuator/ssoSessions/users/{username}", username)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_JSON)
            )
            .andExpect(status().isOk());
    }

    @Test
    void verifyDelete() throws Throwable {
        mockMvc.perform(get("/actuator/ssoSessions")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_JSON)
                .queryParam("username", username)
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()", greaterThan(0)));

        mockMvc.perform(delete("/actuator/ssoSessions/unknown-ticket")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_JSON)
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").exists())
            .andExpect(jsonPath("$.ticketGrantingTicket").exists());

        val authResult = CoreAuthenticationTestUtils.getAuthenticationResult(CoreAuthenticationTestUtils.getAuthentication(username));
        val tgt = centralAuthenticationService.createTicketGrantingTicket(authResult);
        assertNotNull(tgt);

        mockMvc.perform(delete("/actuator/ssoSessions")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_JSON)
                .queryParam("username", username)
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()", greaterThan(0)));
        assertTrue(ticketRegistry.getTickets(ticket -> ticket.getId().equals(tgt.getId()) && !ticket.isExpired()).findAny().isEmpty());
    }

    @Test
    void verifyDeleteByUser() throws Throwable {
        mockMvc.perform(delete("/actuator/ssoSessions")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_JSON)
                .queryParam("username", username)
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$..status").exists())
            .andExpect(jsonPath("$..ticketGrantingTicket").exists());
    }


    @Test
    void verifyOperation() throws Exception {
        val sessions = (List) MAPPER.readValue(mockMvc.perform(get("/actuator/ssoSessions")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    .queryParam("type", SingleSignOnSessionsEndpoint.SsoSessionReportOptions.ALL.getType())
                    .queryParam("username", username)
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()", greaterThan(0)))
                .andExpect(jsonPath("$.activeSsoSessions").exists())
                .andExpect(jsonPath("$.activeSsoSessions.length()", equalTo(1)))
                .andReturn()
                .getResponse()
                .getContentAsString(), Map.class)
            .get("activeSsoSessions");

        val tgt = ((Map) sessions.getFirst()).get(SingleSignOnSessionsEndpoint.SsoSessionAttributeKeys.TICKET_GRANTING_TICKET_ID.getAttributeKey()).toString();

        mockMvc.perform(delete("/actuator/ssoSessions/" + tgt)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_JSON)
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").exists())
            .andExpect(jsonPath("$.ticketGrantingTicket").exists());

        mockMvc.perform(delete("/actuator/ssoSessions")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_JSON)
                .queryParam("username", username)
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.deleted").exists())
            .andExpect(jsonPath("$.length()", equalTo(1)));
    }

    @Test
    void verifyPagesCountSessionsOnly() throws Throwable {
        val authentication = CoreAuthenticationTestUtils.getAuthentication(username);
        for (var i = 0; i < 2; i++) {
            val result = CoreAuthenticationTestUtils.getAuthenticationResult(authentication);
            val tgt = centralAuthenticationService.createTicketGrantingTicket(result);
            centralAuthenticationService.grantServiceTicket(tgt.getId(), RegisteredServiceTestUtils.getService(), result);
        }
        mockMvc.perform(get("/actuator/ssoSessions")
                .accept(MediaType.APPLICATION_JSON)
                .queryParam("username", username)
                .queryParam("count", "2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.activeSsoSessions.length()", equalTo(2)));
        mockMvc.perform(get("/actuator/ssoSessions")
                .accept(MediaType.APPLICATION_JSON)
                .queryParam("username", username)
                .queryParam("from", "2")
                .queryParam("count", "2"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.activeSsoSessions.length()", equalTo(1)));
        mockMvc.perform(get("/actuator/ssoSessions")
                .accept(MediaType.APPLICATION_JSON)
                .queryParam("count", "1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.activeSsoSessions.length()", equalTo(1)));

        val proxyGrantingTicket = new ProxyGrantingTicketImpl(
            new DefaultUniqueTicketIdGenerator().getNewTicketId(ProxyGrantingTicket.PROXY_GRANTING_TICKET_PREFIX),
            RegisteredServiceTestUtils.getService(UUID.randomUUID().toString()), null, authentication, NeverExpiresExpirationPolicy.INSTANCE);
        ticketRegistry.addTicket(proxyGrantingTicket);
        mockMvc.perform(get("/actuator/ssoSessions")
                .accept(MediaType.APPLICATION_JSON)
                .queryParam("type", SingleSignOnSessionsEndpoint.SsoSessionReportOptions.PROXIED.getType()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.activeSsoSessions[?(@.ticket_granting_ticket == '%s')]".formatted(proxyGrantingTicket.getId())).exists());
        mockMvc.perform(get("/actuator/ssoSessions")
                .accept(MediaType.APPLICATION_JSON)
                .queryParam("type", SingleSignOnSessionsEndpoint.SsoSessionReportOptions.PROXIED.getType())
                .queryParam("count", "1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.activeSsoSessions.length()", equalTo(1)))
            .andExpect(jsonPath("$.activeSsoSessions[0].is_proxied", equalTo(true)));
    }

    @Test
    void verifySessionsAreListedForExactUserOnly() throws Exception {
        val otherSpelling = username.toUpperCase(Locale.ROOT);
        assertNotEquals(username, otherSpelling);
        mockMvc.perform(get("/actuator/ssoSessions")
                .accept(MediaType.APPLICATION_JSON)
                .queryParam("username", otherSpelling))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.activeSsoSessions.length()", equalTo(0)));
        mockMvc.perform(get("/actuator/ssoSessions/users/{username}", otherSpelling)
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.activeSsoSessions.length()", equalTo(0)));

        mockMvc.perform(get("/actuator/ssoSessions")
                .accept(MediaType.APPLICATION_JSON)
                .queryParam("username", username))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.activeSsoSessions.length()", equalTo(1)))
            .andExpect(jsonPath("$.activeSsoSessions[0].authenticated_principal", equalTo(username)));
        mockMvc.perform(get("/actuator/ssoSessions/users/{username}", username)
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.activeSsoSessions.length()", equalTo(1)))
            .andExpect(jsonPath("$.activeSsoSessions[0].authenticated_principal", equalTo(username)));
    }

    /**
     * Removing the sessions of the user id spelled in another case leaves the sessions and tickets of the user alone, since
     * the sessions listed for that spelling are those of the exact user id only; removing them for the exact user id removes
     * the sessions and the tickets left for the user, such as a service ticket whose session is gone.
     *
     * @throws Exception in case of failure
     */
    @Test
    void verifySessionsAreRemovedForExactUserOnly() throws Exception {
        val leftover = new MockServiceTicket("ST-" + UUID.randomUUID(), RegisteredServiceTestUtils.getService(),
            new MockTicketGrantingTicket(username));
        ticketRegistry.addTicket(leftover);
        val ticketsOfUser = countTicketsOf(username);
        assertTrue(ticketsOfUser >= 3, () -> "Tickets of user: " + ticketsOfUser);

        val otherSpelling = username.toUpperCase(Locale.ROOT);
        assertNotEquals(username, otherSpelling);
        mockMvc.perform(delete("/actuator/ssoSessions/users/{username}", otherSpelling)
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk());
        mockMvc.perform(delete("/actuator/ssoSessions")
                .accept(MediaType.APPLICATION_JSON)
                .queryParam("username", otherSpelling))
            .andExpect(status().isOk());
        assertEquals(ticketsOfUser, countTicketsOf(username));
        assertNotNull(ticketRegistry.getTicket(leftover.getId()));
        mockMvc.perform(get("/actuator/ssoSessions/users/{username}", username)
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.activeSsoSessions.length()", equalTo(1)));

        mockMvc.perform(delete("/actuator/ssoSessions/users/{username}", username)
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk());
        mockMvc.perform(get("/actuator/ssoSessions/users/{username}", username)
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.activeSsoSessions.length()", equalTo(0)));
        assertEquals(0, countTicketsOf(username));
        assertNull(ticketRegistry.getTicket(leftover.getId()));
    }

    @Test
    void verifyRegistryIsReadInsideTicketTransaction() {
        val transactionActive = new ArrayList<Boolean>();
        val registry = mock(TicketRegistry.class);
        when(registry.query(any(TicketRegistryQueryCriteria.class))).thenAnswer(_ -> {
            transactionActive.add(TransactionSynchronizationManager.isActualTransactionActive());
            return List.of();
        });
        when(registry.getSessionsFor(anyString())).thenAnswer(_ -> {
            transactionActive.add(TransactionSynchronizationManager.isActualTransactionActive());
            return Stream.empty();
        });
        val endpoint = new SingleSignOnSessionsEndpoint(new DirectObjectProvider<>(registry), applicationContext,
            applicationContext.getBean(CasConfigurationProperties.class), new DirectObjectProvider<>(mock(SingleLogoutRequestExecutor.class)),
            new DirectObjectProvider<>(applicationContext.getBean(TicketCatalog.BEAN_NAME, TicketCatalog.class)));
        endpoint.getSsoSessions(new SingleSignOnSessionsEndpoint.SsoSessionsRequest());
        endpoint.getSsoSessionsForUser(username);
        assertEquals(List.of(true, true, true), transactionActive);
    }

    /**
     * A registry may answer the sessions of a user id with those of the same user id spelled in another case, as Hazelcast
     * does: those sessions are neither listed nor destroyed for the other spelling, and are for the exact user id.
     */
    @Test
    void verifySessionsOfAnotherSpellingFromRegistryAreIgnored() {
        val tgt = new MockTicketGrantingTicket(username);
        val otherSpelling = username.toUpperCase(Locale.ROOT);
        assertNotEquals(username, otherSpelling);
        val registry = mock(TicketRegistry.class);
        when(registry.getSessionsFor(anyString())).thenAnswer(_ -> Stream.of(tgt));
        when(registry.query(any(TicketRegistryQueryCriteria.class))).thenReturn(List.of());
        val logoutExecutor = mock(SingleLogoutRequestExecutor.class);
        val endpoint = new SingleSignOnSessionsEndpoint(new DirectObjectProvider<>(registry), applicationContext,
            applicationContext.getBean(CasConfigurationProperties.class), new DirectObjectProvider<>(logoutExecutor),
            new DirectObjectProvider<>(applicationContext.getBean(TicketCatalog.BEAN_NAME, TicketCatalog.class)));

        assertEquals(List.of(), endpoint.getSsoSessionsForUser(otherSpelling).get("activeSsoSessions"));
        val request = new MockHttpServletRequest();
        val response = new MockHttpServletResponse();
        val destroyed = endpoint.destroySsoSessionsForUser(otherSpelling, request, response);
        assertFalse(destroyed.containsKey(tgt.getId()));
        verify(logoutExecutor, never()).execute(eq(tgt.getId()), any(), any());

        assertEquals(1, ((List<?>) endpoint.getSsoSessionsForUser(username).get("activeSsoSessions")).size());
        assertTrue(endpoint.destroySsoSessionsForUser(username, request, response).containsKey(tgt.getId()));
        verify(logoutExecutor).execute(eq(tgt.getId()), any(), any());
    }

    private long countTicketsOf(final String principal) {
        try (val tickets = ticketRegistry.getTickets(ticket -> ticket instanceof final AuthenticationAwareTicket aware
            && !ticket.isExpired() && aware.getAuthentication() != null
            && principal.equals(aware.getAuthentication().getPrincipal().getId()))) {
            return tickets.count();
        }
    }

    @Test
    void verifyProxies() throws Throwable {
        val tgt = new MockTicketGrantingTicket(username);
        tgt.setProxiedBy(RegisteredServiceTestUtils.getService(UUID.randomUUID().toString()));
        ticketRegistry.addTicket(tgt);

        mockMvc.perform(get("/actuator/ssoSessions")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_JSON)
                .queryParam("type", SingleSignOnSessionsEndpoint.SsoSessionReportOptions.ALL.getType())
                .queryParam("username", username)
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.activeSsoSessions.length()", equalTo(2)));

        mockMvc.perform(get("/actuator/ssoSessions")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_JSON)
                .queryParam("type", SingleSignOnSessionsEndpoint.SsoSessionReportOptions.PROXIED.getType())
                .queryParam("username", username)
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.activeSsoSessions.length()", equalTo(1)));

        mockMvc.perform(get("/actuator/ssoSessions")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_JSON)
                .queryParam("type", SingleSignOnSessionsEndpoint.SsoSessionReportOptions.DIRECT.getType())
                .queryParam("username", username)
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.activeSsoSessions.length()", equalTo(1)));
    }
}

