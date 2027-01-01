package org.apereo.cas.consent;

import module java.base;
import org.apereo.cas.util.ResourceUtils;
import org.apereo.cas.util.concurrent.CasReentrantLock;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.util.io.FileWatcherService;
import org.apereo.cas.util.io.WatcherService;
import org.apereo.cas.util.serialization.JacksonObjectMapperFactory;
import lombok.Getter;
import lombok.val;
import org.hjson.JsonValue;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.core.io.Resource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;

/**
 * This is {@link JsonConsentRepository}. Decisions change and are written, or are read again, one at a time: the
 * repository watches the resource it writes, and must not take a half-written resource for the decisions it holds.
 *
 * @author Misagh Moayyed
 * @since 5.2.0
 */
@Getter
public class JsonConsentRepository extends BaseSimpleConsentRepository implements DisposableBean {
    @Serial
    private static final long serialVersionUID = -402728417464783825L;

    /**
     * Decisions are written without their type, as the documented records are, and must be readable without it.
     */
    private static final ObjectMapper MAPPER = JacksonObjectMapperFactory.builder()
        .defaultTypingEnabled(false).build().toObjectMapper()
        .rebuild().enable(MapperFeature.USE_BASE_TYPE_AS_DEFAULT_IMPL).build();

    private final CasReentrantLock lock = new CasReentrantLock();

    private final Resource jsonResource;

    private WatcherService watcherService;

    public JsonConsentRepository(final Resource resource) {
        this.jsonResource = resource;
        setConsentDecisions(readDecisionsFromJsonResource());
        if (ResourceUtils.isFile(this.jsonResource)) {
            FunctionUtils.doUnchecked(_ -> {
                this.watcherService = new FileWatcherService(resource.getFile(),
                    _ -> lock.execute(() -> setConsentDecisions(readDecisionsFromJsonResource())));
                this.watcherService.start(getClass().getSimpleName());
            });
        }
    }

    @Override
    public void destroy() {
        FunctionUtils.doIfNotNull(watcherService, WatcherService::close);
    }

    @Override
    public ConsentDecision storeConsentDecision(final ConsentDecision decision) throws Throwable {
        return lock.executeAndThrow(() -> {
            val result = super.storeConsentDecision(decision);
            writeAccountToJsonResource();
            return result;
        });
    }

    @Override
    public boolean deleteConsentDecision(final long decisionId, final String principal) throws Throwable {
        return lock.executeAndThrow(() -> {
            val result = super.deleteConsentDecision(decisionId, principal);
            writeAccountToJsonResource();
            return result;
        });
    }

    @Override
    public boolean deleteConsentDecisions(final String principal) throws Throwable {
        return lock.executeAndThrow(() -> {
            val result = super.deleteConsentDecisions(principal);
            writeAccountToJsonResource();
            return result;
        });
    }

    @Override
    public void deleteAll() throws Throwable {
        lock.executeAndThrow(() -> {
            super.deleteAll();
            writeAccountToJsonResource();
            return null;
        });
    }

    /**
     * Reads the decisions from the resource. A resource that exists but cannot be read is an error and never reads as
     * having no decisions, or else the next decision stored would overwrite every other decision in the resource.
     *
     * @return the decisions, or an empty set if the resource does not exist or is empty.
     */
    private Set<ConsentDecision> readDecisionsFromJsonResource() {
        if (jsonResource.exists() && !jsonResource.isReadable()) {
            throw new IllegalArgumentException("Consent decisions cannot be read from " + jsonResource);
        }
        return ResourceUtils.doesResourceExist(jsonResource)
            ? FunctionUtils.doUnchecked(() -> {
                try (val reader = new InputStreamReader(jsonResource.getInputStream(), StandardCharsets.UTF_8)) {
                    val decisions = new TypeReference<Set<ConsentDecision>>() {
                    };
                    return MAPPER.readValue(JsonValue.readHjson(reader).toString(), decisions);
                }
            })
            : new LinkedHashSet<>();
    }

    private void writeAccountToJsonResource() {
        FunctionUtils.doUnchecked(_ ->
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(jsonResource.getFile(), getConsentDecisions()));
    }
}
