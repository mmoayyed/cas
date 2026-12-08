package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.audit.AuditableExecution;
import org.apereo.cas.authentication.principal.PrincipalFactoryUtils;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.model.support.oidc.OidcProperties;
import org.apereo.cas.oidc.claims.OidcAttributeToScopeClaimMapper;
import org.apereo.cas.oidc.claims.OidcDefaultAttributeToScopeClaimMapper;
import org.apereo.cas.oidc.discovery.OidcServerDiscoverySettings;
import org.apereo.cas.oidc.issuer.OidcIssuerService;
import org.apereo.cas.oidc.jwks.generator.OidcJsonWebKeystoreGeneratorService;
import org.apereo.cas.oidc.jwks.rotation.OidcJsonWebKeystoreRotationService;
import org.apereo.cas.oidc.profile.OidcProfileScopeToAttributesFilter;
import org.apereo.cas.oidc.scopes.DefaultOidcAttributeReleasePolicyFactory;
import org.apereo.cas.oidc.scopes.OidcAttributeReleasePolicyFactory;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.support.oauth.profile.OAuth20ProfileScopeToAttributesFilter;
import org.apereo.cas.support.oauth.validator.DefaultOAuth20DPoPNonceService;
import org.apereo.cas.support.oauth.validator.DefaultOAuth20ProofOfPossessionValidator;
import org.apereo.cas.support.oauth.validator.OAuth20ProofOfPossessionValidator;
import org.apereo.cas.support.saml.idp.metadata.locator.SamlIdPMetadataLocator;
import org.apereo.cas.support.saml.services.SamlRegisteredService;
import org.apereo.cas.support.saml.services.idp.metadata.cache.CachedMetadataResolverResult;
import org.apereo.cas.support.saml.services.idp.metadata.cache.SamlRegisteredServiceCachingMetadataResolver;
import org.apereo.cas.support.saml.web.idp.profile.builders.SamlProfileBuilderContext;
import org.apereo.cas.support.saml.web.idp.profile.builders.SamlProfileObjectBuilder;
import org.apereo.cas.ticket.TicketFactory;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.web.CasSessionStore;
import lombok.val;
import net.shibboleth.shared.resolver.CriteriaSet;
import org.apache.commons.io.IOUtils;
import org.jose4j.jwk.JsonWebKeySet;
import org.opensaml.core.criterion.EntityIdCriterion;
import org.opensaml.core.xml.schema.XSString;
import org.opensaml.core.xml.schema.impl.XSStringBuilder;
import org.opensaml.saml.common.xml.SAMLConstants;
import org.opensaml.saml.metadata.resolver.MetadataResolver;
import org.opensaml.saml.saml2.core.Attribute;
import org.opensaml.saml.saml2.core.AttributeValue;
import org.opensaml.saml.saml2.core.AuthnContext;
import org.opensaml.saml.saml2.core.NameIDType;
import org.opensaml.saml.saml2.core.Response;
import org.opensaml.saml.saml2.core.StatusCode;
import org.opensaml.saml.saml2.core.impl.AssertionBuilder;
import org.opensaml.saml.saml2.core.impl.AttributeBuilder;
import org.opensaml.saml.saml2.core.impl.AttributeStatementBuilder;
import org.opensaml.saml.saml2.core.impl.AudienceBuilder;
import org.opensaml.saml.saml2.core.impl.AudienceRestrictionBuilder;
import org.opensaml.saml.saml2.core.impl.AuthnContextBuilder;
import org.opensaml.saml.saml2.core.impl.AuthnContextClassRefBuilder;
import org.opensaml.saml.saml2.core.impl.AuthnStatementBuilder;
import org.opensaml.saml.saml2.core.impl.ConditionsBuilder;
import org.opensaml.saml.saml2.core.impl.IssuerBuilder;
import org.opensaml.saml.saml2.core.impl.NameIDBuilder;
import org.opensaml.saml.saml2.core.impl.ResponseBuilder;
import org.opensaml.saml.saml2.core.impl.StatusBuilder;
import org.opensaml.saml.saml2.core.impl.StatusCodeBuilder;
import org.opensaml.saml.saml2.core.impl.SubjectBuilder;
import org.opensaml.saml.saml2.core.impl.SubjectConfirmationBuilder;
import org.opensaml.saml.saml2.core.impl.SubjectConfirmationDataBuilder;
import org.opensaml.saml.saml2.metadata.AssertionConsumerService;
import org.opensaml.saml.saml2.metadata.EntityDescriptor;
import org.opensaml.saml.saml2.metadata.KeyDescriptor;
import org.opensaml.saml.saml2.metadata.NameIDFormat;
import org.opensaml.saml.saml2.metadata.SPSSODescriptor;
import org.opensaml.saml.saml2.metadata.SingleLogoutService;
import org.opensaml.security.credential.UsageType;
import org.opensaml.xmlsec.signature.KeyInfo;
import org.opensaml.xmlsec.signature.X509Data;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import static org.mockito.Mockito.*;

