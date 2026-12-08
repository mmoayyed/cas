package org.apereo.cas.mcp.tools;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.mcp.CasMcpEvaluationContextFactory;
import org.apereo.cas.oidc.OidcConstants;
import org.apereo.cas.oidc.discovery.OidcServerDiscoverySettingsFactory;
import org.apereo.cas.oidc.issuer.OidcIssuerService;
import org.apereo.cas.oidc.jwks.generator.OidcJsonWebKeystoreGeneratorService;
import org.apereo.cas.oidc.jwks.rotation.OidcJsonWebKeystoreRotationService;
import org.apereo.cas.oidc.scopes.OidcAttributeReleasePolicyFactory;
import org.apereo.cas.services.OidcRegisteredService;
import org.apereo.cas.services.RegisteredServiceAttributeReleasePolicyContext;
import org.apereo.cas.services.RegisteredServiceUsernameProviderContext;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.support.oauth.profile.OAuth20ProfileScopeToAttributesFilter;
import org.apereo.cas.support.oauth.services.OAuthRegisteredService;
import org.apereo.cas.support.oauth.services.RegisteredServiceOAuthResourceMatcher;
import org.apereo.cas.util.function.FunctionUtils;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Builder;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jose4j.jwk.JsonWebKey;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.access.prepost.PreAuthorize;

