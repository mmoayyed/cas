package org.apereo.cas.consent;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.multitenancy.TenantExtractor;
import org.apereo.cas.util.CompressionUtils;
import org.apereo.cas.util.serialization.JacksonObjectMapperFactory;
import org.apereo.cas.web.BaseCasRestActuatorEndpoint;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jooq.lambda.Unchecked;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.endpoint.Access;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseBody;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;

/**
 * This is {@link AttributeConsentReportEndpoint}.
 *
 * @author Misagh Moayyed
 * @since 5.3.0
 */
@Slf4j
@Endpoint(id = "attributeConsent", defaultAccess = Access.NONE)
public class AttributeConsentReportEndpoint extends BaseCasRestActuatorEndpoint {
    private static final ObjectMapper MAPPER = JacksonObjectMapperFactory.builder()
        .build().toObjectMapper();

    private final ObjectProvider<ConsentEngine> consentEngine;
    

    public AttributeConsentReportEndpoint(final CasConfigurationProperties casProperties,
                                          final ConfigurableApplicationContext applicationContext,
                                          final ObjectProvider<ConsentEngine> consentEngine) {
        super(casProperties, applicationContext);
        this.consentEngine = consentEngine;
    }

    /**
     * Consent all decisions.
     *
     * @return the collection
     */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Get all consent decisions")
    public Collection<Map<String, Object>> consentDecisionsForAll(
        @RequestHeader(value = TenantExtractor.HEADER_TENANT_ID, required = false) final String tenantId) {
        val result = new HashSet<Map<String, Object>>();
        val effectiveRespository = consentEngine.getObject().toConsentRepository(tenantId);
        effectiveRespository.findConsentDecisions().forEach(decision -> {
            val map = new HashMap<String, Object>();
            map.put("decision", decision);
            map.put("attributes", consentEngine.getObject().resolveConsentableAttributesFrom(decision));
            result.add(map);
        });
        return result;
    }
    
    /**
     * Consent decisions collection.
     *
     * @param principal the principal
     * @return the collection
     */
    @GetMapping(path = "{principal}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Get consent decisions for principal",
        parameters = @Parameter(name = "principal", required = true, description = "The principal to look up"))
    public Collection<Map<String, Object>> consentDecisionsForPrincipal(@PathVariable final String principal,
        @RequestHeader(value = TenantExtractor.HEADER_TENANT_ID, required = false) final String tenantId) {
        val result = new HashSet<Map<String, Object>>();
        LOGGER.debug("Fetching consent decisions for principal [{}]", principal);
        val effectiveRespository = consentEngine.getObject().toConsentRepository(tenantId);
        val consentDecisions = effectiveRespository.findConsentDecisions(principal);
        LOGGER.debug("Resolved consent decisions for principal [{}]: [{}]", principal, consentDecisions);

        consentDecisions.forEach(decision -> {
            val map = new HashMap<String, Object>();
            map.put("decision", decision);
            map.put("attributes", consentEngine.getObject().resolveConsentableAttributesFrom(decision));
            result.add(map);
        });
        return result;
    }

