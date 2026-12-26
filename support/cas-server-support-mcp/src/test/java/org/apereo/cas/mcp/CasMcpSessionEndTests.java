package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.mcp.audit.CasMcpAuditor;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.ticket.Ticket;
import org.apereo.cas.ticket.TicketFactory;
import org.apereo.cas.ticket.TransientSessionTicket;
import org.apereo.cas.ticket.registry.TicketRegistry;
import lombok.val;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcStreamableServerTransportProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * This is {@link CasMcpSessionEndTests}. A session that CAS no longer keeps, because an administrator ended it on this node
 * or another one, no longer takes the place of a new session in the transport of the node that started it, although the
 * idle timeout is far away. Only one test method starts transport sessions: the cap of one session is shared by the whole
 * context.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Tag("MCP")
@SpringBootTest(classes = BaseCasMcpTests.SharedTestConfiguration.class,
    properties = {
        "cas.mcp.max-sessions=1",
        "cas.mcp.session-idle-timeout=PT1H",
        "management.endpoints.web.exposure.include=mcpSessions",
        "cas.monitor.endpoints.endpoint.defaults.access=ANONYMOUS",
        "management.endpoint.mcpSessions.access=UNRESTRICTED"
    },
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(CasTestExtension.class)
class CasMcpSessionEndTests extends BaseCasMcpTests {
    @Autowired
    @Qualifier("casMcpSessionsEndpoint")
    private CasMcpSessionsEndpoint casMcpSessionsEndpoint;

    @Autowired
    @Qualifier("casMcpSessionRegistry")
    private CasMcpSessionRegistry casMcpSessionRegistry;

    @Autowired
    @Qualifier(TicketRegistry.BEAN_NAME)
    private TicketRegistry ticketRegistry;

    @Autowired
    @Qualifier(TicketFactory.BEAN_NAME)
    private TicketFactory ticketFactory;

    private static <T> ObjectProvider<T> providerOf(final Class<T> type, final T bean) {
        return new StaticListableBeanFactory(Map.<String, Object>of(type.getSimpleName(), bean)).getBeanProvider(type);
    }

    /**
     * A ticket registry kept in a map that, like the default and Hazelcast registries, writes an updated ticket whether or
     * not it is still there; it runs an action, once, right after the next read of a transient session ticket and right
     * before the next update.
     */
    private static TicketRegistry storingRegistry(final Map<String, Ticket> stored, final AtomicReference<Runnable> afterRead,
                                                  final AtomicReference<Runnable> beforeUpdate)
            throws Exception {
        val registry = mock(TicketRegistry.class);
        when(registry.addTicket(any(Ticket.class))).thenAnswer(invocation -> {
            val ticket = invocation.getArgument(0, Ticket.class);
            stored.put(ticket.getId(), ticket);
            return ticket;
        });
        when(registry.updateTicket(any(Ticket.class))).thenAnswer(invocation -> {
            Optional.ofNullable(beforeUpdate.getAndSet(null)).ifPresent(Runnable::run);
            val ticket = invocation.getArgument(0, Ticket.class);
            stored.put(ticket.getId(), ticket);
            return ticket;
        });
        when(registry.getTicket(anyString())).thenAnswer(invocation -> stored.get(invocation.getArgument(0, String.class)));
        when(registry.getTicket(anyString(), eq(TransientSessionTicket.class))).thenAnswer(invocation -> {
            val ticket = stored.get(invocation.getArgument(0, String.class));
            Optional.ofNullable(afterRead.getAndSet(null)).ifPresent(Runnable::run);
            return ticket;
        });
        when(registry.deleteTicket(anyString())).thenAnswer(invocation -> stored.remove(invocation.getArgument(0, String.class)) != null ? 1 : 0);
        when(registry.query(any())).thenAnswer(_ -> List.copyOf(stored.values()));
        return registry;
    }

    private static List<String> references(final CasMcpSessionRegistry registry) {
        return registry.sessions().stream().map(CasMcpSessionRegistry.McpSession::reference).toList();
    }

    private static void markUsedAt(final Map<String, Ticket> stored, final String sessionId, final long millis) {
        val ticket = (TransientSessionTicket) stored.get(CasMcpSessionRegistry.ticketIdOf(CasMcpSessionRegistry.referenceOf(sessionId)));
        ticket.putProperty(CasMcpSessionRegistry.LAST_USED, millis);
    }

    /**
     * A session an administrator ends on this node gives its place to the next session right away. A session ended on
     * another node gives its place once its client names it, here with its own {@code DELETE}, which is answered as for a
     * session that does not exist. A session this node's transport does not hold, as one another node started, is answered
     * with {@code 404} by the transport and stays with its own node.
     */
    @Test
    void verifyEndedSessionsGiveTheirPlaceToNewSessions() throws Throwable {
        val first = initialize(MCP_ADMIN);
        verifyNewSessionIsRefused();
        val firstReference = CasMcpSessionRegistry.referenceOf(first);
        assertEquals(firstReference, Objects.requireNonNull(casMcpSessionsEndpoint.end(firstReference).getBody()).reference());

        val second = initialize(MCP_ADMIN);
        assertNotEquals(first, second);
        assertTrue(send(MCP_ADMIN, second, jsonRpcRequest("tools/list", "{}")).contains("explainLogin"));
        verifyNewSessionIsRefused();
        mockMvc.perform(post(MCP_ENDPOINT)
                .with(MCP_ADMIN)
                .header(MCP_SESSION_ID, first)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                .content(jsonRpcRequest("tools/list", "{}")))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.error.code").value(-32001));

        val secondReference = CasMcpSessionRegistry.referenceOf(second);
        val otherNode = new CasMcpSessionRegistry(providerOf(TicketRegistry.class, ticketRegistry),
            providerOf(TicketFactory.class, ticketFactory), Duration.ofHours(1), 1);
        assertTrue(otherNode.end(secondReference).isPresent());
        assertTrue(casMcpSessionsEndpoint.sessions().stream().noneMatch(session -> secondReference.equals(session.reference())));
        mockMvc.perform(delete(MCP_ENDPOINT).with(MCP_ADMIN).header(MCP_SESSION_ID, second))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.error.code").value(-32001));

        val third = initialize(MCP_ADMIN);
        assertNotEquals(second, third);
        assertTrue(send(MCP_ADMIN, third, jsonRpcRequest("tools/list", "{}")).contains("explainLogin"));
        val listed = casMcpSessionsEndpoint.sessions().stream().map(CasMcpSessionRegistry.McpSession::reference).toList();
        assertTrue(listed.contains(CasMcpSessionRegistry.referenceOf(third)));
        assertFalse(listed.contains(firstReference));
        assertFalse(listed.contains(secondReference));

        val unknown = UUID.randomUUID().toString();
        casMcpSessionRegistry.register(unknown, "mcpadmin", null, null);
        val unknownReference = CasMcpSessionRegistry.referenceOf(unknown);
        assertTrue(casMcpSessionsEndpoint.sessions().stream().anyMatch(session -> unknownReference.equals(session.reference())));
        mockMvc.perform(post(MCP_ENDPOINT)
                .with(MCP_ADMIN)
                .header(MCP_SESSION_ID, unknown)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                .content(jsonRpcRequest("tools/list", "{}")))
            .andExpect(status().isNotFound());
        assertTrue(casMcpSessionsEndpoint.sessions().stream().anyMatch(session -> unknownReference.equals(session.reference())));
        assertTrue(casMcpSessionsEndpoint.end(unknownReference).getStatusCode().is2xxSuccessful());
        assertTrue(send(MCP_ADMIN, third, jsonRpcRequest("tools/list", "{}")).contains("explainLogin"));
    }

    /**
     * The sweep of a node hands over, for its transport to close, the sessions it started that were ended on another node or
     * whose ticket is gone, as after the idle timeout, and only those, which it then no longer remembers; a session kept
     * again because the transport could not close it is handed over once more; and the tickets of the sessions a node
     * started are removed when the node stops. These sessions exist in the ticket registry only, not in the transport.
     */
    @Test
    void verifySweepHandsOverSessionsNoLongerKept() throws Throwable {
        val nodeA = new CasMcpSessionRegistry(providerOf(TicketRegistry.class, ticketRegistry),
            providerOf(TicketFactory.class, ticketFactory), Duration.ofHours(1), 10);
        val nodeB = new CasMcpSessionRegistry(providerOf(TicketRegistry.class, ticketRegistry),
            providerOf(TicketFactory.class, ticketFactory), Duration.ofHours(1), 10);
        val endedElsewhere = UUID.randomUUID().toString();
        val expired = UUID.randomUUID().toString();
        val kept = UUID.randomUUID().toString();
        List.of(endedElsewhere, expired, kept).forEach(sessionId -> nodeA.register(sessionId, "casuser", null, null));

        assertTrue(nodeB.end(CasMcpSessionRegistry.referenceOf(endedElsewhere)).isPresent());
        ticketRegistry.deleteTicket(CasMcpSessionRegistry.ticketIdOf(CasMcpSessionRegistry.referenceOf(expired)));
        assertEquals(Set.of(endedElsewhere, expired), nodeA.unboundSessions());
        assertFalse(nodeA.release(endedElsewhere));
        assertFalse(nodeA.release(expired));
        assertFalse(nodeA.release(kept));
        assertTrue(nodeA.use(kept, "casuser", null, null));

        nodeA.retain(endedElsewhere);
        assertTrue(nodeA.release(endedElsewhere));
        assertFalse(nodeA.release(endedElsewhere));

        val keptTicket = CasMcpSessionRegistry.ticketIdOf(CasMcpSessionRegistry.referenceOf(kept));
        assertNotNull(ticketRegistry.getTicket(keptTicket));
        nodeA.destroy();
        assertNull(ticketRegistry.getTicket(keptTicket));
    }

    /**
     * The sweep reads the tickets of the sessions its node started, by identifier, and never queries the transient session
     * tickets of the registry, which also hold delegated authentication requests, web sessions and shared counters that a
     * query would read and decode.
     */
    @Test
    void verifySweepReadsOnlyTheTicketsOfItsOwnSessions() throws Throwable {
        val stored = new ConcurrentHashMap<String, Ticket>();
        val registry = mock(TicketRegistry.class);
        when(registry.addTicket(any(Ticket.class))).thenAnswer(invocation -> {
            val ticket = invocation.getArgument(0, Ticket.class);
            stored.put(ticket.getId(), ticket);
            return ticket;
        });
        when(registry.getTicket(anyString())).thenAnswer(invocation -> stored.get(invocation.getArgument(0, String.class)));
        val node = new CasMcpSessionRegistry(providerOf(TicketRegistry.class, registry),
            providerOf(TicketFactory.class, ticketFactory), Duration.ofHours(1), 10);
        val kept = UUID.randomUUID().toString();
        val gone = UUID.randomUUID().toString();
        List.of(kept, gone).forEach(sessionId -> node.register(sessionId, "casuser", null, null));
        stored.remove(CasMcpSessionRegistry.ticketIdOf(CasMcpSessionRegistry.referenceOf(gone)));

        assertEquals(Set.of(gone), node.unboundSessions());
        verify(registry, never()).query(any());
        val read = mockingDetails(registry).getInvocations()
            .stream()
            .filter(invocation -> "getTicket".equals(invocation.getMethod().getName()))
            .map(invocation -> invocation.getArgument(0, String.class))
            .toList();
        assertEquals(Set.of(CasMcpSessionRegistry.ticketIdOf(CasMcpSessionRegistry.referenceOf(kept)),
            CasMcpSessionRegistry.ticketIdOf(CasMcpSessionRegistry.referenceOf(gone))), Set.copyOf(read));
    }

    /**
     * The sessions of all nodes are read from the registry once for a few seconds, so a page that keeps asking for them does
     * not read every transient session ticket each time. A session this node starts, ends or forgets shows right away; one
     * started or ended on another node once the sessions are read again.
     */
    @Test
    void verifySessionsAreReadOnceForAFewSeconds() throws Throwable {
        val stored = new ConcurrentHashMap<String, Ticket>();
        val registry = storingRegistry(stored, new AtomicReference<>(), new AtomicReference<>());
        val node = new CasMcpSessionRegistry(providerOf(TicketRegistry.class, registry),
            providerOf(TicketFactory.class, ticketFactory), Duration.ZERO, 10);
        val otherNode = new CasMcpSessionRegistry(providerOf(TicketRegistry.class, registry),
            providerOf(TicketFactory.class, ticketFactory), Duration.ZERO, 10);
        val start = Instant.now(Clock.systemUTC());
        node.setClock(Clock.fixed(start, ZoneOffset.UTC));

        val first = UUID.randomUUID().toString();
        node.register(first, "casuser", null, null);
        assertEquals(List.of(CasMcpSessionRegistry.referenceOf(first)), references(node));
        assertEquals(List.of(CasMcpSessionRegistry.referenceOf(first)), references(node));
        verify(registry, times(1)).query(any());

        val second = UUID.randomUUID().toString();
        otherNode.register(second, "casuser", null, null);
        assertEquals(List.of(CasMcpSessionRegistry.referenceOf(first)), references(node));
        node.setClock(Clock.fixed(start.plusSeconds(20), ZoneOffset.UTC));
        assertTrue(references(node).contains(CasMcpSessionRegistry.referenceOf(second)));
        verify(registry, times(2)).query(any());

        assertTrue(otherNode.end(CasMcpSessionRegistry.referenceOf(first)).isPresent());
        assertTrue(references(node).contains(CasMcpSessionRegistry.referenceOf(first)));
        assertTrue(node.end(CasMcpSessionRegistry.referenceOf(second)).isPresent());
        assertEquals(List.of(), references(node));
        verify(registry, times(3)).query(any());

        val third = UUID.randomUUID().toString();
        node.register(third, "casuser", null, null);
        assertEquals(List.of(CasMcpSessionRegistry.referenceOf(third)), references(node));
        node.forget(third);
        assertEquals(List.of(), references(node));
        verify(registry, times(5)).query(any());
    }

    /**
     * A session whose idle time runs out while the listing is kept is no longer listed, though the listing is not read again.
     */
    @Test
    void verifySessionIdleWhileListingIsKeptIsNotListed() throws Throwable {
        val stored = new ConcurrentHashMap<String, Ticket>();
        val registry = storingRegistry(stored, new AtomicReference<>(), new AtomicReference<>());
        val node = new CasMcpSessionRegistry(providerOf(TicketRegistry.class, registry),
            providerOf(TicketFactory.class, ticketFactory), Duration.ofSeconds(20), 10);
        val start = Instant.now(Clock.systemUTC());
        node.setClock(Clock.fixed(start, ZoneOffset.UTC));
        val sessionId = UUID.randomUUID().toString();
        node.register(sessionId, "casuser", null, null);

        node.setClock(Clock.fixed(start.plusSeconds(15), ZoneOffset.UTC));
        assertEquals(List.of(CasMcpSessionRegistry.referenceOf(sessionId)), references(node));
        node.setClock(Clock.fixed(start.plusSeconds(21), ZoneOffset.UTC));
        assertEquals(List.of(), references(node));
        verify(registry, times(1)).query(any());
    }

    /**
     * A session used after the listing was read, here on another node, stays listed once the idle time the listing knew of
     * has run out: it is read again by its id rather than the whole listing.
     */
    @Test
    void verifySessionUsedWhileListingIsKeptStaysListed() throws Throwable {
        val stored = new ConcurrentHashMap<String, Ticket>();
        val registry = storingRegistry(stored, new AtomicReference<>(), new AtomicReference<>());
        val node = new CasMcpSessionRegistry(providerOf(TicketRegistry.class, registry),
            providerOf(TicketFactory.class, ticketFactory), Duration.ofSeconds(20), 10);
        val start = Instant.now(Clock.systemUTC());
        node.setClock(Clock.fixed(start, ZoneOffset.UTC));
        val sessionId = UUID.randomUUID().toString();
        node.register(sessionId, "casuser", null, null);

        node.setClock(Clock.fixed(start.plusSeconds(15), ZoneOffset.UTC));
        assertEquals(List.of(CasMcpSessionRegistry.referenceOf(sessionId)), references(node));
        markUsedAt(stored, sessionId, start.plusSeconds(18).toEpochMilli());
        node.setClock(Clock.fixed(start.plusSeconds(21), ZoneOffset.UTC));
        assertEquals(List.of(CasMcpSessionRegistry.referenceOf(sessionId)), references(node));
        verify(registry, times(1)).query(any());
    }

    /**
     * A new session is bound before its response is sent: the transport writes and flushes the response, and a client may
     * name the session as soon as it reads it, as with the notification that follows initialization. The session is bound
     * once, whether the transport adds or sets the header, whatever the case of its name.
     */
    @Test
    void verifyNewSessionIsBoundBeforeItsResponseIsSent() throws Throwable {
        val node = spy(new CasMcpSessionRegistry(providerOf(TicketRegistry.class, ticketRegistry),
            providerOf(TicketFactory.class, ticketFactory), Duration.ofHours(1), 10));
        val filter = new CasMcpSessionBindingFilter(AnyRequestMatcher.INSTANCE,
            new StaticListableBeanFactory().getBeanProvider(CasMcpAuditor.class), node,
            new StaticListableBeanFactory().getBeanProvider(WebMvcStreamableServerTransportProvider.class));
        val sessionId = UUID.randomUUID().toString();
        val boundWhenSent = new AtomicBoolean();
        val chain = (FilterChain) (_, response) -> {
            val servletResponse = (HttpServletResponse) response;
            servletResponse.addHeader("mcp-session-id", sessionId);
            servletResponse.setHeader(MCP_SESSION_ID, sessionId);
            servletResponse.setContentType(MediaType.APPLICATION_JSON_VALUE);
            servletResponse.getWriter().write("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}");
            servletResponse.flushBuffer();
            boundWhenSent.set(node.use(sessionId, "casuser", null, null));
        };
        val previousClientInfo = ClientInfoHolder.getClientInfo();
        val previousContext = SecurityContextHolder.getContext();
        try {
            ClientInfoHolder.clear();
            SecurityContextHolder.setContext(SecurityContextHolder.createEmptyContext());
            SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("casuser", null, "ROLE_MCP_ADMIN"));
            val response = new MockHttpServletResponse();
            filter.doFilter(new MockHttpServletRequest("POST", "/cas/mcp"), response, chain);
            assertTrue(response.isCommitted());
            assertEquals(sessionId, response.getHeader(MCP_SESSION_ID));
        } finally {
            SecurityContextHolder.setContext(previousContext);
            ClientInfoHolder.setClientInfo(previousClientInfo);
        }
        assertTrue(boundWhenSent.get());
        verify(node).register(sessionId, "casuser", null, null);
        node.forget(sessionId);
    }

    /**
     * A session ended on another node while a request of its client marks it as used stays ended, whether it is ended right
     * after the request read it or right before the request writes it back: the registry here, like the default and
     * Hazelcast registries, writes an updated ticket whether or not it is still there. A session that is not ended is still
     * marked as used.
     */
    @Test
    void verifySessionEndedWhileMarkedAsUsedStaysEnded() throws Throwable {
        val stored = new ConcurrentHashMap<String, Ticket>();
        val afterRead = new AtomicReference<Runnable>();
        val beforeUpdate = new AtomicReference<Runnable>();
        val registry = storingRegistry(stored, afterRead, beforeUpdate);
        val node = new CasMcpSessionRegistry(providerOf(TicketRegistry.class, registry),
            providerOf(TicketFactory.class, ticketFactory), Duration.ZERO, 10);
        val otherNode = new CasMcpSessionRegistry(providerOf(TicketRegistry.class, registry),
            providerOf(TicketFactory.class, ticketFactory), Duration.ZERO, 10);
        val longAgo = Instant.now(Clock.systemUTC()).minus(Duration.ofMinutes(5)).toEpochMilli();

        val endedAfterRead = UUID.randomUUID().toString();
        val endedAfterReadTicket = CasMcpSessionRegistry.ticketIdOf(CasMcpSessionRegistry.referenceOf(endedAfterRead));
        node.register(endedAfterRead, "casuser", null, null);
        markUsedAt(stored, endedAfterRead, longAgo);
        afterRead.set(() -> otherNode.end(CasMcpSessionRegistry.referenceOf(endedAfterRead)));
        node.use(endedAfterRead, "casuser", null, null);
        assertNull(afterRead.get());
        assertFalse(stored.containsKey(endedAfterReadTicket));
        assertFalse(node.use(endedAfterRead, "casuser", null, null));

        val endedBeforeWrite = UUID.randomUUID().toString();
        val endedBeforeWriteTicket = CasMcpSessionRegistry.ticketIdOf(CasMcpSessionRegistry.referenceOf(endedBeforeWrite));
        node.register(endedBeforeWrite, "casuser", null, null);
        markUsedAt(stored, endedBeforeWrite, longAgo);
        beforeUpdate.set(() -> otherNode.end(CasMcpSessionRegistry.referenceOf(endedBeforeWrite)));
        node.use(endedBeforeWrite, "casuser", null, null);
        assertNull(beforeUpdate.get());
        assertFalse(stored.containsKey(endedBeforeWriteTicket));
        assertFalse(node.use(endedBeforeWrite, "casuser", null, null));
        assertTrue(otherNode.sessions().stream().map(CasMcpSessionRegistry.McpSession::reference)
            .noneMatch(reference -> reference.equals(CasMcpSessionRegistry.referenceOf(endedAfterRead))
                || reference.equals(CasMcpSessionRegistry.referenceOf(endedBeforeWrite))));

        val kept = UUID.randomUUID().toString();
        node.register(kept, "casuser", null, null);
        markUsedAt(stored, kept, longAgo);
        assertTrue(node.use(kept, "casuser", null, null));
        val keptTicket = (TransientSessionTicket) stored.get(CasMcpSessionRegistry.ticketIdOf(CasMcpSessionRegistry.referenceOf(kept)));
        assertNotNull(keptTicket);
        assertTrue(((Number) keptTicket.getProperties().get(CasMcpSessionRegistry.LAST_USED)).longValue() > longAgo);
        assertTrue(node.use(kept, "casuser", null, null));
    }

    /**
     * A ticket registry that keeps no tickets, such as the stateless one, hands back a ticket that stands in for the one it
     * was given and cannot read the session back by its identifier: the node that started the session keeps it instead, so
     * its client can use it, and no one else can.
     */
    @Test
    void verifySessionIsKeptByItsNodeWhenRegistryKeepsNoTickets() throws Throwable {
        val standIn = mock(Ticket.class);
        when(standIn.isStateless()).thenReturn(true);
        val registry = mock(TicketRegistry.class);
        when(registry.addTicket(any(Ticket.class))).thenReturn(standIn);
        val node = new CasMcpSessionRegistry(providerOf(TicketRegistry.class, registry),
            providerOf(TicketFactory.class, ticketFactory), Duration.ofHours(1), 10);
        val sessionId = UUID.randomUUID().toString();
        node.register(sessionId, "casuser", null, null);
        assertTrue(node.use(sessionId, "casuser", null, null));
        assertFalse(node.use(sessionId, "mcpoperator", null, null));
        assertEquals(List.of(CasMcpSessionRegistry.referenceOf(sessionId)), references(node));
    }

    private void verifyNewSessionIsRefused() throws Exception {
        mockMvc.perform(post(MCP_ENDPOINT)
                .with(MCP_ADMIN)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                .content(jsonRpcRequest("initialize", """
                    {"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"cas-tests","version":"1.0.0"}}
                    """)))
            .andExpect(status().isServiceUnavailable())
            .andExpect(header().doesNotExist(MCP_SESSION_ID))
            .andExpect(jsonPath("$.error.message").value("Max number of sessions reached"));
    }
}
