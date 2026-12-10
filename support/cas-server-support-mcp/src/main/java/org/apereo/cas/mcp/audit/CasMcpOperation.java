package org.apereo.cas.mcp.audit;

import module java.base;
import org.apereo.cas.audit.AuditableEntity;
import org.jspecify.annotations.Nullable;

/**
 * This is {@link CasMcpOperation}, one call an MCP client made to a CAS MCP tool, resource or prompt, one request the MCP
 * endpoint refused before the MCP server saw it, or an MCP session an administrator ended, as recorded in the CAS audit
 * trail.
 *
 * @author Misagh Moayyed
 * @param operator  the authenticated MCP user who made the call, the user a refused request was made as, when known, or
 *                  the administrator who ended a session
 * @param operation the tool name, the URI template of the resource, the prompt name, or what a refused request was refused for
 * @param arguments the arguments of the call, by name
 * @param outcome   how the call ended
 * @param client    the OAuth client the caller used, when the call was made with an access token
 * @since 8.1.0
 */
public record CasMcpOperation(String operator, String operation, Map<String, String> arguments, Outcome outcome,
                              @Nullable String client) implements AuditableEntity {

    public CasMcpOperation(final String operator, final String operation, final Map<String, String> arguments, final Outcome outcome) {
        this(operator, operation, arguments, outcome, null);
    }

    @Override
    public String getAuditablePrincipal() {
        return operator;
    }

    /**
     * How a call ended.
     */
    public enum Outcome {
        /**
         * The call completed.
         */
        SUCCESS,
        /**
         * The caller was not allowed to make the call.
         */
        DENIED,
        /**
         * The call failed with an error.
         */
        FAILED,
        /**
         * The person at the MCP client did not confirm a call that changes CAS.
         */
        NOT_CONFIRMED,
        /**
         * The request to the MCP endpoint could not be authenticated.
         */
        UNAUTHENTICATED,
        /**
         * The request to the MCP endpoint was refused because its client failed to authenticate too often, or the call
         * was refused because its caller called the tool too often.
         */
        THROTTLED,
        /**
         * The access token of the request lacks the scope the request needs, so the client is asked to step up.
         */
        INSUFFICIENT_SCOPE
    }
}
