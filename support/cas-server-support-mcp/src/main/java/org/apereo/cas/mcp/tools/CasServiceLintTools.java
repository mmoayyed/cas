package org.apereo.cas.mcp.tools;

import module java.base;
import org.apereo.cas.services.RegisteredService;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.util.function.FunctionUtils;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.beans.BeanWrapper;
import org.springframework.beans.PropertyAccessorFactory;
import org.springframework.security.access.prepost.PreAuthorize;

/**
 * This is {@link CasServiceLintTools}. It checks every registered service at once for definitions that clash with one
 * another, OAuth and OpenID Connect clients that cannot work as registered, and services that are expired or turned off.
 * OAuth properties are read by name, so the tool works whether or not OAuth support is included in the build.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@RequiredArgsConstructor
public class CasServiceLintTools {
    /**
     * A finding that stops a service from working as intended.
     */
    public static final String SEVERITY_ERROR = "ERROR";

    /**
     * A finding that is likely a mistake.
     */
    public static final String SEVERITY_WARNING = "WARNING";

    /**
     * A finding worth knowing about.
     */
    public static final String SEVERITY_INFO = "INFO";

    private static final int MAX_SERVICES_PER_FINDING = 25;

    private static final String AUTHORIZATION_CODE = "authorization_code";

    private static final String IMPLICIT = "implicit";

    private static final Set<String> CLIENT_SECRET_METHODS = Set.of("client_secret_basic", "client_secret_post", "client_secret_jwt");

    private final ServicesManager servicesManager;

    /**
     * Check all registered services.
     *
     * @return the findings, most severe first
     */
    @McpTool(description = "Check every registered service (application) at once and report problems: services of the same "
        + "type with the same serviceId pattern or evaluation order, OAuth/OpenID Connect clients sharing a client id, "
        + "clients that must authenticate with a client secret but have none, clients whose grant types and response types "
        + "do not fit together, services that are expired or turned off, and serviceId patterns that take too long to evaluate "
        + "for some inputs. Each finding names the services involved.",
        title = "Lint Registered Services",
        generateOutputSchema = true,
        annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
            idempotentHint = true, openWorldHint = false))
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public ServiceLintReport lintServices() {
        val services = servicesManager.getAllServices().stream().filter(Objects::nonNull).toList();
        val findings = new ArrayList<ServiceLintFinding>();
        findings.addAll(duplicates(services, "DUPLICATE_SERVICE_ID", SEVERITY_WARNING,
            service -> service.getFriendlyName() + '|' + service.getServiceId(),
            key -> "Services of type " + StringUtils.substringBefore(key, "|") + " share the serviceId pattern "
                + StringUtils.substringAfter(key, "|") + "; only the one evaluated first is ever used"));
        findings.addAll(duplicates(services.stream().filter(service -> StringUtils.isNotBlank(clientId(service))).toList(),
            "DUPLICATE_CLIENT_ID", SEVERITY_ERROR, service -> Objects.requireNonNull(clientId(service)),
            key -> "OAuth/OpenID Connect clients share the client id " + key));
        findings.addAll(duplicates(services, "DUPLICATE_EVALUATION_ORDER", SEVERITY_INFO,
            service -> service.getFriendlyName() + '|' + service.getEvaluationOrder(),
            key -> "Services of type " + StringUtils.substringBefore(key, "|") + " share the evaluation order "
                + StringUtils.substringAfter(key, "|") + "; which of them matches first is decided by their names and ids"));
        services.forEach(service -> {
            findings.addAll(clientFindings(service));
            findings.addAll(staleFindings(service));
            if (CasServiceManagementTools.isSlowPattern(service.getServiceId())) {
                findings.add(finding("SLOW_SERVICE_ID", SEVERITY_ERROR, "The serviceId pattern takes too long to evaluate for some "
                    + "inputs (catastrophic backtracking), which slows down every login that reaches it", List.of(service)));
            }
        });
        val sorted = findings.stream()
            .sorted(Comparator.comparingInt((ServiceLintFinding finding) -> rank(finding.severity()))
                .thenComparing(ServiceLintFinding::check))
            .toList();
        return new ServiceLintReport(services.size(), sorted.size(), sorted);
    }

    private static List<ServiceLintFinding> duplicates(final List<RegisteredService> services, final String check, final String severity,
                                                       final Function<RegisteredService, String> key,
                                                       final Function<String, String> message) {
        return services.stream()
            .collect(Collectors.groupingBy(key, TreeMap::new, Collectors.toList()))
            .entrySet()
            .stream()
            .filter(entry -> entry.getValue().size() > 1)
            .map(entry -> finding(check, severity, message.apply(entry.getKey()), entry.getValue()))
            .toList();
    }

    private static List<ServiceLintFinding> clientFindings(final RegisteredService service) {
        if (StringUtils.isBlank(clientId(service))) {
            return new ArrayList<>();
        }
        val properties = PropertyAccessorFactory.forBeanPropertyAccess(service);
        val findings = new ArrayList<ServiceLintFinding>();
        val method = StringUtils.trimToEmpty(stringProperty(properties, "tokenEndpointAuthenticationMethod"));
        if (CLIENT_SECRET_METHODS.contains(method.toLowerCase(Locale.ENGLISH)) && !hasClientSecret(properties)) {
            findings.add(finding("CLIENT_WITHOUT_SECRET", SEVERITY_ERROR,
                "The client authenticates with " + method + " but has no client secret, so it proves nothing at the token endpoint "
                    + "and CAS treats it as a public client", List.of(service)));
        }
        val grantTypes = setProperty(properties, "supportedGrantTypes");
        val responseTypes = setProperty(properties, "supportedResponseTypes");
        if (!grantTypes.isEmpty() && !responseTypes.isEmpty()) {
            val responseParts = responseTypes.stream()
                .flatMap(type -> Arrays.stream(StringUtils.split(type.toLowerCase(Locale.ENGLISH))))
                .collect(Collectors.toSet());
            if (responseParts.contains("code") && !grantTypes.contains(AUTHORIZATION_CODE)) {
                findings.add(finding("GRANT_RESPONSE_MISMATCH", SEVERITY_WARNING,
                    "The client may ask for the code response type but not use the authorization_code grant", List.of(service)));
            }
            if (grantTypes.contains(AUTHORIZATION_CODE) && !responseParts.contains("code")) {
                findings.add(finding("GRANT_RESPONSE_MISMATCH", SEVERITY_WARNING,
                    "The client may use the authorization_code grant but not ask for the code response type", List.of(service)));
            }
            if ((responseParts.contains("token") || responseParts.contains("id_token")) && !grantTypes.contains(IMPLICIT)) {
                findings.add(finding("GRANT_RESPONSE_MISMATCH", SEVERITY_WARNING,
                    "The client may ask for tokens from the authorization endpoint but not use the implicit grant", List.of(service)));
            }
        }
        return findings;
    }

    private static List<ServiceLintFinding> staleFindings(final RegisteredService service) {
        val findings = new ArrayList<ServiceLintFinding>();
        val expirationPolicy = service.getExpirationPolicy();
        if (expirationPolicy != null && FunctionUtils.doAndHandle(expirationPolicy::isExpired, _ -> Boolean.FALSE).get()) {
            findings.add(finding("EXPIRED_SERVICE", SEVERITY_WARNING,
                "The service expired on " + expirationPolicy.getExpirationDate() + " and is still registered", List.of(service)));
        }
        val accessStrategy = service.getAccessStrategy();
        if (accessStrategy != null
            && !FunctionUtils.doAndHandle(() -> accessStrategy.isServiceAccessAllowed(service, null), _ -> Boolean.TRUE).get()) {
            findings.add(finding("DISABLED_SERVICE", SEVERITY_INFO, "The service is turned off and refuses every request", List.of(service)));
        }
        return findings;
    }

    private static @Nullable String clientId(final RegisteredService service) {
        return stringProperty(PropertyAccessorFactory.forBeanPropertyAccess(service), "clientId");
    }

    private static boolean hasClientSecret(final BeanWrapper properties) {
        val secrets = properties.isReadableProperty("clientSecrets") ? properties.getPropertyValue("clientSecrets") : null;
        return secrets instanceof final Collection<?> values && values.stream()
            .filter(Objects::nonNull)
            .map(PropertyAccessorFactory::forBeanPropertyAccess)
            .anyMatch(secret -> StringUtils.isNotBlank(stringProperty(secret, "value")));
    }

    private static @Nullable String stringProperty(final BeanWrapper properties, final String name) {
        val value = properties.isReadableProperty(name) ? properties.getPropertyValue(name) : null;
        return value != null ? value.toString() : null;
    }

    private static Set<String> setProperty(final BeanWrapper properties, final String name) {
        val value = properties.isReadableProperty(name) ? properties.getPropertyValue(name) : null;
        return value instanceof final Collection<?> values
            ? values.stream().filter(Objects::nonNull).map(item -> item.toString().toLowerCase(Locale.ENGLISH)).collect(Collectors.toSet())
            : Set.of();
    }

    private static ServiceLintFinding finding(final String check, final String severity, final String message,
                                              final List<RegisteredService> services) {
        val references = services.stream()
            .sorted(Comparator.comparingLong(RegisteredService::getId))
            .limit(MAX_SERVICES_PER_FINDING)
            .map(service -> new ServiceReference(service.getId(), service.getName()))
            .toList();
        return new ServiceLintFinding(check, severity, message, services.size(), references);
    }

    private static int rank(final String severity) {
        return switch (severity) {
            case SEVERITY_ERROR -> 0;
            case SEVERITY_WARNING -> 1;
            default -> 2;
        };
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ServiceLintReport(int checkedServices, int count, List<ServiceLintFinding> findings) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ServiceLintFinding(String check, String severity, String message, int serviceCount, List<ServiceReference> services) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ServiceReference(long id, @Nullable String name) {
    }
}
