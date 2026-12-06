package org.apereo.cas.mcp.tools;

import module java.base;
import org.apereo.cas.oidc.issuer.OidcIssuerService;
import org.apereo.cas.oidc.jwks.rotation.OidcJsonWebKeystoreRotationService;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.prepost.PreAuthorize;

/**
 * This is {@link CasOidcAdministrationTools}, available when OpenID Connect is included in the build and the
 * {@code mcp-write} feature is turned on. It rotates and revokes the keys CAS signs and encrypts OpenID Connect tokens
 * with, as the {@code oidcJwks} actuator endpoint does, and reports the keys without their key material.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@RequiredArgsConstructor
public class CasOidcAdministrationTools {
    /**
     * Rotate the keys of the keystore.
     */
    public static final String ACTION_ROTATE = "rotate";

    /**
     * Remove the previous keys of the keystore.
     */
    public static final String ACTION_REVOKE = "revoke";

    private final ObjectProvider<OidcIssuerService> oidcIssuerService;

    private final ObjectProvider<OidcJsonWebKeystoreRotationService> rotationService;

    /**
     * Rotate or revoke the signing keys.
     *
     * @param action   rotate or revoke
     * @param exchange the MCP exchange, to ask the person at the MCP client to confirm
     * @return the keys of the keystore afterwards
     */
    @McpTool(description = "Rotate or revoke the keys CAS signs and encrypts OpenID Connect tokens with. rotate makes the "
        + "current key previous, the future key current and adds a new future key; tokens signed with the previous key stay "
        + "valid while relying parties still find it in the published keys. revoke removes the previous keys, so tokens signed "
        + "with them can no longer be verified. Returns the key ids, types, algorithms, uses and states afterwards, never key "
        + "material. Use listJwksKeys first.",
        title = "Rotate Signing Keys",
        generateOutputSchema = true,
        annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
            idempotentHint = false, openWorldHint = false))
    @PreAuthorize("hasRole('MCP_OPERATOR')")
    public CasOidcTools.JwksKeys rotateSigningKeys(
        @McpToolParam(description = "rotate to rotate the keys, or revoke to remove the previous keys")
        final String action,
        @Nullable final McpSyncServerExchange exchange) {
        val issuerService = oidcIssuerService.getIfAvailable();
        val issuer = issuerService != null ? issuerService.determineIssuer(Optional.empty()) : null;
        val service = rotationService.getIfAvailable();
        if (service == null) {
            return new CasOidcTools.JwksKeys(issuer, 0, List.of(), "Rotating OpenID Connect keys is not available");
        }
        if (!Strings.CI.equalsAny(action, ACTION_ROTATE, ACTION_REVOKE)) {
            return new CasOidcTools.JwksKeys(issuer, 0, List.of(), "The action must be rotate or revoke");
        }
        val keystore = Strings.CI.equals(action, ACTION_ROTATE) ? service.rotate() : service.revoke();
        if (keystore == null) {
            return new CasOidcTools.JwksKeys(issuer, 0, List.of(), "The OpenID Connect keystore is not available");
        }
        val keys = keystore.getJsonWebKeys().stream().map(CasOidcTools::describeKey).toList();
        return new CasOidcTools.JwksKeys(issuer, keys.size(), keys, null);
    }
}
