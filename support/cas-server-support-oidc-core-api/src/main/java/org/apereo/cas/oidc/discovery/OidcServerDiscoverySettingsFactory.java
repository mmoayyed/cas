package org.apereo.cas.oidc.discovery;

import module java.base;
import org.apereo.cas.authentication.MultifactorAuthenticationProvider;
import org.apereo.cas.authentication.MultifactorAuthenticationUtils;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.features.CasFeatureModule;
import org.apereo.cas.configuration.model.support.oidc.OidcVerifiableCredentialConfigurationProperties;
import org.apereo.cas.configuration.model.support.oidc.federation.OidcFederationRole;
import org.apereo.cas.oidc.OidcConstants;
import org.apereo.cas.oidc.issuer.OidcIssuerService;
import org.apereo.cas.support.oauth.OAuth20ClientAuthenticationMethods;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jose4j.jwe.KeyManagementAlgorithmIdentifiers;
import org.jose4j.jws.AlgorithmIdentifiers;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * This is {@link OidcServerDiscoverySettingsFactory}.
 *
 * @author Misagh Moayyed
 * @since 5.1.0
 */
@RequiredArgsConstructor
public class OidcServerDiscoverySettingsFactory implements FactoryBean<OidcServerDiscoverySettings> {
    /**
     * The scope an access token needs to use the CAS MCP server.
     */
    public static final String MCP_READ_SCOPE = "mcp:read";

    /**
     * The scope an access token needs to use the tools of the CAS MCP server that change CAS.
     */
    public static final String MCP_WRITE_SCOPE = "mcp:write";

    private static final String CLIENT_REGISTRATION_TYPE_AUTOMATIC = "automatic";

    private static final String MCP_OAUTH_FEATURE = "mcp-oauth";

    private static final String MCP_WRITE_FEATURE = "mcp-write";

    protected final CasConfigurationProperties casProperties;

    protected final OidcIssuerService issuerService;

    protected final ConfigurableApplicationContext applicationContext;

    @Override
    public OidcServerDiscoverySettings getObject() {
        return populateDiscovery(createDiscovery());
    }

    /**
     * Whether CAS is an OpenID provider of an OpenID Federation, the only case in which relying parties register
     * automatically (OpenID Federation 1.0, section 12.1) and {@code client_registration_types_supported} is published.
     *
     * @return true when the federation module is present and CAS plays the OpenID provider role
     */
    protected boolean isFederationOpenIdProvider() {
        return CasFeatureModule.FeatureCatalog.OpenIDConnect.isRegistered("federation")
            && casProperties.getAuthn().getOidc().getFederation().getRole() == OidcFederationRole.OPENID_PROVIDER;
    }

    protected OidcServerDiscoverySettings createDiscovery() {
        return new OidcServerDiscoverySettings(issuerService.determineIssuer(Optional.empty()));
    }

