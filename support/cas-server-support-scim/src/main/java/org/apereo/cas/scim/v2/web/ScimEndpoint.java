package org.apereo.cas.scim.v2.web;

import module java.base;
import org.apereo.cas.authentication.DefaultAuthenticationBuilder;
import org.apereo.cas.authentication.credential.BasicIdentifiableCredential;
import org.apereo.cas.authentication.principal.NullPrincipal;
import org.apereo.cas.authentication.principal.Principal;
import org.apereo.cas.authentication.principal.PrincipalFactoryUtils;
import org.apereo.cas.authentication.principal.PrincipalProvisioner;
import org.apereo.cas.authentication.principal.PrincipalResolver;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.model.support.scim.ScimProperties;
import org.apereo.cas.scim.v2.ScimService;
import org.apereo.cas.scim.v2.access.DefaultScimService;
import org.apereo.cas.services.RegisteredService;
import org.apereo.cas.services.RegisteredServiceProperty.RegisteredServiceProperties;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.util.serialization.JacksonObjectMapperFactory;
import org.apereo.cas.web.BaseCasRestActuatorEndpoint;
import de.captaingoldfish.scim.sdk.client.resources.ResourceType;
import de.captaingoldfish.scim.sdk.client.response.ServerResponse;
import de.captaingoldfish.scim.sdk.common.constants.EndpointPaths;
import de.captaingoldfish.scim.sdk.common.resources.ServiceProvider;
import de.captaingoldfish.scim.sdk.common.resources.User;
import de.captaingoldfish.scim.sdk.common.resources.complex.PaginationConfig;
import de.captaingoldfish.scim.sdk.common.resources.multicomplex.AuthenticationScheme;
import de.captaingoldfish.scim.sdk.common.response.ErrorResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.endpoint.Access;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

