package org.apereo.cas.version;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.services.ChainingServicesManager;
import org.apereo.cas.services.RegisteredService;
import org.apereo.cas.services.RegisteredServiceAccessStrategyUtils;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.web.BaseCasRestActuatorEndpoint;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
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
     * History by service id as list, newest first.
     *
     * @param id    the id
     * @param limit how many of the latest versions to return, or all of them when absent or not positive
     * @return the list
     */
    @GetMapping(path = "/registeredServices/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Get history for a service by id", parameters = {
        @Parameter(description = "The service numeric id", name = "id", required = true, in = ParameterIn.PATH),
        @Parameter(description = "How many of the latest versions to return; all of them when absent",
            name = "limit", in = ParameterIn.QUERY)
    })
    public List<HistoricalEntity> historyByServiceId(@PathVariable final long id,
                                                     @RequestParam(required = false) final Integer limit) {
        val registeredService = servicesManager.getObject().findServiceBy(id);
        RegisteredServiceAccessStrategyUtils.ensureServiceAccessIsAllowed(registeredService);
        val repository = objectVersionRepository.getObject();
        return limit != null && limit > 0
            ? repository.getHistory(registeredService, limit)
            : repository.getHistory(registeredService);
    }

    /**
     * Restore a historical service revision.
     *
     * @param id the service id
     * @param version the historical revision id
     * @return the restored service, or not found if the revision does not belong to this service
     */
    @PostMapping(path = "/registeredServices/{id}/restore/{version}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Restore a registered service from history", parameters = {
        @Parameter(description = "The service numeric id", name = "id", required = true, in = ParameterIn.PATH),
        @Parameter(description = "The revision id returned by the service history", name = "version", required = true, in = ParameterIn.PATH)
    })
    public ResponseEntity<RegisteredService> restoreServiceById(@PathVariable final long id,
                                                               @PathVariable final String version) {
        val manager = servicesManager.getObject();
        val registeredService = manager.findServiceBy(id);
        RegisteredServiceAccessStrategyUtils.ensureServiceAccessIsAllowed(registeredService);
        return objectVersionRepository.getObject().getHistory(registeredService)
            .stream()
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
        val managers = manager instanceof final ChainingServicesManager chain ? chain.getServiceManagers() : List.of(manager);
        return managers.stream().anyMatch(each -> {
            try (val services = each.stream()) {
                return services.anyMatch(service -> service.getId() == id);
            }
        });
    }

    /**
     * History change log by id.
     *
     * @param id the id
     * @return the response entity
     */
    @GetMapping(path = "/registeredServices/{id}/changelog", produces = MediaType.TEXT_PLAIN_VALUE)
    @Operation(summary = "Get history changelog for a service by id", parameters = @Parameter(
        description = "The service numeric id",
        name = "id", required = true, in = ParameterIn.PATH))
    public ResponseEntity serviceIdHistoryChangeLog(@PathVariable final long id) {
        val registeredService = servicesManager.getObject().findServiceBy(id);
        RegisteredServiceAccessStrategyUtils.ensureServiceAccessIsAllowed(registeredService);
        return ResponseEntity.ok(objectVersionRepository.getObject().getChangelog(registeredService));
    }

}
