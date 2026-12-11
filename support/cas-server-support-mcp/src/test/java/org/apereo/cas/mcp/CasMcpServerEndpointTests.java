package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.mcp.oauth.CasMcpPalantirClient;
import org.apereo.cas.test.CasTestExtension;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link CasMcpServerEndpointTests}.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Tag("MCP")
@SpringBootTest(classes = BaseCasMcpTests.SharedTestConfiguration.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
    "management.endpoints.web.exposure.include=*",
    "management.endpoint.mcpServer.access=UNRESTRICTED",
    "CasFeatureModule.AI.mcp-write.enabled=true",
    "cas.mcp.tool-timeout=PT20S"
})
@ExtendWith(CasTestExtension.class)
class CasMcpServerEndpointTests extends BaseCasMcpTests {
    @Autowired
    @Qualifier("casMcpServerEndpoint")
    private CasMcpServerEndpoint casMcpServerEndpoint;

    @Test
    void verifyServerIsDescribed() {
        val server = casMcpServerEndpoint.describe();
        assertNotNull(server);
        assertEquals("Apereo CAS MCP Server", server.name());
        assertFalse(server.version().isBlank());
        assertTrue(server.endpoint().startsWith("/"));
        assertNotNull(server.capabilities().tools());
        assertFalse(server.resources().isEmpty() && server.resourceTemplates().isEmpty());
        assertFalse(server.prompts().isEmpty());
        val names = server.tools().stream().map(CasMcpServerEndpoint.McpToolDescription::name).toList();
        assertEquals(names.stream().sorted().toList(), names);
        val signIn = server.signIn();
        assertNotNull(signIn);
        assertEquals(CasMcpPalantirClient.CLIENT_ID, signIn.clientId());
        assertTrue(signIn.redirectUri().endsWith(CasMcpPalantirClient.CALLBACK_PATH));
        assertTrue(signIn.resource().endsWith(server.endpoint()));
        assertTrue(signIn.discoveryUrl().endsWith("/.well-known/openid-configuration"));
    }

    @Test
    void verifyToolsCarryWhatCasAdds() {
        val tools = Objects.requireNonNull(casMcpServerEndpoint.describe()).tools().stream()
            .collect(Collectors.toMap(CasMcpServerEndpoint.McpToolDescription::name, Function.identity()));

        val reader = tools.get("findSessions");
        assertNotNull(reader);
        assertFalse(reader.changesCas());
        assertEquals("MCP_ADMIN", reader.role());
        assertNull(reader.timeLimit());
        assertFalse(Objects.requireNonNull(reader.description()).isBlank());
        assertTrue(((Map<?, ?>) reader.inputSchema().get("properties")).containsKey("username"));
        assertNotNull(reader.outputSchema());

        val writer = tools.get("revokeSessions");
        assertNotNull(writer);
        assertTrue(writer.changesCas());
        assertEquals("MCP_OPERATOR", writer.role());

        val outsideReader = tools.get("geolocateAddress");
        assertNotNull(outsideReader);
        assertEquals(20L, outsideReader.timeLimit());
        assertTrue(Objects.requireNonNull(outsideReader.annotations()).openWorldHint());
    }
}
