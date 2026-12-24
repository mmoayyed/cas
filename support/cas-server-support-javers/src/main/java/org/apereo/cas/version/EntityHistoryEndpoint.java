package org.apereo.cas.version;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.services.CacheableServicesManager;
import org.apereo.cas.services.ChainingServicesManager;
import org.apereo.cas.services.RegisteredService;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.web.BaseCasRestActuatorEndpoint;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.endpoint.Access;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * This is {@link EntityHistoryEndpoint}.
 *
 * @author Misagh Moayyed
 * @since 7.1.0
 */
@Slf4j
@Endpoint(id = "entityHistory", defaultAccess = Access.NONE)
public class EntityHistoryEndpoint extends BaseCasRestActuatorEndpoint {
    private final ObjectProvider<EntityHistoryRepository> objectVersionRepository;
    private final ObjectProvider<ServicesManager> servicesManager;

    public EntityHistoryEndpoint(final CasConfigurationProperties casProperties,
                                 final ConfigurableApplicationContext applicationContext,
                                 final ObjectProvider<EntityHistoryRepository> objectVersionRepository,
                                 final ObjectProvider<ServicesManager> servicesManager) {
        super(casProperties, applicationContext);
        this.objectVersionRepository = objectVersionRepository;
        this.servicesManager = servicesManager;
    }

    /**
     * History by service id as list, newest first. The service may be disabled, expired or limited to other
     * environments; history is offered for any service a service registry holds.
     *
     * @param id    the id
     * @param limit how many of the latest versions to return, or all of them when absent or not positive
     * @return the list, or not found when the service is unknown
     */
    @GetMapping(path = "/registeredServices/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Get history for a service by id", parameters = {
        @Parameter(description = "The service numeric id", name = "id", required = true, in = ParameterIn.PATH),
        @Parameter(description = "How many of the latest versions to return; all of them when absent",
            name = "limit", in = ParameterIn.QUERY)
    })
    public ResponseEntity<List<HistoricalEntity>> historyByServiceId(@PathVariable final long id,
                                                                     @RequestParam(required = false) @Nullable final Integer limit) {
        val repository = objectVersionRepository.getObject();
        return findRegisteredService(servicesManager.getObject(), id)
            .map(registeredService -> limit != null && limit > 0
                ? repository.getHistory(registeredService, limit)
                : repository.getHistory(registeredService))
            .map(ResponseEntity::ok)
            .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * Restore a historical service revision.
     *
     * The service may be disabled, expired or limited to other environments, so a revision that enabled it can bring
     * it back.
     *
     * @param id the service id
     * @param version the historical revision id
     * @return the restored service, or not found if the service is unknown or the revision does not belong to it
     */
    @PostMapping(path = "/registeredServices/{id}/restore/{version}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Restore a registered service from history", parameters = {
        @Parameter(description = "The service numeric id", name = "id", required = true, in = ParameterIn.PATH),
        @Parameter(description = "The revision id returned by the service history", name = "version", required = true, in = ParameterIn.PATH)
    })
    public ResponseEntity<RegisteredService> restoreServiceById(@PathVariable final long id,
                                                               @PathVariable final String version) {
        val manager = servicesManager.getObject();
        return findRegisteredService(manager, id)
            .stream()
            .flatMap(registeredService -> objectVersionRepository.getObject().getHistory(registeredService).stream())
            .filter(revision -> revision.id().equals(version))
            .map(HistoricalEntity::entity)
            .filter(RegisteredService.class::isInstance)
            .map(RegisteredService.class::cast)
            .filter(service -> service.getId() == id)
            .findFirst()
            .map(service -> ResponseEntity.ok(manager.save(service)))
            .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * Restore a deleted registered service as it was just before it was deleted, from its history.
     *
     * @param id the service id
     * @return the restored service; not found when no deletion of that service is recorded, or conflict when a
     *     service with that id exists
     */
    @PostMapping(path = "/registeredServices/{id}/restore", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Restore a deleted registered service from its last version in history", parameters =
        @Parameter(description = "The service numeric id", name = "id", required = true, in = ParameterIn.PATH))
    public ResponseEntity<RegisteredService> restoreDeletedServiceById(@PathVariable final long id) {
        val manager = servicesManager.getObject();
        if (isRegistered(manager, id)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }
        return objectVersionRepository.getObject().getDeletedVersion(String.valueOf(id))
            .map(HistoricalEntity::entity)
            .filter(RegisteredService.class::isInstance)
            .map(RegisteredService.class::cast)
            .filter(service -> service.getId() == id)
            .map(service -> ResponseEntity.ok(manager.save(service)))
            .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * Whether a service with the id is held by a service registry, even one the services manager does not return, such
     * as an expired service or one limited to other environments, so restoring never replaces it.
     */
    private static boolean isRegistered(final ServicesManager manager, final long id) {
        return servicesManagers(manager).stream().anyMatch(each -> findStreamedService(each, id).isPresent());
    }

    private static List<ServicesManager> servicesManagers(final ServicesManager manager) {
        return manager instanceof final ChainingServicesManager chain ? chain.getServiceManagers() : List.of(manager);
    }

    /**
     * Find the service with the id as the services manager holds it, read from its cache or else from its service
     * registry, without the checks that end-user requests apply: a disabled or expired service, or one limited to
     * other environments, is found too. Whether a deleted service may be restored is decided by {@link #isRegistered},
     * which reads the service registry itself.
     */
    private static Optional<RegisteredService> findRegisteredService(final ServicesManager manager, final long id) {
        return servicesManagers(manager).stream()
            .map(each -> each instanceof final CacheableServicesManager cacheable
                ? Optional.ofNullable(cacheable.findCachedRegisteredService(id, RegisteredService.class))
                : findStreamedService(each, id))
            .flatMap(Optional::stream)
            .findFirst();
    }

    private static Optional<RegisteredService> findStreamedService(final ServicesManager manager, final long id) {
        try (val services = manager.stream()) {
            return services.filter(service -> service.getId() == id).findFirst().map(RegisteredService.class::cast);
        }
    }

    /**
     * History change log by id.
     *
     * @param id the id
     * @return the changelog, or not found when the service is unknown
     */
    @GetMapping(path = "/registeredServices/{id}/changelog", produces = MediaType.TEXT_PLAIN_VALUE)
    @Operation(summary = "Get history changelog for a service by id", parameters = @Parameter(
        description = "The service numeric id",
        name = "id", required = true, in = ParameterIn.PATH))
    public ResponseEntity<String> serviceIdHistoryChangeLog(@PathVariable final long id) {
        return findRegisteredService(servicesManager.getObject(), id)
            .map(registeredService -> objectVersionRepository.getObject().getChangelog(registeredService))
            .map(ResponseEntity::ok)
            .orElseGet(() -> ResponseEntity.notFound().build());
    }

}
