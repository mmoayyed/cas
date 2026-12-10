package org.apereo.cas.mcp.audit;

import org.apereo.inspektr.audit.annotation.Audit;

/**
 * This is {@link CasMcpAuditor}. Calling {@link #record(CasMcpOperation)} hands an MCP call to the CAS audit trail through
 * the regular {@link Audit} machinery, so the record goes wherever CAS audit records go and is subject to the same
 * audit settings.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
public class CasMcpAuditor {
    /**
     * The audit action of an MCP call; the outcome is appended, such as {@code MCP_TOOL_CALL_SUCCESS}.
     */
    public static final String AUDIT_ACTION = "MCP_TOOL_CALL";

    /**
     * The audit action of a request refused at the MCP endpoint; the outcome is appended, such as {@code MCP_ACCESS_UNAUTHENTICATED}.
     */
    public static final String AUDIT_ACCESS_ACTION = "MCP_ACCESS";

    /**
     * The audit action of an MCP session that an administrator ended; the outcome is appended, such as
     * {@code MCP_SESSION_END_SUCCESS}.
     */
    public static final String AUDIT_SESSION_END_ACTION = "MCP_SESSION_END";

    /**
     * The name of the audit action resolver of MCP calls.
     */
    public static final String AUDIT_ACTION_RESOLVER = "MCP_TOOL_CALL_ACTION_RESOLVER";

    /**
     * The name of the audit resource resolver of MCP calls.
     */
    public static final String AUDIT_RESOURCE_RESOLVER = "MCP_TOOL_CALL_RESOURCE_RESOLVER";

    /**
     * Record an MCP call in the audit trail.
     *
     * @param operation the call
     * @return the call
     */
    @Audit(action = AUDIT_ACTION, actionResolverName = AUDIT_ACTION_RESOLVER, resourceResolverName = AUDIT_RESOURCE_RESOLVER)
    public CasMcpOperation record(final CasMcpOperation operation) {
        return operation;
    }

    /**
     * Record a request to the MCP endpoint that was refused before it reached the MCP server, such as a failed
     * authentication, a throttled client, an access token without the scope a tool needs, an unexpected origin or a
     * session of another user, under the action {@link #AUDIT_ACCESS_ACTION} with the outcome appended.
     *
     * @param operation the refused request
     * @return the refused request
     */
    @Audit(action = AUDIT_ACCESS_ACTION, actionResolverName = AUDIT_ACTION_RESOLVER, resourceResolverName = AUDIT_RESOURCE_RESOLVER)
    public CasMcpOperation recordAccess(final CasMcpOperation operation) {
        return operation;
    }

    /**
     * Record an MCP session that an administrator ended, under the action {@link #AUDIT_SESSION_END_ACTION} with the
     * outcome appended.
     *
     * @param operation the ended session: the administrator, the session reference and the user who started it
     * @return the ended session
     */
    @Audit(action = AUDIT_SESSION_END_ACTION, actionResolverName = AUDIT_ACTION_RESOLVER, resourceResolverName = AUDIT_RESOURCE_RESOLVER)
    public CasMcpOperation recordSessionEnded(final CasMcpOperation operation) {
        return operation;
    }
}
