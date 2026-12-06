package org.apereo.cas.mcp.tools;

import module java.base;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.Builder;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.prepost.PreAuthorize;

/**
 * This is {@link CasAccountAccessAdministrationTools}, which takes away everything that lets a person, or whoever holds
 * their credentials, get back into applications without logging in again: single sign-on sessions, OAuth and OpenID
 * Connect tokens and trusted devices, and optionally the multifactor authentication devices they registered. It makes
 * its changes through the other tools that change CAS, which run without asking again once this tool is confirmed;
 * parts whose module is not included or whose tool is turned off are skipped and named in the result. Ending sessions
 * reports its progress to clients that ask for it.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@RequiredArgsConstructor
public class CasAccountAccessAdministrationTools {
    private final ObjectProvider<CasAdministrationTools> administrationTools;

    private final ObjectProvider<CasOAuthAdministrationTools> oauthAdministrationTools;

    private final ObjectProvider<CasTrustedDeviceAdministrationTools> trustedDeviceAdministrationTools;

    private final ObjectProvider<CasWebAuthnAdministrationTools> webAuthnAdministrationTools;

    private final ObjectProvider<CasOneTimeTokenAdministrationTools> oneTimeTokenAdministrationTools;

    /**
     * Revoke the access of a person whose account is compromised.
     *
     * @param username                       the username
     * @param removeMultifactorRegistrations whether to also remove the multifactor authentication devices of the person
     * @param exchange                       the MCP exchange, to ask the person at the MCP client to confirm
     * @param request                        the tool call request, which carries the progress token of the client
     * @return what was revoked and what was skipped
     */
    @McpTool(description = "Revoke all access of a person whose account may be compromised: end their single sign-on "
        + "sessions with single logout, revoke their OAuth/OpenID Connect access and refresh tokens, and remove their trusted "
        + "devices so the next login asks for multifactor authentication again. With removeMultifactorRegistrations, also "
        + "remove their WebAuthn and one-time password devices, so they must register new ones, which can lock the real owner "
        + "out until a help desk registers a device for them. Parts that are not available are skipped and listed.",
        title = "Revoke Account Access",
        generateOutputSchema = true,
        annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
            idempotentHint = true, openWorldHint = false))
    @PreAuthorize("hasRole('MCP_OPERATOR')")
    public AccountAccessRevocation revokeAccountAccess(
        @McpToolParam(description = "The username (principal id) of the person")
        final String username,
        @McpToolParam(description = "true to also remove the WebAuthn and one-time password devices the person registered "
            + "for multifactor authentication; false to keep them")
        final boolean removeMultifactorRegistrations,
        @Nullable final McpSyncServerExchange exchange,
        final McpSchema.@Nullable CallToolRequest request) {
        val skipped = new ArrayList<String>();
        val result = AccountAccessRevocation.builder().username(username).multifactorRegistrationsRemoved(removeMultifactorRegistrations);
        result.sessions(run(administrationTools, "single sign-on sessions", skipped,
            tools -> tools.revokeSessions(username, null, exchange, request)));
        result.oauthTokens(run(oauthAdministrationTools, "OAuth/OpenID Connect tokens", skipped,
            tools -> tools.revokeOAuthTokens(username, null, null)));
        result.trustedDevices(run(trustedDeviceAdministrationTools, "trusted devices", skipped,
            tools -> tools.removeTrustedDevices(username, null, null)));
        if (removeMultifactorRegistrations) {
            result.webAuthnDevices(run(webAuthnAdministrationTools, "WebAuthn devices", skipped,
                tools -> tools.removeWebAuthnDevices(username, null)));
            result.oneTimeTokenAccounts(run(oneTimeTokenAdministrationTools, "one-time password devices", skipped,
                tools -> tools.removeOneTimeTokenAccounts(username, null, null)));
        }
        return result.skipped(List.copyOf(skipped)).build();
    }

    private static <T, R> @Nullable R run(final ObjectProvider<T> tools, final String part, final List<String> skipped,
                                          final Function<T, R> action) {
        val available = tools.getIfAvailable();
        if (available == null) {
            skipped.add(part);
            return null;
        }
        return action.apply(available);
    }

    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AccountAccessRevocation(String username, boolean multifactorRegistrationsRemoved,
                                         CasAdministrationTools.@Nullable RevokedSessions sessions,
                                         CasOAuthAdministrationTools.@Nullable RevokedOAuthTokens oauthTokens,
                                         CasTrustedDeviceAdministrationTools.@Nullable RemovedTrustedDevices trustedDevices,
                                         CasWebAuthnAdministrationTools.@Nullable RemovedWebAuthnDevices webAuthnDevices,
                                         CasOneTimeTokenAdministrationTools.@Nullable RemovedOneTimeTokenAccounts oneTimeTokenAccounts,
                                         List<String> skipped) {
    }
}
