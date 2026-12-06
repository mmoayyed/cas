package org.apereo.cas.mcp.resources;

import module java.base;
import org.apereo.cas.oidc.discovery.OidcServerDiscoverySettings;
import org.apereo.cas.oidc.jwks.generator.OidcJsonWebKeystoreGeneratorService;
import org.apereo.cas.util.function.FunctionUtils;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.jose4j.jwk.JsonWebKey;
import org.springframework.ai.mcp.annotation.McpResource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.prepost.PreAuthorize;
import tools.jackson.databind.json.JsonMapper;

/**
 * This is {@link CasOidcResources}. It offers the documents CAS publishes as an OpenID Connect provider as MCP resources:
 * the discovery document and the public keys of the keystore, which relying parties fetch anyway. Private key material is
 * never included.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@RequiredArgsConstructor
public class CasOidcResources {
    /**
     * The URI of the discovery document.
     */
    public static final String DISCOVERY_URI = "cas://oidc/discovery";

    /**
     * The URI of the public keys.
     */
    public static final String JWKS_URI = "cas://oidc/jwks";

    private static final JsonMapper MAPPER = JsonMapper.builder()
        .changeDefaultPropertyInclusion(inclusion -> inclusion.withValueInclusion(JsonInclude.Include.NON_NULL))
        .build();

    private final ObjectProvider<OidcServerDiscoverySettings> discoverySettings;

    private final ObjectProvider<OidcJsonWebKeystoreGeneratorService> keystoreGeneratorService;

    /**
     * The discovery document.
     *
     * @return the discovery document as JSON
     */
    @McpResource(uri = DISCOVERY_URI, name = "casOidcDiscovery", title = "CAS OpenID Connect Discovery",
        description = "The OpenID Connect discovery document CAS publishes at /.well-known/openid-configuration: issuer, "
            + "endpoints, supported scopes, claims, grant and response types, and signing and encryption algorithms.",
        mimeType = "application/json")
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public String describeDiscovery() {
        val settings = discoverySettings.getIfAvailable();
        return settings != null
            ? MAPPER.writeValueAsString(settings)
            : MAPPER.writeValueAsString(Map.of("reason", "OpenID Connect discovery is not available"));
    }

    /**
     * The public keys of the keystore.
     *
     * @return the public keys as a JSON web key set
     */
    @McpResource(uri = JWKS_URI, name = "casOidcJwks", title = "CAS OpenID Connect Keys",
        description = "The public keys CAS signs and encrypts OpenID Connect tokens with, as a JSON web key set. Private key "
            + "material is never included.",
        mimeType = "application/json")
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public String describeJwks() {
        val generator = keystoreGeneratorService.getIfAvailable();
        val resource = generator != null ? FunctionUtils.doUnchecked(() -> generator.find().orElse(null)) : null;
        if (resource == null) {
            return MAPPER.writeValueAsString(Map.of("reason", "The OpenID Connect keystore is not available"));
        }
        val keystore = FunctionUtils.doUnchecked(() -> OidcJsonWebKeystoreGeneratorService.toJsonWebKeyStore(resource));
        return keystore.toJson(JsonWebKey.OutputControlLevel.PUBLIC_ONLY);
    }
}