    /**
     * Populate the discovery document from CAS settings. {@code device_code} is never listed as a response type, since the
     * authorization endpoint does not answer with it: the device flow is advertised by its grant type and endpoint. The
     * algorithms of JWT authorization responses (JARM) are listed when a JWT response mode is supported, and the
     * revocation endpoint accepts the client authentication methods of the token endpoint.
     *
     * @param discovery the discovery document
     * @return the discovery document
     */
    protected OidcServerDiscoverySettings populateDiscovery(final OidcServerDiscoverySettings discovery) {
        val oidc = casProperties.getAuthn().getOidc();
        val discoveryConfig = oidc.getDiscovery();

        discovery.setClaimsSupported(new LinkedHashSet<>(discoveryConfig.getClaims()));
        discovery.setScopesSupported(new LinkedHashSet<>(resolveScopesSupported(casProperties)));
        discovery.setResponseTypesSupported(discoveryConfig.getResponseTypesSupported()
            .stream()
            .filter(responseType -> !OAuth20ResponseTypes.DEVICE_CODE.getType().equals(responseType))
            .collect(Collectors.toCollection(LinkedHashSet::new)));
        discovery.setResponseModesSupported(new LinkedHashSet<>(discoveryConfig.getResponseModesSupported()));
        if (discoveryConfig.getResponseModesSupported().stream().anyMatch(responseMode -> Strings.CI.endsWith(responseMode, ".jwt"))) {
            discovery.setAuthorizationSigningAlgValuesSupported(
                withoutUnsignedAlgorithm(discoveryConfig.getAuthorizationSigningAlgValuesSupported()));
            discovery.setAuthorizationEncryptionAlgValuesSupported(
                new LinkedHashSet<>(discoveryConfig.getAuthorizationEncryptionAlgValuesSupported()));
            discovery.setAuthorizationEncryptionEncodingValuesSupported(
                new LinkedHashSet<>(discoveryConfig.getAuthorizationEncryptionEncodingValuesSupported()));
        }
        discovery.setSubjectTypesSupported(new LinkedHashSet<>(discoveryConfig.getSubjectTypes()));
        discovery.setClaimTypesSupported(new LinkedHashSet<>(discoveryConfig.getClaimTypesSupported()));
        discovery.setIntrospectionSupportedAuthenticationMethods(
            new LinkedHashSet<>(discoveryConfig.getIntrospectionSupportedAuthenticationMethods()));
        discovery.setGrantTypesSupported(new LinkedHashSet<>(discoveryConfig.getGrantTypesSupported()));
        if (discovery.getGrantTypesSupported().contains(OAuth20GrantTypes.JWT_BEARER.getType())
            && !casProperties.getAuthn().getOauth().getTrustedIssuers().isEmpty()) {
            discovery.setAuthorizationGrantProfilesSupported(new LinkedHashSet<>(List.of(OAuth20Constants.GRANT_PROFILE_ID_JAG)));
        }
        discovery.setTokenEndpointAuthMethodsSupported(
            new LinkedHashSet<>(discoveryConfig.getTokenEndpointAuthMethodsSupported()));
        discovery.setTokenEndpointAuthSigningAlgValuesSupported(
            new LinkedHashSet<>(discoveryConfig.getTokenEndpointAuthSigningAlgValuesSupported()));
        val clientAttestation = oidc.getClientAttestation();
        if (!clientAttestation.getTrustAnchors().isEmpty()) {
            discovery.getTokenEndpointAuthMethodsSupported().add(OAuth20ClientAuthenticationMethods.ATTEST_JWT_CLIENT_AUTH.getType());
            discovery.getTokenEndpointAuthMethodsSupported().add(OAuth20ClientAuthenticationMethods.ATTEST_JWT_CLIENT_AUTH_DPOP.getType());
            discovery.setClientAttestationSigningAlgValuesSupported(new LinkedHashSet<>(clientAttestation.getSigningAlgValuesSupported()));
            discovery.setClientAttestationPopSigningAlgValuesSupported(new LinkedHashSet<>(clientAttestation.getSigningAlgValuesSupported()));
            if (clientAttestation.getChallenge().isEnabled()) {
                discovery.setChallengeEndpoint(Strings.CI.appendIfMissing(discovery.getIssuer(), "/")
                    .concat(OidcConstants.CLIENT_ATTESTATION_CHALLENGE_URL));
            }
        }
        if (oidc.getVc().getIssuer().getStatusList().isEnabled()) {
            discovery.setStatusListAggregationEndpoint(Strings.CI.appendIfMissing(discovery.getIssuer(), "/")
                .concat(OidcConstants.VC_STATUS_LIST_AGGREGATION_URL));
        }
        discovery.setRevocationEndpointAuthMethodsSupported(new LinkedHashSet<>(discovery.getTokenEndpointAuthMethodsSupported()));
        discovery.setRevocationEndpointAuthSigningAlgValuesSupported(new LinkedHashSet<>(discovery.getTokenEndpointAuthSigningAlgValuesSupported()));
        discovery.setClaimsParameterSupported(discoveryConfig.isClaimsParameterSupported());
        discovery.setPromptValuesSupported(new LinkedHashSet<>(discoveryConfig.getPromptValuesSupported()));

        discovery.setIdTokenSigningAlgValuesSupported(withoutUnsignedAlgorithm(discoveryConfig.getIdTokenSigningAlgValuesSupported()));
        discovery.setIdTokenEncryptionAlgValuesSupported(
            new LinkedHashSet<>(discoveryConfig.getIdTokenEncryptionAlgValuesSupported()));
        discovery.setIdTokenEncryptionEncodingValuesSupported(
            new LinkedHashSet<>(discoveryConfig.getIdTokenEncryptionEncodingValuesSupported()));

        discovery.setIntrospectionSignedResponseAlgValuesSupported(
            withoutUnsignedAlgorithm(discoveryConfig.getIntrospectionSignedResponseAlgValuesSupported()));
        discovery.setIntrospectionEncryptedResponseAlgValuesSupported(
            new LinkedHashSet<>(discoveryConfig.getIntrospectionEncryptedResponseAlgValuesSupported()));
        discovery.setIntrospectionEncryptedResponseEncodingValuesSupported(
            new LinkedHashSet<>(discoveryConfig.getIntrospectionEncryptedResponseEncodingValuesSupported()));

        discovery.setBackchannelLogoutSupported(oidc.getLogout().isBackchannelLogoutSupported());
        discovery.setFrontchannelLogoutSupported(oidc.getLogout().isFrontchannelLogoutSupported());

        discovery.setDPopSigningAlgValuesSupported(
            new LinkedHashSet<>(discoveryConfig.getDpopSigningAlgValuesSupported()));

        discovery.setUserInfoSigningAlgValuesSupported(withoutUnsignedAlgorithm(discoveryConfig.getUserInfoSigningAlgValuesSupported()));
        discovery.setUserInfoEncryptionAlgValuesSupported(
            new LinkedHashSet<>(discoveryConfig.getUserInfoEncryptionAlgValuesSupported()));
        discovery.setUserInfoEncryptionEncodingValuesSupported(
            new LinkedHashSet<>(discoveryConfig.getUserInfoEncryptionEncodingValuesSupported()));
        discovery.setCodeChallengeMethodsSupported(
            new LinkedHashSet<>(discoveryConfig.getCodeChallengeMethodsSupported()));

        discovery.setRequirePushedAuthorizationRequests(discoveryConfig.isRequirePushedAuthorizationRequests());
        discovery.setNativeSsoSupported(discoveryConfig.isNativeSsoSupported());
        discovery.setRequestParameterSupported(discoveryConfig.isRequestParameterSupported());
        discovery.setRequestUriParameterSupported(discoveryConfig.isRequestUriParameterSupported());
        discovery.setRequestObjectSigningAlgValuesSupported(withoutUnsignedAlgorithm(discoveryConfig.getRequestObjectSigningAlgValuesSupported()));
        discovery.setRequestObjectEncryptionAlgValuesSupported(discoveryConfig.getRequestObjectEncryptionAlgValuesSupported()
            .stream()
            .filter(algorithm -> !KeyManagementAlgorithmIdentifiers.RSA1_5.equals(algorithm))
            .collect(Collectors.toCollection(LinkedHashSet::new)));
        discovery.setRequestObjectEncryptionEncodingValuesSupported(
            new LinkedHashSet<>(discoveryConfig.getRequestObjectEncryptionEncodingValuesSupported()));

        discovery.setAuthorizationResponseIssuerParameterSupported(discoveryConfig.isAuthorizationResponseIssuerParameterSupported());
        discovery.setClientIdMetadataDocumentSupported(oidc.getRegistration().getClientIdMetadataDocument().isEnabled());
        if (isFederationOpenIdProvider()) {
            discovery.setClientRegistrationTypesSupported(new LinkedHashSet<>(Set.of(CLIENT_REGISTRATION_TYPE_AUTOMATIC)));
        }
        discovery.setTlsClientCertificateBoundAccessTokens(discoveryConfig.isTlsClientCertificateBoundAccessTokens());

        discovery.setAcrValuesSupported(new LinkedHashSet<>(discoveryConfig.getAcrValuesSupported()));
        if (discoveryConfig.getAcrValuesSupported().isEmpty()) {
            val providers = MultifactorAuthenticationUtils.getAvailableMultifactorAuthenticationProviders(applicationContext)
                .values()
                .stream()
                .map(MultifactorAuthenticationProvider::getId)
                .collect(Collectors.toSet());
            discovery.setAcrValuesSupported(providers);
        }

        discovery.setVerifiedClaimsSupported(discoveryConfig.isVerifiedClaimsSupported());
        discovery.setTrustFrameworksSupported(discoveryConfig.getTrustFrameworksSupported());
        discovery.setEvidenceSupported(discoveryConfig.getEvidenceSupported());
        discovery.setDocumentsSupported(discoveryConfig.getDocumentsSupported());
        discovery.setDocumentsValidationMethodsSupported(discoveryConfig.getDocumentsValidationMethodsSupported());
        discovery.setDocumentsVerificationMethodsSupported(discoveryConfig.getDocumentsVerificationMethodsSupported());
        discovery.setElectronicRecordsSupported(discoveryConfig.getElectronicRecordsSupported());
        discovery.setClaimsInVerifiedClaimsSupported(discoveryConfig.getClaimsInVerifiedClaimsSupported());
        
        discovery.setBackchannelUserCodeParameterSupported(discoveryConfig.isBackchannelUserCodeParameterSupported());
        discovery.setBackchannelTokenDeliveryModesSupported(new LinkedHashSet<>(discoveryConfig.getBackchannelTokenDeliveryModesSupported()));
        discovery.setBackchannelAuthenticationRequestSigningAlgValuesSupported(
            withoutUnsignedAlgorithm(discoveryConfig.getBackchannelAuthenticationRequestSigningAlgValuesSupported()));

        return discovery;
    }

