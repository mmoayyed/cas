package org.apereo.cas.mcp.resources;

import module java.base;
import org.apereo.cas.support.saml.idp.metadata.locator.SamlIdPMetadataLocator;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.springframework.ai.mcp.annotation.McpResource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.prepost.PreAuthorize;
import tools.jackson.databind.json.JsonMapper;

/**
 * This is {@link CasSamlIdPResources}. It offers the metadata CAS publishes as a SAML2 identity provider as an MCP
 * resource, as service providers fetch it from the metadata endpoint. Reading it never generates metadata, signing or
 * encryption keys; it only reads what the identity provider already has.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@RequiredArgsConstructor
public class CasSamlIdPResources {
    /**
     * The URI of the identity provider metadata.
     */
    public static final String METADATA_URI = "cas://saml/idp-metadata";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private final ObjectProvider<SamlIdPMetadataLocator> metadataLocator;

    /**
     * The metadata of the identity provider.
     *
     * @return the metadata as XML
     */
    @McpResource(uri = METADATA_URI, name = "casSamlIdPMetadata", title = "CAS SAML2 Identity Provider Metadata",
        description = "The SAML2 metadata CAS publishes as an identity provider at /idp/metadata: its entity id, single sign-on "
            + "and single logout endpoints, and signing and encryption certificates.",
        mimeType = "application/samlmetadata+xml")
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public String describeMetadata() {
        val locator = metadataLocator.getIfAvailable();
        if (locator == null) {
            return reason("The SAML2 identity provider is not configured");
        }
        try {
            val metadata = locator.resolveMetadata(Optional.empty());
            if (metadata == null || !metadata.exists()) {
                return reason("The SAML2 identity provider has no metadata yet; it is generated when it is first requested");
            }
            return metadata.getContentAsString(StandardCharsets.UTF_8);
        } catch (final Throwable e) {
            return reason(Objects.requireNonNullElseGet(e.getMessage(), () -> e.getClass().getSimpleName()));
        }
    }

    private static String reason(final String reason) {
        return MAPPER.writeValueAsString(Map.of("reason", reason));
    }
}