/**
 * This is {@link McpFederationTestConfiguration}. The SAML2 metadata resolver is a stub: services whose metadata
 * location contains {@code broken} fail to resolve, those containing {@code expired} resolve expired metadata, and
 * every other entity resolves to a service provider with one POST assertion consumer service and a signing certificate.
 * The SAML2 response builder builds an unsigned response from the assertion it is given, and the identity provider
 * metadata is a fixed document.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@TestConfiguration(value = "McpFederationTestConfiguration", proxyBeanMethods = false)
public class McpFederationTestConfiguration {
    public static final String OIDC_ISSUER = "https://sso.example.org/cas/oidc";

    public static final String IDP_ENTITY_ID = "https://sso.example.org/idp";

    @Bean(name = SamlRegisteredServiceCachingMetadataResolver.BEAN_NAME)
    public SamlRegisteredServiceCachingMetadataResolver defaultSamlRegisteredServiceCachingMetadataResolver() throws Exception {
        val resolver = mock(SamlRegisteredServiceCachingMetadataResolver.class);
        when(resolver.resolve(any(), any())).thenAnswer(invocation -> {
            val service = invocation.getArgument(0, SamlRegisteredService.class);
            val criteria = invocation.getArgument(1, CriteriaSet.class);
            if (service.getMetadataLocation().contains("broken")) {
                throw new IOException("Unable to fetch metadata from " + service.getMetadataLocation());
            }
            val entityId = Objects.requireNonNull(criteria.get(EntityIdCriterion.class)).getEntityId();
            val metadataResolver = mock(MetadataResolver.class);
            when(metadataResolver.getId()).thenReturn("MockMetadataResolver");
            return CachedMetadataResolverResult.builder()
                .metadataResolver(metadataResolver)
                .entityDescriptor(buildEntityDescriptor(entityId, service.getMetadataLocation().contains("expired")))
                .build();
        });
        return resolver;
    }

    @Bean(name = "oidcJsonWebKeystoreGeneratorService")
    public OidcJsonWebKeystoreGeneratorService oidcJsonWebKeystoreGeneratorService() {
        val keystore = OidcJsonWebKeystoreGeneratorService.generateJsonWebKeySet(new OidcProperties());
        return new OidcJsonWebKeystoreGeneratorService() {
            @Override
            public Resource generate() {
                return OidcJsonWebKeystoreGeneratorService.toResource(keystore);
            }

            @Override
            public JsonWebKeySet store(final JsonWebKeySet jsonWebKeySet) {
                return jsonWebKeySet;
            }

            @Override
            public Optional<Resource> find() {
                return Optional.of(generate());
            }
        };
    }

    @Bean(name = "oidcJsonWebKeystoreRotationService")
    public OidcJsonWebKeystoreRotationService oidcJsonWebKeystoreRotationService() {
        val keystore = OidcJsonWebKeystoreGeneratorService.generateJsonWebKeySet(new OidcProperties());
        val rotationService = mock(OidcJsonWebKeystoreRotationService.class);
        when(rotationService.rotate()).thenReturn(keystore);
        when(rotationService.revoke()).thenReturn(keystore);
        return rotationService;
    }

    @Bean(name = OidcAttributeReleasePolicyFactory.BEAN_NAME)
    public OidcAttributeReleasePolicyFactory oidcAttributeReleasePolicyFactory(final CasConfigurationProperties casProperties) {
        return new DefaultOidcAttributeReleasePolicyFactory(casProperties);
    }

    @Bean(name = OidcAttributeToScopeClaimMapper.DEFAULT_BEAN_NAME)
    public OidcAttributeToScopeClaimMapper oidcAttributeToScopeClaimMapper(final CasConfigurationProperties casProperties) {
        return new OidcDefaultAttributeToScopeClaimMapper(casProperties.getAuthn().getOidc().getCore().getClaimsMap());
    }

    @Bean(name = OAuth20ProfileScopeToAttributesFilter.BEAN_NAME)
    public OAuth20ProfileScopeToAttributesFilter profileScopeToAttributesFilter(
        final CasConfigurationProperties casProperties,
        @Qualifier(OidcAttributeReleasePolicyFactory.BEAN_NAME)
        final OidcAttributeReleasePolicyFactory oidcAttributeReleasePolicyFactory,
        final ConfigurableApplicationContext applicationContext) {
        return new OidcProfileScopeToAttributesFilter(PrincipalFactoryUtils.newPrincipalFactory(), casProperties,
            oidcAttributeReleasePolicyFactory, applicationContext);
    }

    @Bean(name = OidcServerDiscoverySettings.BEAN_NAME_FACTORY)
    public OidcServerDiscoverySettings oidcServerDiscoverySettings() {
        val settings = new OidcServerDiscoverySettings(OIDC_ISSUER);
        settings.setScopesSupported(new LinkedHashSet<>(List.of("openid", "profile")));
        return settings;
    }

    @Bean(name = SamlIdPMetadataLocator.BEAN_NAME)
    public SamlIdPMetadataLocator samlIdPMetadataLocator() throws Throwable {
        val locator = mock(SamlIdPMetadataLocator.class);
        val metadata = "<EntityDescriptor xmlns=\"urn:oasis:names:tc:SAML:2.0:metadata\" entityID=\"" + IDP_ENTITY_ID + "\"/>";
        when(locator.resolveMetadata(any())).thenReturn(new ByteArrayResource(metadata.getBytes(StandardCharsets.UTF_8)));
        return locator;
    }

    @Bean(name = "samlProfileSamlResponseBuilder")
    @SuppressWarnings("unchecked")
    public SamlProfileObjectBuilder<Response> samlProfileSamlResponseBuilder() throws Exception {
        val builder = (SamlProfileObjectBuilder<Response>) mock(SamlProfileObjectBuilder.class);
        when(builder.build(any())).thenAnswer(invocation -> buildSamlResponse(invocation.getArgument(0, SamlProfileBuilderContext.class)));
        return builder;
    }

    @Bean(name = OidcIssuerService.BEAN_NAME)
    public OidcIssuerService oidcIssuerService() {
        return OidcIssuerService.echoing(OIDC_ISSUER);
    }

    @Bean(name = "oauthProofOfPossessionValidator")
    public OAuth20ProofOfPossessionValidator oauthProofOfPossessionValidator(
        final CasConfigurationProperties casProperties,
        @Qualifier(TicketRegistry.BEAN_NAME)
        final TicketRegistry ticketRegistry,
        @Qualifier(TicketFactory.BEAN_NAME)
        final TicketFactory ticketFactory,
        @Qualifier(ServicesManager.BEAN_NAME)
        final ServicesManager servicesManager,
        @Qualifier(AuditableExecution.AUDITABLE_EXECUTION_REGISTERED_SERVICE_ACCESS)
        final AuditableExecution registeredServiceAccessStrategyEnforcer) {
        return new DefaultOAuth20ProofOfPossessionValidator(mock(CasSessionStore.class), servicesManager, ticketRegistry,
            ticketFactory, registeredServiceAccessStrategyEnforcer, casProperties,
            new DefaultOAuth20DPoPNonceService(ticketRegistry, ticketFactory, casProperties));
    }

    private static Response buildSamlResponse(final SamlProfileBuilderContext context) {
        val entityId = context.getAdaptor().getEntityId();
        val assertionContext = context.getAuthenticatedAssertion().orElseThrow();
        val nameId = new NameIDBuilder().buildObject();
        nameId.setValue(assertionContext.getName());
        nameId.setFormat(NameIDType.UNSPECIFIED);
        val confirmationData = new SubjectConfirmationDataBuilder().buildObject();
        confirmationData.setRecipient(entityId + "/acs");
        val confirmation = new SubjectConfirmationBuilder().buildObject();
        confirmation.setSubjectConfirmationData(confirmationData);
        val subject = new SubjectBuilder().buildObject();
        subject.setNameID(nameId);
        subject.getSubjectConfirmations().add(confirmation);

        val audience = new AudienceBuilder().buildObject();
        audience.setURI(entityId);
        val restriction = new AudienceRestrictionBuilder().buildObject();
        restriction.getAudiences().add(audience);
        val now = Instant.now(Clock.systemUTC());
        val conditions = new ConditionsBuilder().buildObject();
        conditions.setNotBefore(now);
        conditions.setNotOnOrAfter(now.plusSeconds(300));
        conditions.getAudienceRestrictions().add(restriction);

        val classRef = new AuthnContextClassRefBuilder().buildObject();
        classRef.setURI(AuthnContext.PPT_AUTHN_CTX);
        val authnContext = new AuthnContextBuilder().buildObject();
        authnContext.setAuthnContextClassRef(classRef);
        val authnStatement = new AuthnStatementBuilder().buildObject();
        authnStatement.setAuthnContext(authnContext);

        val statement = new AttributeStatementBuilder().buildObject();
        assertionContext.getAttributes().forEach((name, values) -> {
            val attribute = new AttributeBuilder().buildObject();
            attribute.setName(name);
            attribute.setNameFormat(Attribute.URI_REFERENCE);
            CollectionUtils.toCollection(values).forEach(value -> {
                val attributeValue = new XSStringBuilder().buildObject(AttributeValue.DEFAULT_ELEMENT_NAME, XSString.TYPE_NAME);
                attributeValue.setValue(value.toString());
                attribute.getAttributeValues().add(attributeValue);
            });
            statement.getAttributes().add(attribute);
        });

        val assertion = new AssertionBuilder().buildObject();
        assertion.setSubject(subject);
        assertion.setConditions(conditions);
        assertion.getAuthnStatements().add(authnStatement);
        assertion.getAttributeStatements().add(statement);

        val issuer = new IssuerBuilder().buildObject();
        issuer.setValue(IDP_ENTITY_ID);
        val statusCode = new StatusCodeBuilder().buildObject();
        statusCode.setValue(StatusCode.SUCCESS);
        val status = new StatusBuilder().buildObject();
        status.setStatusCode(statusCode);
        val response = new ResponseBuilder().buildObject();
        response.setDestination(entityId + "/acs");
        response.setIssuer(issuer);
        response.setStatus(status);
        response.getAssertions().add(assertion);
        return response;
    }

    private static EntityDescriptor buildEntityDescriptor(final String entityId, final boolean expired) throws Exception {
        val acs = mock(AssertionConsumerService.class);
        when(acs.getBinding()).thenReturn(SAMLConstants.SAML2_POST_BINDING_URI);
        when(acs.getLocation()).thenReturn(entityId + "/acs");
        when(acs.getIndex()).thenReturn(0);
        when(acs.isDefault()).thenReturn(Boolean.TRUE);

        val slo = mock(SingleLogoutService.class);
        when(slo.getBinding()).thenReturn(SAMLConstants.SAML2_REDIRECT_BINDING_URI);
        when(slo.getLocation()).thenReturn(entityId + "/slo");

        val nameIdFormat = mock(NameIDFormat.class);
        when(nameIdFormat.getURI()).thenReturn("urn:oasis:names:tc:SAML:2.0:nameid-format:persistent");

        val certificate = mock(org.opensaml.xmlsec.signature.X509Certificate.class);
        try (val in = new ClassPathResource("sp-signing-certificate.b64").getInputStream()) {
            when(certificate.getValue()).thenReturn(IOUtils.toString(in, StandardCharsets.UTF_8));
        }
        val x509Data = mock(X509Data.class);
        when(x509Data.getX509Certificates()).thenReturn(List.of(certificate));
        val keyInfo = mock(KeyInfo.class);
        when(keyInfo.getX509Datas()).thenReturn(List.of(x509Data));
        val keyDescriptor = mock(KeyDescriptor.class);
        when(keyDescriptor.getUse()).thenReturn(UsageType.SIGNING);
        when(keyDescriptor.getKeyInfo()).thenReturn(keyInfo);

        val descriptor = mock(SPSSODescriptor.class);
        when(descriptor.getSupportedProtocols()).thenReturn(List.of(SAMLConstants.SAML20P_NS));
        when(descriptor.isAuthnRequestsSigned()).thenReturn(Boolean.FALSE);
        when(descriptor.getWantAssertionsSigned()).thenReturn(Boolean.TRUE);
        when(descriptor.getNameIDFormats()).thenReturn(List.of(nameIdFormat));
        when(descriptor.getAssertionConsumerServices()).thenReturn(List.of(acs));
        when(descriptor.getSingleLogoutServices()).thenReturn(List.of(slo));
        when(descriptor.getKeyDescriptors()).thenReturn(List.of(keyDescriptor));

        val entityDescriptor = mock(EntityDescriptor.class);
        when(entityDescriptor.getEntityID()).thenReturn(entityId);
        when(entityDescriptor.getSPSSODescriptor(SAMLConstants.SAML20P_NS)).thenReturn(descriptor);
        val now = Instant.now(Clock.systemUTC());
        when(entityDescriptor.getValidUntil()).thenReturn(expired ? now.minus(Duration.ofDays(1)) : now.plus(Duration.ofDays(30)));
        return entityDescriptor;
    }
}
