package org.apereo.cas.mcp.audit;

import module java.base;
import org.apereo.cas.audit.AuditableEntity;
import org.apereo.cas.mcp.CasMcpOperationNotConfirmedException;
import org.apereo.cas.mcp.CasMcpToolRateLimitExceededException;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpPrompt;
import org.springframework.ai.mcp.annotation.McpResource;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;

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
     * The name of an MCP method, as clients call it: the tool name, the URI template of the resource, or the prompt name.
     *
     * @param method the method
     * @return the name
     */
    public static String nameOf(final Method method) {
        val tool = method.getAnnotation(McpTool.class);
        if (tool != null) {
            return StringUtils.defaultIfBlank(tool.name(), method.getName());
        }
        val resource = method.getAnnotation(McpResource.class);
        if (resource != null) {
            return StringUtils.defaultIfBlank(resource.uri(), method.getName());
        }
        val prompt = method.getAnnotation(McpPrompt.class);
        return prompt != null ? StringUtils.defaultIfBlank(prompt.name(), method.getName()) : method.getName();
    }

    /**
     * What an MCP method is: a tool, a resource or a prompt.
     *
     * @param method the method
     * @return {@code tool}, {@code resource}, {@code prompt}, or {@code other}
     */
    public static String kindOf(final Method method) {
        if (method.isAnnotationPresent(McpTool.class)) {
            return "tool";
        }
        if (method.isAnnotationPresent(McpResource.class)) {
            return "resource";
        }
        return method.isAnnotationPresent(McpPrompt.class) ? "prompt" : "other";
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
        INSUFFICIENT_SCOPE;

        /**
         * How a call ended that failed with an error.
         *
         * @param error the error
         * @return the outcome
         */
        public static Outcome of(final Throwable error) {
            return switch (error) {
                case AccessDeniedException _ -> DENIED;
                case AuthenticationException _ -> DENIED;
                case CasMcpOperationNotConfirmedException _ -> NOT_CONFIRMED;
                case CasMcpToolRateLimitExceededException _ -> THROTTLED;
                default -> FAILED;
            };
        }
    }
}