/**
 * This is {@link CasOidcTools}, available when OpenID Connect support is included in the build.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@RequiredArgsConstructor
public class CasOidcTools {
    private final ServicesManager servicesManager;

    private final ObjectProvider<OidcIssuerService> oidcIssuerService;

    private final ObjectProvider<OidcJsonWebKeystoreGeneratorService> oidcJsonWebKeystoreGeneratorService;

    private final CasConfigurationProperties casProperties;

    private final ObjectProvider<CasMcpEvaluationContextFactory> evaluationContextFactory;

    private final ObjectProvider<OAuth20ProfileScopeToAttributesFilter> profileScopeToAttributesFilter;

    private final ObjectProvider<OidcAttributeReleasePolicyFactory> attributeReleasePolicyFactory;

    private final ConfigurableApplicationContext applicationContext;

    /**
     * Find an OAuth or OpenID Connect client registration by its client id.
     *
     * @param clientId the client id
     * @return the client registration summary
     */
    @McpTool(description = "Find an OAuth or OpenID Connect client registration by its client id and summarize it: "
        + "redirect URI pattern, grant and response types, scopes, audience, allowed resource indicators (RFC 8707), "
        + "client authentication method, token settings and, "
        + "for OpenID Connect clients, the issuer and ID token signing and encryption settings. Client secrets are never "
        + "returned, only whether one is configured."
        + CasMcpToolDescriptions.UNTRUSTED_DATA,
        title = "Find OpenID Connect Client",
        generateOutputSchema = true,
        annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
            idempotentHint = true, openWorldHint = false))
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public OidcClient findOidcClient(
        @McpToolParam(description = "The client id of the OAuth or OpenID Connect client")
        final String clientId) {
        val client = findClient(clientId);
        if (client == null) {
            return OidcClient.builder()
                .clientId(clientId)
                .reason("No OAuth or OpenID Connect client is registered with client id " + clientId)
                .build();
        }
        val summary = OidcClient.builder()
            .clientId(clientId)
            .id(client.getId())
            .name(client.getName())
            .type(client.getFriendlyName())
            .redirectUriPattern(client.getServiceId())
            .enabled(client.getAccessStrategy().isServiceAccessAllowed(client, null))
            .supportedGrantTypes(sorted(client.getSupportedGrantTypes()))
            .supportedResponseTypes(sorted(client.getSupportedResponseTypes()))
            .scopes(sorted(client.getScopes()))
            .audience(sorted(client.getAudience()))
            .allowedResources(sorted(client.getAllowedResources()))
            .tokenEndpointAuthenticationMethod(client.getTokenEndpointAuthenticationMethod())
            .clientSecretConfigured(client.getClientSecrets() != null && !client.getClientSecrets().isEmpty())
            .bypassApprovalPrompt(client.isBypassApprovalPrompt())
            .generateRefreshToken(client.isGenerateRefreshToken())
            .jwtAccessToken(client.isJwtAccessToken())
            .dpopBoundAccessTokens(client.isDpopBoundAccessTokens())
            .tlsClientCertificateBoundAccessTokens(client.isTlsClientCertificateBoundAccessTokens());
        if (client instanceof final OidcRegisteredService oidcClient) {
            val issuerService = oidcIssuerService.getIfAvailable();
            if (issuerService != null) {
                summary.issuer(issuerService.determineIssuer(Optional.of(oidcClient)));
            }
            summary.applicationType(oidcClient.getApplicationType())
                .subjectType(oidcClient.getSubjectType())
                .sectorIdentifierUri(oidcClient.getSectorIdentifierUri())
                .idTokenSigningAlg(oidcClient.getIdTokenSigningAlg())
                .encryptIdToken(oidcClient.isEncryptIdToken())
                .idTokenEncryptionAlg(oidcClient.getIdTokenEncryptionAlg())
                .jwks(describeClientJwks(oidcClient.getJwks()));
        }
        return summary.build();
    }

    /**
     * Check whether an OAuth or OpenID Connect client may request a resource indicator.
     *
     * @param clientId the client id
     * @param resource the resource indicator
     * @return the outcome
     */
    @McpTool(description = "Check whether an OAuth or OpenID Connect client may request a resource with the RFC 8707 "
        + "resource parameter, as CAS decides it: the resource must be an absolute URI without a fragment that fully matches "
        + "one of the regular expressions in the client's allowed resources or in those CAS allows for every client "
        + "(cas.authn.oauth.core.allowed-resources). Reports the expression that matched and where it is defined, or why "
        + "the request would be refused with invalid_target, and the audience an access token issued for the resource carries.",
        title = "Check OAuth Client Resource",
        generateOutputSchema = true,
        annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
            idempotentHint = true, openWorldHint = false))
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public ResourceCheck checkOidcClientResource(
        @McpToolParam(description = "The client id of the OAuth or OpenID Connect client")
        final String clientId,
        @McpToolParam(description = "The resource indicator to check, i.e. https://api.example.org/orders")
        final String resource) {
        val client = findClient(clientId);
        if (client == null) {
            return ResourceCheck.builder().clientId(clientId).resource(resource).allowed(false)
                .reason("No OAuth or OpenID Connect client is registered with client id " + clientId)
                .build();
        }
        val check = ResourceCheck.builder()
            .clientId(clientId)
            .resource(resource)
            .allowedResources(sorted(client.getAllowedResources()));
        if (!RegisteredServiceOAuthResourceMatcher.isValidResource(resource)) {
            return check.allowed(false).reason("The resource is not an absolute URI without a fragment").build();
        }
        val casAllowedResources = casProperties.getAuthn().getOauth().getCore().getAllowedResources();
        if (!casAllowedResources.isEmpty()) {
            check.casAllowedResources(List.copyOf(casAllowedResources));
        }
        val matchedByClient = RegisteredServiceOAuthResourceMatcher.findAllowedResource(client.getAllowedResources(), resource);
        val matched = matchedByClient.or(() -> RegisteredServiceOAuthResourceMatcher.findAllowedResource(casAllowedResources, resource));
        if (matched.isEmpty()) {
            return check.allowed(false).reason("The resource matches none of the allowed resources of the client or of CAS").build();
        }
        check.matchedBy(matchedByClient.isPresent() ? "client" : "cas.authn.oauth.core.allowed-resources");
        val audience = new LinkedHashSet<String>(client.getAudience().isEmpty() ? List.of(client.getClientId()) : client.getAudience());
        audience.add(resource);
        return check.allowed(true).matchedPattern(matched.orElseThrow()).audience(List.copyOf(audience)).build();
    }

    /**
     * List the keys of the CAS OpenID Connect keystore.
     *
     * @return the public key summaries
     */
    @McpTool(description = "List the keys of the CAS OpenID Connect keystore with their key id, type, algorithm, "
        + "use and rotation state (current, future or previous), along with the issuer. Key material is never returned.",
        title = "List OpenID Connect Keys",
        generateOutputSchema = true,
        annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
            idempotentHint = true, openWorldHint = false))
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public JwksKeys listJwksKeys() {
        val issuerService = oidcIssuerService.getIfAvailable();
        val issuer = issuerService != null ? issuerService.determineIssuer(Optional.empty()) : null;
        val generator = oidcJsonWebKeystoreGeneratorService.getIfAvailable();
        val resource = generator != null ? FunctionUtils.doUnchecked(() -> generator.find().orElse(null)) : null;
        if (resource == null) {
            return new JwksKeys(issuer, 0, List.of(), "The OpenID Connect keystore is not available");
        }
        val keys = FunctionUtils.doUnchecked(() -> OidcJsonWebKeystoreGeneratorService.toJsonWebKeyStore(resource)).getJsonWebKeys()
            .stream()
            .map(CasOidcTools::describeKey)
            .toList();
        return new JwksKeys(issuer, keys.size(), keys, null);
    }

    /**
     * Describe a key of the keystore without its key material.
     *
     * @param key the key
     * @return the key id, type, algorithm, use and rotation state
     */
    static JwksKey describeKey(final JsonWebKey key) {
        return new JwksKey(key.getKeyId(), key.getKeyType(), key.getAlgorithm(), key.getUse(),
            OidcJsonWebKeystoreRotationService.JsonWebKeyLifecycleStates.getJsonWebKeyState(key).name());
    }

    private @Nullable OAuthRegisteredService findClient(final String clientId) {
        return servicesManager.getAllServicesOfType(OAuthRegisteredService.class)
            .stream()
            .filter(OAuthRegisteredService.class::isInstance)
            .map(OAuthRegisteredService.class::cast)
            .filter(service -> clientId.equals(service.getClientId()))
            .findFirst()
            .orElse(null);
    }

    /**
     * Preview the claims CAS would release to an OpenID Connect client for a person and a set of scopes. Each scope is
     * reported with what happens to it: a scope CAS does not support is dropped from authorization requests; when the
     * client lists no scopes beyond {@code openid}, its own attribute release policy decides the claims of every other
     * scope; otherwise a scope the client is not registered for releases nothing, and the claims of the other scopes
     * come from the policy CAS assigns to that scope. The person is resolved for the URL the client's redirect URI
     * expression starts with, or the CAS server when it does not start with one. The released claims are what the scope
     * filter of the userinfo endpoint and ID token lets through for all the scopes together, before claim names and
     * values are mapped; whether the ID token carries them for flows other than {@code response_type=id_token} depends
     * on the CAS setting or the client setting that forces it.
     *
     * @param username the username of the person
     * @param clientId the client id of the OpenID Connect client
     * @param scopes   the scopes, separated by spaces; the scopes the client is registered for when blank
     * @return the claims per scope and the released claims
     */
    @McpTool(description = "Preview the OpenID Connect claims CAS would release to a client for a person: for each scope, "
        + "whether CAS supports it, whether the client is registered for it and which claims it releases, then the claims "
        + "and values the userinfo endpoint and ID token would carry for all the scopes together, the subject, and whether "
        + "the ID token carries these claims for the authorization code flow. Without scopes, the scopes the client is "
        + "registered for are used.",
        title = "Preview OpenID Connect Claims",
        generateOutputSchema = true,
        annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
            idempotentHint = true, openWorldHint = false))
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public OidcClaimsPreview previewOidcClaims(
        @McpToolParam(description = "The username of the person")
        final String username,
        @McpToolParam(description = "The client id of the OpenID Connect client")
        final String clientId,
        @McpToolParam(description = "The scopes, separated by spaces, such as 'openid profile email'; the scopes the client "
            + "is registered for when blank", required = false)
        @Nullable final String scopes) {
        val builder = OidcClaimsPreview.builder().username(username).clientId(clientId);
        if (!(findClient(clientId) instanceof final OidcRegisteredService client)) {
            return builder.reason("No OpenID Connect client is registered with client id " + clientId).build();
        }
        val requestedScopes = StringUtils.isNotBlank(scopes)
            ? new LinkedHashSet<>(List.of(StringUtils.split(scopes)))
            : new LinkedHashSet<>(sorted(client.getScopes()));
        val serviceUrl = CasMcpEvaluationContextFactory.applicationUrlOf(client.getServiceId())
            .orElseGet(() -> casProperties.getServer().getPrefix());
        val context = evaluationContextFactory.getObject().build(username, serviceUrl);
        val principal = context.principal();
        val supportedScopes = OidcServerDiscoverySettingsFactory.resolveScopesSupported(casProperties);
        val clientScopes = client.getScopes();
        val scopeFree = clientScopes.isEmpty() || Set.of(OidcConstants.StandardScopes.OPENID.getScope()).containsAll(clientScopes);
        val policies = attributeReleasePolicyFactory.getObject().resolvePolicies(client);
        val scopeClaims = requestedScopes.stream()
            .map(scope -> {
                if (!supportedScopes.contains(scope)) {
                    return new ScopeClaims(scope, ScopeOutcome.NOT_SUPPORTED, List.of());
                }
                if (scopeFree) {
                    return new ScopeClaims(scope, ScopeOutcome.CLIENT_POLICY, List.of());
                }
                if (!clientScopes.contains(scope)) {
                    return new ScopeClaims(scope, ScopeOutcome.NOT_REGISTERED, List.of());
                }
                val policy = policies.get(scope);
                if (policy == null) {
                    return new ScopeClaims(scope, ScopeOutcome.NO_CLAIMS, List.of());
                }
                val releaseContext = RegisteredServiceAttributeReleasePolicyContext.builder()
                    .registeredService(client)
                    .service(context.service())
                    .principal(principal)
                    .applicationContext(applicationContext)
                    .build();
                val claims = FunctionUtils.doUnchecked(() -> policy.getAttributes(releaseContext));
                return new ScopeClaims(scope, claims.isEmpty() ? ScopeOutcome.NO_CLAIMS : ScopeOutcome.RELEASED, sorted(claims.keySet()));
            })
            .toList();
        val effectiveScopes = requestedScopes.stream().filter(supportedScopes::contains).collect(Collectors.toCollection(LinkedHashSet::new));
        val released = FunctionUtils.doUnchecked(() -> profileScopeToAttributesFilter.getObject()
            .filter(context.service(), principal, client, effectiveScopes, null));
        val claims = released != null ? new TreeMap<>(released.getAttributes()) : new TreeMap<String, List<Object>>();
        val usernameContext = RegisteredServiceUsernameProviderContext.builder()
            .registeredService(client)
            .service(context.service())
            .principal(principal)
            .releasingAttributes(claims)
            .applicationContext(applicationContext)
            .build();
        val subject = FunctionUtils.doUnchecked(() -> client.getUsernameAttributeProvider().resolveUsername(usernameContext));
        return builder
            .subject(subject)
            .scopes(scopeClaims)
            .claims(claims)
            .claimsInIdToken(casProperties.getAuthn().getOidc().getIdToken().isIncludeIdTokenClaims() || client.isIncludeIdTokenClaims())
            .build();
    }

    private static String describeClientJwks(final String jwks) {
        if (StringUtils.isBlank(jwks)) {
            return "NONE";
        }
        return Strings.CI.startsWithAny(jwks, "http://", "https://", "file:", "classpath:") ? jwks : "INLINE";
    }

    private static List<String> sorted(final @Nullable Collection<String> values) {
        return values != null ? new TreeSet<>(values).stream().toList() : List.of();
    }

    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OidcClient(String clientId, @Nullable Long id, @Nullable String name, @Nullable String type,
                             @Nullable String redirectUriPattern, @Nullable Boolean enabled, @Nullable List<String> supportedGrantTypes,
                             @Nullable List<String> supportedResponseTypes, @Nullable List<String> scopes,
                             @Nullable List<String> audience, @Nullable List<String> allowedResources,
                             @Nullable String tokenEndpointAuthenticationMethod, @Nullable Boolean clientSecretConfigured,
                             @Nullable Boolean bypassApprovalPrompt, @Nullable Boolean generateRefreshToken,
                             @Nullable Boolean jwtAccessToken, @Nullable Boolean dpopBoundAccessTokens,
                             @Nullable Boolean tlsClientCertificateBoundAccessTokens, @Nullable String issuer,
                             @Nullable String applicationType, @Nullable String subjectType, @Nullable String sectorIdentifierUri,
                             @Nullable String idTokenSigningAlg, @Nullable Boolean encryptIdToken,
                             @Nullable String idTokenEncryptionAlg, @Nullable String jwks, @Nullable String reason) {
    }

    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ResourceCheck(String clientId, String resource, boolean allowed, @Nullable String matchedPattern,
                                @Nullable String matchedBy, @Nullable List<String> allowedResources,
                                @Nullable List<String> casAllowedResources, @Nullable List<String> audience,
                                @Nullable String reason) {
    }

    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OidcClaimsPreview(String username, String clientId, @Nullable String subject, @Nullable List<ScopeClaims> scopes,
                                    @Nullable Map<String, List<Object>> claims, @Nullable Boolean claimsInIdToken,
                                    @Nullable String reason) {
    }

    public record ScopeClaims(String scope, ScopeOutcome outcome, List<String> claims) {
    }

    /**
     * What happens to a scope of an authorization request.
     */
    public enum ScopeOutcome {
        /**
         * The scope releases claims.
         */
        RELEASED,
        /**
         * The scope is accepted but releases no claims, such as {@code openid} or {@code offline_access}.
         */
        NO_CLAIMS,
        /**
         * CAS does not support the scope and drops it from authorization requests.
         */
        NOT_SUPPORTED,
        /**
         * The client is not registered for the scope, so it releases nothing.
         */
        NOT_REGISTERED,
        /**
         * The client lists no scopes beyond {@code openid}, so its own attribute release policy decides the claims rather
         * than the policy of each scope.
         */
        CLIENT_POLICY
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record JwksKeys(@Nullable String issuer, int count, List<JwksKey> keys, @Nullable String reason) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record JwksKey(@Nullable String keyId, @Nullable String keyType, @Nullable String algorithm, @Nullable String use,
                          String state) {
    }
}