/**
 * The SCIM account of a user on the SCIM servers CAS provisions to, and whether CAS can talk to a SCIM server.
 * The servers are the global one and those that applications define for themselves; an application is named by its
 * numeric id. Users are found by their user name, as provisioning finds them.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Endpoint(id = "scim", defaultAccess = Access.NONE)
public class ScimEndpoint extends BaseCasRestActuatorEndpoint {
    private static final ObjectMapper SCIM_MAPPER = JacksonObjectMapperFactory.builder()
        .defaultTypingEnabled(false).build().toObjectMapper();

    private final ObjectProvider<ScimService> scimService;

    private final ObjectProvider<PrincipalProvisioner> principalProvisioner;

    private final ObjectProvider<PrincipalResolver> principalResolver;

    private final ObjectProvider<ServicesManager> servicesManager;

    public ScimEndpoint(final CasConfigurationProperties casProperties,
                        final ConfigurableApplicationContext applicationContext,
                        final ObjectProvider<ScimService> scimService,
                        final ObjectProvider<PrincipalProvisioner> principalProvisioner,
                        final ObjectProvider<PrincipalResolver> principalResolver,
                        final ObjectProvider<ServicesManager> servicesManager) {
        super(casProperties, applicationContext);
        this.scimService = scimService;
        this.principalProvisioner = principalProvisioner;
        this.principalResolver = principalResolver;
        this.servicesManager = servicesManager;
    }

    /**
     * The SCIM servers CAS provisions to: the global one, when defined, and every application that defines its own.
     *
     * @return the servers, each with the application id and name, if any, and its address
     */
    @GetMapping(path = "/targets", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "List the SCIM servers CAS provisions to: the global one and those applications define")
    public List<Map<String, Object>> targets() {
        val targets = new ArrayList<Map<String, Object>>();
        val globalTarget = casProperties.getScim().getTarget();
        if (StringUtils.isNotBlank(globalTarget)) {
            targets.add(Map.of("name", "Global", "target", globalTarget));
        }
        servicesManager.getObject().getAllServices()
            .stream()
            .filter(RegisteredServiceProperties.SCIM_TARGET::isAssignedTo)
            .sorted(Comparator.comparing(RegisteredService::getName, Comparator.nullsLast(Comparator.naturalOrder())))
            .map(service -> Map.<String, Object>of("id", service.getId(),
                "name", StringUtils.defaultString(service.getName()),
                "target", RegisteredServiceProperties.SCIM_TARGET.getPropertyValue(service).value()))
            .forEach(targets::add);
        return targets;
    }

    /**
     * The user's account on a SCIM server: active, inactive or missing, with the SCIM resource as the server returns
     * it, or why the server could not be asked.
     *
     * @param username the user name
     * @param service  the id of the application whose SCIM server is asked; the global one when missing
     * @return the account, or not found when the application is unknown
     */
    @GetMapping(path = "/users/{username}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Look up the SCIM account of a user",
        parameters = {
            @Parameter(name = "username", required = true, description = "The user name"),
            @Parameter(name = "service", description = "The id of the application whose SCIM server is asked")
        })
    public Map<String, Object> user(@PathVariable final String username,
                                    @RequestParam(required = false) final @Nullable Long service) {
        return lookUp(username, applicationFor(service));
    }

    /**
     * Provision the user now, as CAS does at sign-in: the user is resolved with the attributes the attribute
     * repositories hold, and their account and groups are created or updated. Attributes that only an authentication
     * handler adds during a sign-in are not known here, so groups mapped from them are not kept. No password is sent,
     * since none is known outside a sign-in.
     *
     * @param username the user name
     * @param service  the id of the application whose SCIM server is used; the global one when missing
     * @return whether provisioning succeeded, with the account as the server has it now
     * @throws Throwable the throwable
     */
    @PostMapping(path = "/users/{username}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Provision a user to a SCIM server now",
        parameters = {
            @Parameter(name = "username", required = true, description = "The user name"),
            @Parameter(name = "service", description = "The id of the application whose SCIM server is used")
        })
    public Map<String, Object> provision(@PathVariable final String username,
                                         @RequestParam(required = false) final @Nullable Long service)
            throws Throwable {
        val application = applicationFor(service);
        val principal = resolve(username);
        val credential = new BasicIdentifiableCredential(username);
        val provisioner = principalProvisioner.getObject();
        val provisioned = application
            .map(registeredService -> provisioner.provision(
                DefaultAuthenticationBuilder.newInstance(principal).build(), credential, registeredService))
            .orElseGet(() -> provisioner.provision(principal, credential));
        val result = lookUp(username, application);
        result.put("provisioned", provisioned);
        return result;
    }

    /**
     * Deactivate the user's account on a SCIM server: the account is kept and marked inactive, never deleted. The
     * account is sent back without its groups, which the server manages and which SCIM defines as read-only (RFC 7643,
     * section 4.1.2), as provisioning does; servers that check mutability refuse an update that carries them.
     *
     * @param username the user name
     * @param service  the id of the application whose SCIM server is used; the global one when missing
     * @return whether the account was deactivated, with the account as the server has it now
     */
    @DeleteMapping(path = "/users/{username}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Deactivate the SCIM account of a user, without deleting it",
        parameters = {
            @Parameter(name = "username", required = true, description = "The user name"),
            @Parameter(name = "service", description = "The id of the application whose SCIM server is used")
        })
    public ResponseEntity<Map<String, Object>> deactivate(@PathVariable final String username,
                                                          @RequestParam(required = false) final @Nullable Long service) {
        val application = applicationFor(service);
        val scim = scimService.getObject();
        try (val requestBuilder = scim.getScimRequestBuilder(application)) {
            val response = scim.findUser(requestBuilder, username);
            if (!response.isSuccess() || response.getResource().getTotalResults() == 0) {
                val result = lookUp(username, application);
                result.put("deactivated", false);
                return ResponseEntity.status(response.isSuccess() ? HttpStatus.NOT_FOUND : HttpStatus.BAD_GATEWAY).body(result);
            }
            val user = response.getResource().getListedResources().getFirst();
            user.setActive(Boolean.FALSE);
            user.setGroups(List.of());
            val deactivated = scim.updateUser(requestBuilder, user).isPresent();
            val result = lookUp(username, application);
            result.put("deactivated", deactivated);
            return ResponseEntity.ok(result);
        }
    }

    /**
     * Whether CAS can reach a SCIM server and sign in to it, and what the server supports. The values given are used
     * as typed, before they are saved; a value left out comes from the global settings, whose credentials are only used
     * with the global server, so that they are never sent elsewhere. Nothing is written to the server. Since it has CAS
     * send requests to the server it is given, this is not a read operation and needs write access to the endpoint.
     *
     * @param request the server and credentials to try
     * @return the outcome, the server's capabilities and resource types
     */
    @PostMapping(path = "/connection", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Check that CAS can reach and sign in to a SCIM server, and read what the server supports")
    public Map<String, Object> connection(@RequestBody final ScimConnectionRequest request) {
        val properties = connectionProperties(request);
        val result = new LinkedHashMap<String, Object>();
        result.put("target", StringUtils.defaultString(properties.getTarget()));
        if (StringUtils.isBlank(properties.getTarget())) {
            result.put("reachable", false);
            result.put("error", "No SCIM server is defined");
            return result;
        }
        try (val requestBuilder = new DefaultScimService(properties).getScimRequestBuilder(Optional.empty())) {
            val started = System.nanoTime();
            val configuration = requestBuilder.get(ServiceProvider.class, EndpointPaths.SERVICE_PROVIDER_CONFIG).sendRequest();
            result.put("latency", Duration.ofNanos(System.nanoTime() - started).toMillis());
            result.put("reachable", true);
            if (configuration.isSuccess()) {
                result.put("capabilities", capabilitiesOf(configuration.getResource()));
            } else {
                result.put("status", configuration.getHttpStatus());
            }
            val users = requestBuilder.list(User.class, EndpointPaths.USERS).count(1).get().sendRequest();
            result.put("authenticated", users.isSuccess());
            if (!users.isSuccess()) {
                result.put("status", users.getHttpStatus());
                result.put("error", errorOf(users));
            }
            val resourceTypes = requestBuilder.list(ResourceType.class, EndpointPaths.RESOURCE_TYPES).get().sendRequest();
            if (resourceTypes.isSuccess()) {
                result.put("resourceTypes", resourceTypes.getResource().getListedResources()
                    .stream().map(ResourceType::getName).toList());
            }
        } catch (final Exception e) {
            result.putIfAbsent("reachable", false);
            result.put("error", ExceptionUtils.getRootCauseMessage(e));
        }
        return result;
    }

    /**
     * The settings to try a connection with. A value given in the request wins; global values fill in the server
     * address, and the credentials only when the server is the global one.
     *
     * @param request the values given
     * @return the settings
     */
    private ScimProperties connectionProperties(final ScimConnectionRequest request) {
        val global = casProperties.getScim();
        val target = StringUtils.firstNonBlank(request.target(), global.getTarget());
        val globalServer = Strings.CI.equals(StringUtils.removeEnd(target, "/"), StringUtils.removeEnd(global.getTarget(), "/"));
        return new ScimProperties()
            .setTarget(target)
            .setUsername(StringUtils.firstNonBlank(request.username(), globalServer ? global.getUsername() : null))
            .setPassword(StringUtils.firstNonBlank(request.password(), globalServer ? global.getPassword() : null))
            .setOauthToken(StringUtils.firstNonBlank(request.oauthToken(), globalServer ? global.getOauthToken() : null));
    }

    /**
     * The value of one of the application's SCIM properties.
     *
     * @param application the application, if any
     * @param property    the property
     * @return the value, or null when the application does not define it
     */
    private static @Nullable String valueOf(final @Nullable RegisteredService application,
                                            final RegisteredServiceProperties property) {
        return application != null && property.isAssignedTo(application) ? property.getPropertyValue(application).value() : null;
    }

    /**
     * What a SCIM server says it supports, from its service provider configuration.
     *
     * @param provider the service provider configuration
     * @return the capabilities
     */
    private static Map<String, Object> capabilitiesOf(final ServiceProvider provider) {
        val capabilities = new LinkedHashMap<String, Object>();
        capabilities.put("patch", provider.getPatchConfig().isSupported());
        capabilities.put("bulk", provider.getBulkConfig().isSupported());
        capabilities.put("filter", provider.getFilterConfig().isSupported());
        Optional.ofNullable(provider.getFilterConfig().getMaxResults()).ifPresent(max -> capabilities.put("filterMaxResults", max));
        capabilities.put("sort", provider.getSortConfig().isSupported());
        capabilities.put("etag", provider.getETagConfig().isSupported());
        capabilities.put("changePassword", provider.getChangePasswordConfig().isSupported());
        capabilities.put("cursorPagination", provider.getPaginationConfig().map(PaginationConfig::isCursor).orElse(Boolean.FALSE));
        capabilities.put("authenticationSchemes", provider.getAuthenticationSchemes()
            .stream().map(AuthenticationScheme::getName).toList());
        return capabilities;
    }

    /**
     * The user's account on the server of the application, or of the global settings.
     *
     * @param username    the user name
     * @param application the application, if any
     * @return the target, the status ({@code active}, {@code inactive}, {@code missing} or {@code error}) and the
     *     resource or the error
     */
    private Map<String, Object> lookUp(final String username, final Optional<RegisteredService> application) {
        val result = new LinkedHashMap<String, Object>();
        result.put("username", username);
        result.put("target", StringUtils.defaultString(application
            .map(service -> valueOf(service, RegisteredServiceProperties.SCIM_TARGET))
            .orElseGet(() -> casProperties.getScim().getTarget())));
        application.ifPresent(service -> result.put("service", service.getId()));
        val scim = scimService.getObject();
        try (val requestBuilder = scim.getScimRequestBuilder(application)) {
            val response = scim.findUser(requestBuilder, username);
            if (!response.isSuccess()) {
                result.put("status", "error");
                result.put("httpStatus", response.getHttpStatus());
                result.put("error", errorOf(response));
            } else if (response.getResource().getTotalResults() == 0) {
                result.put("status", "missing");
            } else {
                val user = response.getResource().getListedResources().getFirst();
                result.put("status", user.isActive().orElse(Boolean.TRUE) ? "active" : "inactive");
                result.put("resource", SCIM_MAPPER.readValue(user.toString(), Map.class));
            }
        } catch (final Exception e) {
            result.put("status", "error");
            result.put("error", ExceptionUtils.getRootCauseMessage(e));
        }
        return result;
    }

    /**
     * Why a SCIM server refused a request: the detail of its SCIM error, or the status.
     *
     * @param response the response
     * @return the reason
     */
    private static String errorOf(final ServerResponse<?> response) {
        return Optional.ofNullable(response.getErrorResponse())
            .flatMap(ErrorResponse::getDetail)
            .orElseGet(() -> "The SCIM server answered with status " + response.getHttpStatus());
    }

    /**
     * The application named by its id, whose SCIM settings apply; none, for the global settings, when no id is given.
     *
     * @param id the application id, if any
     * @return the application, if any
     * @throws ResponseStatusException not found, when the id names no application
     */
    private Optional<RegisteredService> applicationFor(final @Nullable Long id) {
        if (id == null) {
            return Optional.empty();
        }
        return Optional.of(Optional.ofNullable(servicesManager.getObject().findServiceBy(id))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No application is found for id " + id)));
    }

    /**
     * The user as the principal resolver finds them, with their attributes, or the user name alone when it does not
     * know them.
     *
     * @param username the user name
     * @return the principal
     * @throws Throwable the throwable
     */
    private Principal resolve(final String username) throws Throwable {
        val resolved = principalResolver.getObject().resolve(new BasicIdentifiableCredential(username));
        return resolved == null || resolved instanceof NullPrincipal
            ? Objects.requireNonNull(PrincipalFactoryUtils.newPrincipalFactory().createPrincipal(username))
            : resolved;
    }

    /**
     * The SCIM server and credentials to try. Every value is optional.
     *
     * @param target     the SCIM server address
     * @param username   the user name for basic authentication
     * @param password   the password for basic authentication
     * @param oauthToken the bearer token
     */
    public record ScimConnectionRequest(@Nullable String target, @Nullable String username,
                                        @Nullable String password, @Nullable String oauthToken) {
    }
}
