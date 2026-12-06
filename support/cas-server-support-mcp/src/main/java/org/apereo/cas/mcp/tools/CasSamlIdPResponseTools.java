package org.apereo.cas.mcp.tools;

import module java.base;
import org.apereo.cas.mcp.CasMcpEvaluationContextFactory;
import org.apereo.cas.services.RegisteredServiceAttributeReleasePolicyContext;
import org.apereo.cas.services.RegisteredServiceUsernameProviderContext;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.support.saml.SamlProtocolConstants;
import org.apereo.cas.support.saml.services.SamlRegisteredService;
import org.apereo.cas.support.saml.services.idp.metadata.SamlRegisteredServiceMetadataAdaptor;
import org.apereo.cas.support.saml.services.idp.metadata.cache.SamlRegisteredServiceCachingMetadataResolver;
import org.apereo.cas.support.saml.web.idp.profile.builders.AuthenticatedAssertionContext;
import org.apereo.cas.support.saml.web.idp.profile.builders.SamlProfileBuilderContext;
import org.apereo.cas.support.saml.web.idp.profile.builders.SamlProfileObjectBuilder;
import org.apereo.cas.util.function.FunctionUtils;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Builder;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.opensaml.core.xml.XMLObject;
import org.opensaml.core.xml.schema.XSAny;
import org.opensaml.core.xml.schema.XSInteger;
import org.opensaml.core.xml.schema.XSString;
import org.opensaml.core.xml.schema.XSURI;
import org.opensaml.messaging.context.MessageContext;
import org.opensaml.messaging.context.ScratchContext;
import org.opensaml.saml.common.SAMLObject;
import org.opensaml.saml.common.xml.SAMLConstants;
import org.opensaml.saml.saml2.core.Assertion;
import org.opensaml.saml.saml2.core.Attribute;
import org.opensaml.saml.saml2.core.AttributeStatement;
import org.opensaml.saml.saml2.core.Audience;
import org.opensaml.saml.saml2.core.AudienceRestriction;
import org.opensaml.saml.saml2.core.AuthnRequest;
import org.opensaml.saml.saml2.core.Response;
import org.opensaml.saml.saml2.core.SubjectConfirmation;
import org.opensaml.saml.saml2.core.impl.AuthnRequestBuilder;
import org.opensaml.saml.saml2.core.impl.IssuerBuilder;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.access.prepost.PreAuthorize;