    /**
     * Export.
     *
     * @return the response entity
     */
    @GetMapping(path = "/export", produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    @ResponseBody
    @Operation(summary = "Export consent decisions as a zip file")
    public ResponseEntity<Resource> export(
        @RequestHeader(value = TenantExtractor.HEADER_TENANT_ID, required = false) final String tenantId) {
        val effectiveRespository = consentEngine.getObject().toConsentRepository(tenantId);
        val accounts = effectiveRespository.findConsentDecisions();
        val resource = CompressionUtils.toZipFile(accounts.stream(),
            Unchecked.function(entry -> {
                val acct = (ConsentDecision) entry;
                val fileName = String.format("%s-%s", acct.getPrincipal(), acct.getId());
                val sourceFile = Files.createTempFile(fileName, ".json").toFile();
                MAPPER.writeValue(sourceFile, acct);
                return sourceFile;
            }), "attrconsent");
        val headers = new HttpHeaders();
        headers.setContentDisposition(ContentDisposition.attachment()
            .filename(Objects.requireNonNull(resource.getFilename())).build());
        headers.put("Filename", List.of("consent.zip"));
        return new ResponseEntity<>(resource, headers, HttpStatus.OK);
    }

    /**
     * Import one consent decision, as the export writes it. A document that is not a consent decision, or that the
     * repository does not store, is refused as a bad request, and one larger than an imported record may be as too large.
     *
     * @param request  the request
     * @param tenantId the tenant id
     * @return the http status
     * @throws Exception the exception
     */
    @PostMapping(path = "/import", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Import a consent decision as a JSON document")
    public ResponseEntity importAccount(final HttpServletRequest request,
        @RequestHeader(value = TenantExtractor.HEADER_TENANT_ID, required = false) final String tenantId)
            throws Throwable {
        try (val is = request.getInputStream()) {
            val requestBody = readImportedRecord(is);
            if (requestBody.isEmpty()) {
                return importedRecordTooLarge();
            }
            LOGGER.trace("Submitted consent decision: [{}]", requestBody.get());
            val repository = consentEngine.getObject().toConsentRepository(tenantId);
            return importDecisionQuietly(repository, requestBody.get())
                ? ResponseEntity.status(HttpStatus.CREATED).build()
                : ResponseEntity.badRequest().build();
        }
    }

    /**
     * Import the consent decisions of an archive as {@link #export(String)} writes it, one decision per file.
     *
     * @param request  the request
     * @param tenantId the tenant id
     * @return how many decisions were imported and how many were not
     * @throws Exception the exception
     */
    @PostMapping(path = "/import", consumes = {ZIP_MEDIA_TYPE, ZIP_COMPRESSED_MEDIA_TYPE, MediaType.APPLICATION_OCTET_STREAM_VALUE},
        produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Import the consent decisions of an archive as the export writes it")
    public ResponseEntity<Map<String, Integer>> importDecisions(final HttpServletRequest request,
        @RequestHeader(value = TenantExtractor.HEADER_TENANT_ID, required = false) final String tenantId)
            throws Exception {
        val repository = consentEngine.getObject().toConsentRepository(tenantId);
        try (val input = request.getInputStream()) {
            return importArchive(input, json -> importDecisionQuietly(repository, json));
        }
    }

    /**
     * Revoke consent for the principal and id.
     *
     * @param principal  the principal
     * @param decisionId the decision id
     * @return true/false
     */
    @DeleteMapping(path = "{principal}/{decisionId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Delete a consent decision for principal using a decision id",
        parameters = {@Parameter(name = "principal", required = true, description = "The principal id to look up"),
            @Parameter(name = "decisionId", required = true, description = "The decision id to delete")})
    public boolean revokeConsents(
        @PathVariable final String principal,
        @PathVariable final long decisionId,
        @RequestHeader(value = TenantExtractor.HEADER_TENANT_ID, required = false) final String tenantId)
            throws Throwable {
        LOGGER.debug("Deleting consent decision for principal [{}].", principal);
        val effectiveRespository = consentEngine.getObject().toConsentRepository(tenantId);
        return effectiveRespository.deleteConsentDecision(decisionId, principal);
    }

    /**
     * Revoke all consent for the principal.
     *
     * @param principal the principal
     * @return true/false
     */
    @DeleteMapping(path = "{principal}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Delete consent decisions for principal",
        parameters = @Parameter(name = "principal", required = true, description = "The principal id to look up"))
    public boolean revokeAllConsents(@PathVariable final String principal,
        @RequestHeader(value = TenantExtractor.HEADER_TENANT_ID, required = false) final String tenantId)
            throws Throwable {
        LOGGER.debug("Deleting all consent decisions for principal [{}].", principal);
        val effectiveRespository = consentEngine.getObject().toConsentRepository(tenantId);
        return effectiveRespository.deleteConsentDecisions(principal);
    }

    private static boolean importDecisionQuietly(final ConsentRepository repository, final String json) {
        try {
            val decision = MAPPER.readValue(json, new TypeReference<ConsentDecision>() {
            });
            return repository.storeConsentDecision(decision) != null;
        } catch (final Throwable e) {
            LOGGER.warn("Unable to import a consent decision: [{}]", e.getMessage());
            return false;
        }
    }
}