    /**
     * Signing algorithms without {@code none}: unsigned JWTs are neither issued nor accepted, so {@code none} is never
     * advertised, even when configured.
     *
     * @param algorithms the configured signing algorithms
     * @return the signing algorithms without none
     */
    private static Set<String> withoutUnsignedAlgorithm(final Collection<String> algorithms) {
        return algorithms
            .stream()
            .filter(algorithm -> !Strings.CI.equals(AlgorithmIdentifiers.NONE, algorithm))
            .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Scopes CAS supports: the configured discovery scopes, plus the {@code scope} of every verifiable credential
     * configuration, plus the scopes of the CAS MCP server when MCP clients may present access tokens to it. OpenID4VCI
     * 1.0 section 5.1.2 lets a wallet request a credential by that scope instead of authorization details, and MCP clients
     * ask for the scope the MCP server names in its protected resource metadata, so these scopes are advertised and kept
     * when an authorization request carries them, rather than having to be repeated among the discovery scopes:
     * {@code mcp:read} when MCP access tokens are turned on, and {@code mcp:write} as well when the MCP tools that change
     * CAS are turned on.
     *
     * @param casProperties the CAS properties
     * @return the supported scopes
     */
    public static List<String> resolveScopesSupported(final CasConfigurationProperties casProperties) {
        return Stream.of(casProperties.getAuthn().getOidc().getDiscovery().getScopes().stream(),
                resolveCredentialScopes(casProperties), resolveMcpScopes())
            .flatMap(Function.identity())
            .distinct()
            .toList();
    }

    /**
     * Supported scopes that a client registering itself gets only when it asks for them: the scopes of verifiable
     * credential configurations that are not among the discovery scopes, which a wallet asks for by name, and
     * {@code mcp:write}, which lets a token use the MCP tools that change CAS and so follows least privilege.
     *
     * @param casProperties the CAS properties
     * @return the scopes given only on request
     */
    public static Set<String> resolveRequestedOnlyScopes(final CasConfigurationProperties casProperties) {
        val discoveryScopes = casProperties.getAuthn().getOidc().getDiscovery().getScopes();
        return Stream.concat(resolveCredentialScopes(casProperties).filter(Predicate.not(discoveryScopes::contains)), Stream.of(MCP_WRITE_SCOPE))
            .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static Stream<String> resolveCredentialScopes(final CasConfigurationProperties casProperties) {
        return casProperties.getAuthn().getOidc().getVc().getIssuer().getCredentialConfigurations()
            .values()
            .stream()
            .map(OidcVerifiableCredentialConfigurationProperties::getScope)
            .filter(StringUtils::isNotBlank);
    }

    private static Stream<String> resolveMcpScopes() {
        if (!CasFeatureModule.FeatureCatalog.AI.isRegistered(MCP_OAUTH_FEATURE)) {
            return Stream.empty();
        }
        return CasFeatureModule.FeatureCatalog.AI.isRegistered(MCP_WRITE_FEATURE)
            ? Stream.of(MCP_READ_SCOPE, MCP_WRITE_SCOPE)
            : Stream.of(MCP_READ_SCOPE);
    }

    @Override
    public Class<?> getObjectType() {
        return OidcServerDiscoverySettings.class;
    }

    @Override
    public boolean isSingleton() {
        return true;
    }
}