/**
 * This is {@link CasSamlIdPResponseTools}, available when the SAML2 identity provider is included in the build. It builds
 * the SAML2 response a service provider would receive for a person, through the identity provider's own response builder
 * as the {@code samlPostProfileResponse} actuator endpoint does, and summarizes it. Encryption is turned off for the
 * preview only, so the assertion can be read; whether the service provider would receive it encrypted is reported.
 * Attribute values are returned, as previewAttributeRelease returns them.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@RequiredArgsConstructor
public class CasSamlIdPResponseTools {
    private final ServicesManager servicesManager;

    private final ObjectProvider<SamlRegisteredServiceCachingMetadataResolver> metadataResolver;

    private final ObjectProvider<SamlProfileObjectBuilder<? extends SAMLObject>> responseBuilder;

    private final ObjectProvider<CasMcpEvaluationContextFactory> evaluationContextFactory;

    private final ConfigurableApplicationContext applicationContext;

    /**
     * Preview the SAML2 response of a service provider for a person.
     *
     * @param username the username
     * @param entityId the entity id of the service provider
     * @return the summary of the response
     */
    @McpTool(description = "Build the SAML2 response a service provider would receive for a person after login and summarize "
        + "it: the NameID and its format, the attributes with their names, friendly names, name formats and values, the "
        + "audience, the assertion consumer service URL, the validity window, the authentication context class, whether the "
        + "response and the assertion are signed and whether the assertion would be encrypted. No XML is returned. The person "
        + "does not log in; their attributes are resolved as at login.",
        title = "Preview SAML2 Response",
        generateOutputSchema = true,
        annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
            idempotentHint = true, openWorldHint = true))
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public SamlResponsePreview previewSamlResponse(
        @McpToolParam(description = "The username of the person")
        final String username,
        @McpToolParam(description = "The entity id of the SAML2 service provider")
        final String entityId) {
        val result = SamlResponsePreview.builder().entityId(entityId).username(username);
        val resolver = metadataResolver.getIfAvailable();
        val builder = responseBuilder.getIfAvailable();
        val contextFactory = evaluationContextFactory.getIfAvailable();
        if (resolver == null || builder == null || contextFactory == null) {
            return result.reason("The SAML2 identity provider is not configured").build();
        }
        val registeredService = servicesManager.getAllServicesOfType(SamlRegisteredService.class)
            .stream()
            .filter(Objects::nonNull)
            .map(SamlRegisteredService.class::cast)
            .sorted()
            .filter(service -> service.matches(entityId))
            .findFirst()
            .orElse(null);
        if (registeredService == null) {
            return result.reason("No SAML2 service provider registration matches " + entityId).build();
        }
        result.registeredServiceId(registeredService.getId())
            .encryptAssertions(registeredService.isEncryptAssertions())
            .encryptAttributes(registeredService.isEncryptAttributes());
        try {
            val previewService = new SamlRegisteredService();
            BeanUtils.copyProperties(registeredService, previewService);
            previewService.setEncryptAssertions(false);
            previewService.setEncryptAttributes(false);
            val adaptor = SamlRegisteredServiceMetadataAdaptor.get(resolver, previewService, entityId);
            if (adaptor.isEmpty()) {
                return result.reason("The metadata of the service provider could not be resolved from "
                    + registeredService.getMetadataLocation()).build();
            }
            val exchange = contextFactory.currentHttpExchange();
            val context = SamlProfileBuilderContext.builder()
                .samlRequest(newAuthnRequest(entityId))
                .httpRequest(exchange.request())
                .httpResponse(exchange.response())
                .authenticatedAssertion(Optional.of(buildAssertion(contextFactory, username, entityId, registeredService)))
                .registeredService(previewService)
                .adaptor(adaptor.get())
                .binding(SAMLConstants.SAML2_POST_BINDING_URI)
                .messageContext(newMessageContext())
                .build();
            val built = builder.build(context);
            if (built instanceof final Response response) {
                return describe(response, result).build();
            }
            return result.reason("The identity provider did not build a SAML2 response").build();
        } catch (final Throwable e) {
            return result.reason(Objects.requireNonNullElseGet(e.getMessage(), () -> e.getClass().getSimpleName())).build();
        }
    }

    private AuthenticatedAssertionContext buildAssertion(final CasMcpEvaluationContextFactory contextFactory, final String username,
                                                         final String entityId, final SamlRegisteredService registeredService) {
        val evaluation = contextFactory.build(username, entityId);
        val releaseContext = RegisteredServiceAttributeReleasePolicyContext.builder()
            .registeredService(registeredService)
            .service(evaluation.service())
            .principal(evaluation.principal())
            .applicationContext(applicationContext)
            .build();
        val attributes = FunctionUtils.doUnchecked(() -> registeredService.getAttributeReleasePolicy().getAttributes(releaseContext));
        val usernameContext = RegisteredServiceUsernameProviderContext.builder()
            .registeredService(registeredService)
            .service(evaluation.service())
            .principal(evaluation.principal())
            .releasingAttributes(attributes)
            .applicationContext(applicationContext)
            .build();
        val releasedUsername = FunctionUtils.doUnchecked(() -> registeredService.getUsernameAttributeProvider().resolveUsername(usernameContext));
        return AuthenticatedAssertionContext.builder()
            .name(Objects.requireNonNullElseGet(releasedUsername, () -> evaluation.principal().getId()))
            .attributes(new LinkedHashMap<String, Object>(attributes))
            .build();
    }

    private static AuthnRequest newAuthnRequest(final String entityId) {
        val issuer = new IssuerBuilder().buildObject();
        issuer.setValue(entityId);
        val authnRequest = new AuthnRequestBuilder().buildObject();
        authnRequest.setIssuer(issuer);
        return authnRequest;
    }

    private static MessageContext newMessageContext() {
        val messageContext = new MessageContext();
        val scratch = Objects.requireNonNull(messageContext.ensureSubcontext(ScratchContext.class));
        scratch.getMap().put(SamlProtocolConstants.PARAMETER_ENCODE_RESPONSE, Boolean.FALSE);
        return messageContext;
    }

    /**
     * Summarize a SAML2 response.
     *
     * @param response the response
     * @param result   the preview so far
     * @return the preview with the summary of the response
     */
    static SamlResponsePreview.SamlResponsePreviewBuilder describe(final Response response,
                                                                   final SamlResponsePreview.SamlResponsePreviewBuilder result) {
        result.destination(response.getDestination())
            .issuer(response.getIssuer() != null ? response.getIssuer().getValue() : null)
            .status(response.getStatus() != null && response.getStatus().getStatusCode() != null
                ? response.getStatus().getStatusCode().getValue() : null)
            .responseSigned(response.isSigned());
        val assertion = response.getAssertions().stream().findFirst().orElse(null);
        if (assertion == null) {
            return result.reason("The response carries no assertion");
        }
        result.assertionSigned(assertion.isSigned());
        describeSubject(assertion, result);
        val conditions = assertion.getConditions();
        if (conditions != null) {
            result.notBefore(Objects.toString(conditions.getNotBefore(), null))
                .notOnOrAfter(Objects.toString(conditions.getNotOnOrAfter(), null))
                .audiences(conditions.getAudienceRestrictions()
                    .stream()
                    .map(AudienceRestriction::getAudiences)
                    .flatMap(List::stream)
                    .map(Audience::getURI)
                    .filter(Objects::nonNull)
                    .toList());
        }
        assertion.getAuthnStatements()
            .stream()
            .findFirst()
            .map(statement -> statement.getAuthnContext() != null ? statement.getAuthnContext().getAuthnContextClassRef() : null)
            .map(classRef -> classRef != null ? classRef.getURI() : null)
            .ifPresent(result::authnContextClass);
        return result.attributes(assertion.getAttributeStatements()
            .stream()
            .map(AttributeStatement::getAttributes)
            .flatMap(List::stream)
            .map(CasSamlIdPResponseTools::describeAttribute)
            .toList());
    }

    private static void describeSubject(final Assertion assertion, final SamlResponsePreview.SamlResponsePreviewBuilder result) {
        val subject = assertion.getSubject();
        if (subject == null) {
            return;
        }
        val nameId = subject.getNameID();
        if (nameId != null) {
            result.nameId(nameId.getValue()).nameIdFormat(nameId.getFormat());
        } else if (subject.getEncryptedID() != null) {
            result.nameIdFormat("ENCRYPTED");
        }
        subject.getSubjectConfirmations()
            .stream()
            .map(SubjectConfirmation::getSubjectConfirmationData)
            .filter(Objects::nonNull)
            .findFirst()
            .ifPresent(data -> result.recipient(data.getRecipient()));
    }

    private static SamlAttribute describeAttribute(final Attribute attribute) {
        return new SamlAttribute(attribute.getName(), attribute.getFriendlyName(), attribute.getNameFormat(),
            attribute.getAttributeValues().stream().map(CasSamlIdPResponseTools::describeValue).toList());
    }

    private static String describeValue(final XMLObject value) {
        return switch (value) {
            case final XSString string -> Objects.toString(string.getValue(), StringUtils.EMPTY);
            case final XSURI uri -> Objects.toString(uri.getURI(), StringUtils.EMPTY);
            case final XSInteger integer -> Objects.toString(integer.getValue(), StringUtils.EMPTY);
            case final XSAny any -> Objects.toString(any.getTextContent(), StringUtils.EMPTY);
            default -> value.getDOM() != null ? value.getDOM().getTextContent() : value.getClass().getSimpleName();
        };
    }

    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SamlResponsePreview(String entityId, String username, @Nullable Long registeredServiceId,
                                      @Nullable String destination, @Nullable String issuer, @Nullable String status,
                                      @Nullable Boolean responseSigned, @Nullable Boolean assertionSigned,
                                      @Nullable Boolean encryptAssertions, @Nullable Boolean encryptAttributes,
                                      @Nullable String nameId, @Nullable String nameIdFormat, @Nullable String recipient,
                                      @Nullable List<String> audiences, @Nullable String notBefore, @Nullable String notOnOrAfter,
                                      @Nullable String authnContextClass, @Nullable List<SamlAttribute> attributes,
                                      @Nullable String reason) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SamlAttribute(@Nullable String name, @Nullable String friendlyName, @Nullable String nameFormat, List<String> values) {
    }
}
