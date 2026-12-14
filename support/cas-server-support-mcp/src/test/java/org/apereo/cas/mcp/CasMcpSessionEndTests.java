package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.ticket.Ticket;
import org.apereo.cas.ticket.TicketFactory;
import org.apereo.cas.ticket.registry.TicketRegistry;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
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
