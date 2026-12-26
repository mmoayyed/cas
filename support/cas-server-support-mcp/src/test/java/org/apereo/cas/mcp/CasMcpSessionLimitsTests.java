package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.test.CasTestExtension;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import static org.awaitility.Awaitility.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * This is {@link CasMcpSessionLimitsTests}. A CAS node keeps no more MCP sessions than {@code cas.mcp.max-sessions}, and
 * ends a session unused for longer than {@code cas.mcp.session-idle-timeout}. One test method only: the cap of one session
 * is shared by the whole context.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Tag("MCP")
@SpringBootTest(classes = BaseCasMcpTests.SharedTestConfiguration.class,
    properties = {
        "cas.mcp.max-sessions=1",
        "cas.mcp.session-idle-timeout=PT5S",
        "management.endpoints.web.exposure.include=mcpSessions",
        "cas.monitor.endpoints.endpoint.defaults.access=ANONYMOUS",
        "management.endpoint.mcpSessions.access=UNRESTRICTED"
    },
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(CasTestExtension.class)
class CasMcpSessionLimitsTests extends BaseCasMcpTests {
    @Autowired
    @Qualifier("casMcpSessionsEndpoint")
    private CasMcpSessionsEndpoint casMcpSessionsEndpoint;

    private static String initializeRequest() {
        return jsonRpcRequest("initialize", """
            {"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"cas-tests","version":"1.0.0"}}
            """);
    }

    /**
     * A second session is refused while the first one lives; once the first one has been idle for longer than the
     * timeout, CAS forgets it, a request that names it is answered as for a session that does not exist, and the
     * transport ends it too, which lets a new session start. The idle session is watched through the sessions
     * endpoint only: a request naming the session would keep it alive.
     */
    @Test
    void verifySessionsAreCappedAndIdleSessionsEnd() throws Throwable {
        val sessionId = initialize(MCP_ADMIN);
        val reference = CasMcpSessionRegistry.referenceOf(sessionId);
        assertTrue(casMcpSessionsEndpoint.sessions().stream().anyMatch(session -> reference.equals(session.reference())));

        mockMvc.perform(post(MCP_ENDPOINT)
                .with(MCP_ADMIN)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                .content(initializeRequest()))
            .andExpect(status().isServiceUnavailable())
            .andExpect(header().doesNotExist(MCP_SESSION_ID))
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.jsonrpc").value("2.0"))
            .andExpect(jsonPath("$.error.code").value(-32603))
            .andExpect(jsonPath("$.error.message").value("Max number of sessions reached"));
        assertEquals(List.of(reference), casMcpSessionsEndpoint.sessions().stream().map(CasMcpSessionRegistry.McpSession::reference).toList());

        await().atMost(Duration.ofSeconds(30))
            .pollInterval(Duration.ofMillis(250))
            .until(() -> casMcpSessionsEndpoint.sessions().stream().noneMatch(session -> reference.equals(session.reference())));
        mockMvc.perform(post(MCP_ENDPOINT)
                .with(MCP_ADMIN)
                .header(MCP_SESSION_ID, sessionId)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                .content(jsonRpcRequest("tools/list", "{}")))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.error.code").value(-32001))
            .andExpect(jsonPath("$.error.message").value("Session not found"));

        val next = new AtomicReference<String>();
        await().atMost(Duration.ofSeconds(30))
            .pollInterval(Duration.ofMillis(500))
            .untilAsserted(() -> next.set(initialize(MCP_ADMIN)));
        assertNotEquals(sessionId, next.get());
        assertTrue(send(MCP_ADMIN, next.get(), jsonRpcRequest("tools/list", "{}")).contains("explainLogin"));
    }
}
