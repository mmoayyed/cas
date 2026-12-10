package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.support.Beans;
import org.apereo.cas.mcp.oauth.CasMcpBearerTokenAuthenticationFilter;
import org.apereo.cas.mcp.oauth.CasMcpPalantirClient;
import org.apereo.cas.web.BaseCasRestActuatorEndpoint;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema;
import io.swagger.v3.oas.annotations.Operation;
import lombok.val;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.endpoint.Access;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Describes the MCP server of CAS for administrators: the tools, resources, resource templates and prompts it offers,
 * as MCP clients see them, and for each tool whether it changes CAS, the role it requires and how long it may run.
 * It only reads; calling a tool goes through the MCP endpoint itself, with its own authentication, confirmation and
 * auditing.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Endpoint(id = "mcpServer", defaultAccess = Access.NONE)
public class CasMcpServerEndpoint extends BaseCasRestActuatorEndpoint {
    private final ObjectProvider<McpSyncServer> mcpSyncServer;

    private final String mcpEndpoint;

    private final ObjectProvider<CasMcpPalantirClient> palantirClient;

    public CasMcpServerEndpoint(final CasConfigurationProperties casProperties,
                                final ConfigurableApplicationContext applicationContext,
                                final ObjectProvider<McpSyncServer> mcpSyncServer,
                                final String mcpEndpoint,
                                final ObjectProvider<CasMcpPalantirClient> palantirClient) {
        super(casProperties, applicationContext);
        this.mcpSyncServer = mcpSyncServer;
        this.mcpEndpoint = mcpEndpoint;
        this.palantirClient = palantirClient;
    }

    /**
     * Describe the MCP server.
     *
     * @return the description, or nothing when the MCP server is not running
     */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Describe the MCP server: its tools, resources, resource templates and prompts")
    public @Nullable McpServerDescription describe() {
        val server = mcpSyncServer.getIfAvailable();
        if (server == null) {
            return null;
        }
        val operatorTools = CasMcpToolListFilter.findOperatorTools(applicationContext.getBeanFactory());
        val timeLimit = Beans.newDuration(casProperties.getMcp().getToolTimeout()).toSeconds();
        val info = server.getServerInfo();
        val tools = server.listTools().stream()
            .map(tool -> McpToolDescription.of(tool, operatorTools.contains(tool.name()), timeLimit))
            .sorted(Comparator.comparing(McpToolDescription::name))
            .toList();
        return new McpServerDescription(info.name(), info.version(), Strings.CS.prependIfMissing(mcpEndpoint, "/"),
            server.getServerCapabilities(), tools,
            server.listResources().stream().sorted(Comparator.comparing(McpSchema.Resource::uri)).toList(),
            server.listResourceTemplates().stream().sorted(Comparator.comparing(McpSchema.ResourceTemplate::uriTemplate)).toList(),
            server.listPrompts().stream().sorted(Comparator.comparing(McpSchema.Prompt::name)).toList(),
            palantirClient.getIfAvailable());
    }

    /**
     * The MCP server, as administrators see it.
     *
     * @param name              the name of the server
     * @param version           the version of the server
     * @param endpoint          the path of the MCP endpoint, under the CAS context path
     * @param capabilities      what the server supports
     * @param tools             the tools
     * @param resources         the resources
     * @param resourceTemplates the resource templates
     * @param prompts           the prompts
     * @param signIn            how Palantir signs in to the MCP server with CAS, when OpenID Connect is available
     */
    public record McpServerDescription(String name, String version, String endpoint, McpSchema.ServerCapabilities capabilities,
                                       List<McpToolDescription> tools, List<McpSchema.Resource> resources,
                                       List<McpSchema.ResourceTemplate> resourceTemplates, List<McpSchema.Prompt> prompts,
                                       @Nullable CasMcpPalantirClient signIn) {
    }

    /**
     * One tool, as MCP clients see it, and what CAS adds about it.
     *
     * @param name         the name
     * @param title        the title
     * @param description  the description
     * @param inputSchema  the JSON schema of its arguments
     * @param outputSchema the JSON schema of its structured result
     * @param annotations  the hints it gives clients
     * @param changesCas   whether it changes CAS, and so asks for confirmation
     * @param role         the role a caller needs to call it
     * @param timeLimit    how many seconds it may run, when it reads from systems outside CAS
     */
    public record McpToolDescription(String name, @Nullable String title, @Nullable String description,
                                     Map<String, Object> inputSchema, @Nullable Map<String, Object> outputSchema,
                                     McpSchema.@Nullable ToolAnnotations annotations, boolean changesCas, String role,
                                     @Nullable Long timeLimit) {
        static McpToolDescription of(final McpSchema.Tool tool, final boolean changesCas, final long timeLimit) {
            val annotations = tool.annotations();
            val outsideReader = annotations != null && Boolean.TRUE.equals(annotations.readOnlyHint())
                && Boolean.TRUE.equals(annotations.openWorldHint());
            val role = changesCas ? CasMcpBearerTokenAuthenticationFilter.ROLE_MCP_OPERATOR : CasMcpBearerTokenAuthenticationFilter.ROLE_MCP_ADMIN;
            return new McpToolDescription(tool.name(), tool.title(), tool.description(),
                Objects.requireNonNullElseGet(tool.inputSchema(), Map::of), tool.outputSchema(), annotations, changesCas,
                Strings.CS.removeStart(role, "ROLE_"), outsideReader ? timeLimit : null);
        }
    }
}
