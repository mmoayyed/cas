package org.apereo.cas.configuration.model.support.mcp;

import module java.base;
import org.apereo.cas.configuration.support.DurationCapable;
import org.apereo.cas.configuration.support.RequiresModule;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;
import org.springframework.boot.context.properties.NestedConfigurationProperty;

/**
 * This is {@link McpServerProperties}, the settings of the CAS MCP server.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@RequiresModule(name = "cas-server-support-mcp")
@Getter
@Setter
@Accessors(chain = true)
public class McpServerProperties implements Serializable {
    @Serial
    private static final long serialVersionUID = 4127315046839711021L;

    /**
     * Access to the MCP server with OAuth access tokens issued by CAS.
     */
    @NestedConfigurationProperty
    private McpOAuthProperties oauth = new McpOAuthProperties();

    /**
     * How long a tool that only reads but calls systems outside of CAS, such as attribute repositories, SAML2 metadata
     * sources or certificate revocation lists, may run before the call fails with an error, so that a slow or unreachable
     * system does not hold the request of the MCP client.
     */
    @DurationCapable
    private String toolTimeout = "PT30S";

    /**
     * How long an MCP session may stay unused before it is ended, so that sessions that clients start and abandon do not
     * accumulate; a client whose session has ended starts a new one. A value of zero, {@code -1} or {@code INFINITE} means
     * there is no idle timeout: sessions are kept until the client or an administrator ends them, or their node stops (the
     * session of a node that stopped abruptly stays listed until an administrator ends it). It must be longer than the
     * keep-alive interval of the MCP server, when one is set.
     */
    @DurationCapable
    private String sessionIdleTimeout = "PT30M";

    /**
     * The largest number of MCP sessions a CAS node keeps at once; a client that starts one more is refused until other
     * sessions end.
     */
    private long maxSessions = 1_000L;

    /**
     * How many times a minute one caller, a user together with the OAuth client they use, may call one MCP tool that
     * calls systems outside of CAS or that changes CAS; calls over the limit fail with an error that says when to try
     * again. Other tools are not limited, and neither are the tools a tool calls in turn. Calls are counted per CAS node.
     * A value of zero or less turns the limit off.
     */
    private int toolCallsPerMinute = 30;
}
