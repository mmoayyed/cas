package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.mcp.audit.CasMcpAuditor;
import org.apereo.cas.mcp.audit.CasMcpOperation;
import org.apereo.cas.web.BaseCasRestActuatorEndpoint;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apereo.inspektr.common.spi.PrincipalResolver;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.endpoint.Access;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * Lists the MCP sessions this CAS node started, with the user and OAuth client each is bound to and when it was started
 * and last used, and lets an administrator end one. Sessions are named by their reference, never their identifier, which
 * a client presents to use the session. Ending a session is audited; its client starts a new session with its next
 * request. Sessions are kept per node, so each node lists its own.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Endpoint(id = "mcpSessions", defaultAccess = Access.NONE)
public class CasMcpSessionsEndpoint extends BaseCasRestActuatorEndpoint {
    private final ObjectProvider<CasMcpSessionRegistry> sessionRegistry;

    private final ObjectProvider<CasMcpAuditor> auditor;

    public CasMcpSessionsEndpoint(final CasConfigurationProperties casProperties,
                                  final ConfigurableApplicationContext applicationContext,
                                  final ObjectProvider<CasMcpSessionRegistry> sessionRegistry,
                                  final ObjectProvider<CasMcpAuditor> auditor) {
        super(casProperties, applicationContext);
        this.sessionRegistry = sessionRegistry;
        this.auditor = auditor;
    }

    /**
     * List the MCP sessions of this node.
     *
     * @return the sessions, the most recently used first
     */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "List the MCP sessions this CAS node started, the most recently used first")
    public List<CasMcpSessionRegistry.McpSession> sessions() {
        return sessionRegistry.stream().flatMap(registry -> registry.sessions().stream()).toList();
    }

    /**
     * End an MCP session of this node.
     *
     * @param reference the reference of the session
     * @return the ended session, or {@code 404} when this node has no session with that reference
     */
    @DeleteMapping(path = "/{reference}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "End an MCP session of this CAS node; its client starts a new session with its next request",
        parameters = @Parameter(name = "reference", required = true, in = ParameterIn.PATH, description = "The reference of the session"))
    public ResponseEntity<CasMcpSessionRegistry.McpSession> end(@PathVariable final String reference) {
        val ended = sessionRegistry.stream().flatMap(registry -> registry.end(reference).stream()).findFirst();
        ended.ifPresent(session -> auditor.ifAvailable(instance -> instance.recordSessionEnded(new CasMcpOperation(currentAdministrator(),
            "session", Map.of("session", session.reference(), "user", session.user()), CasMcpOperation.Outcome.SUCCESS, session.client()))));
        return ResponseEntity.of(ended);
    }

    private static String currentAdministrator() {
        val authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && StringUtils.isNotBlank(authentication.getName())
            ? authentication.getName()
            : PrincipalResolver.UNKNOWN_USER;
    }
}
