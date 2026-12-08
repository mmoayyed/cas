package org.apereo.cas.mcp.resources;

import module java.base;
import org.apereo.cas.mcp.tools.CasMultifactorAuthenticationTools;
import org.apereo.cas.mcp.tools.CasWebflowTools;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.springframework.ai.mcp.annotation.McpComplete;
import org.springframework.ai.mcp.annotation.McpResource;
import org.springframework.aop.scope.ScopedProxyUtils;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.health.contributor.CompositeHealthContributor;
import org.springframework.boot.health.contributor.HealthContributor;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.webflow.definition.registry.FlowDefinitionRegistry;
import tools.jackson.databind.json.JsonMapper;

/**
 * This is {@link CasDeploymentResources}. It offers views of how this CAS deployment runs as MCP resources: a webflow and
 * its states, as the describeLoginFlow tool describes it, with flow ids completed from the flows CAS defines; the
 * multifactor authentication providers, as the listMultifactorProviders tool lists them; and the health of the components
 * CAS and Spring Boot monitor. Every health check runs on its own virtual thread, and one that has not answered within
 * {@link #HEALTH_TIMEOUT} is reported as {@code SLOW}, so that a check that hangs, such as one that waits on an LDAP
 * server, does not hold up the others or the MCP client. A check that is still running is not started again by a later
 * read, which waits for the same run, so that a check that hangs does not pile up threads and connections.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@RequiredArgsConstructor
public class CasDeploymentResources implements DisposableBean {
    /**
     * The URI template of a webflow.
     */
    public static final String WEBFLOW_URI_TEMPLATE = "cas://webflow/{flowId}";

    /**
     * The URI of the multifactor authentication providers.
     */
    public static final String MFA_PROVIDERS_URI = "cas://mfa/providers";

    /**
     * The URI of the health of CAS.
     */
    public static final String HEALTH_URI = "cas://health";

    /**
     * How long the health checks may take together.
     */
    public static final Duration HEALTH_TIMEOUT = Duration.ofSeconds(5);

    private static final String SLOW = "SLOW";

    private static final int MAX_COMPLETIONS = 100;

    private static final JsonMapper MAPPER = JsonMapper.builder()
        .changeDefaultPropertyInclusion(inclusion -> inclusion.withValueInclusion(JsonInclude.Include.NON_NULL))
        .build();

    private static final List<String> DEFAULT_STATUS_ORDER = List.of(Status.DOWN.getCode(), Status.OUT_OF_SERVICE.getCode(),
        Status.UP.getCode(), Status.UNKNOWN.getCode());

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    private final Map<String, CompletableFuture<Map<String, Object>>> runningChecks = new ConcurrentHashMap<>();

    private final ConfigurableApplicationContext applicationContext;

    private final ObjectProvider<CasWebflowTools> webflowTools;

    private final ObjectProvider<CasMultifactorAuthenticationTools> multifactorAuthenticationTools;

    /**
     * Describe a webflow.
     *
     * @param flowId the flow id, such as login or logout
     * @return the flow and its states as JSON
     */
    @McpResource(uri = WEBFLOW_URI_TEMPLATE, name = "casWebflow", title = "CAS Webflow",
        description = "A CAS webflow, such as login or logout, by its id: its start state and the id and kind (action, view, "
            + "decision, subflow or end) of every state, plus the other flows CAS defines.",
        mimeType = "application/json")
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public String describeWebflow(final String flowId) {
        val tools = webflowTools.getIfAvailable();
        return tools != null
            ? MAPPER.writeValueAsString(tools.describeLoginFlow(flowId, null))
            : MAPPER.writeValueAsString(Map.of("flowId", flowId, "reason", "Webflows cannot be described"));
    }

    /**
     * Complete the ids of the webflows CAS defines.
     *
     * @param value the flow id typed so far
     * @return the matching flow ids
     */
    @McpComplete(uri = WEBFLOW_URI_TEMPLATE)
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public McpSchema.CompleteResult.CompleteCompletion completeFlowId(final String value) {
        val term = StringUtils.trimToEmpty(value);
        val matches = applicationContext.getBeansOfType(FlowDefinitionRegistry.class).values()
            .stream()
            .flatMap(registry -> Arrays.stream(registry.getFlowDefinitionIds()))
            .filter(id -> Strings.CI.startsWith(id, term))
            .distinct()
            .sorted()
            .toList();
        return new McpSchema.CompleteResult.CompleteCompletion(matches.stream().limit(MAX_COMPLETIONS).toList(),
            matches.size(), matches.size() > MAX_COMPLETIONS);
    }

    /**
     * Describe the multifactor authentication providers.
     *
     * @return the providers as JSON
     */
    @McpResource(uri = MFA_PROVIDERS_URI, name = "casMultifactorProviders", title = "CAS Multifactor Providers",
        description = "The multifactor authentication providers configured in CAS, with their ids, names, order and failure modes.",
        mimeType = "application/json")
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public String describeMultifactorProviders() {
        val tools = multifactorAuthenticationTools.getIfAvailable();
        return tools != null
            ? MAPPER.writeValueAsString(tools.listMultifactorProviders())
            : MAPPER.writeValueAsString(Map.of("reason", "Multifactor authentication providers cannot be listed"));
    }

    /**
     * Describe the health of CAS: the status and details of each health check, by the name of its bean without the
     * {@code HealthIndicator} or {@code HealthContributor} suffix, and the checks that are down or out of service. A
     * check made of several checks, such as one per LDAP server, lists them as its components.
     *
     * @return the health of CAS as JSON
     */
    @McpResource(uri = HEALTH_URI, name = "casHealth", title = "CAS Health",
        description = "The status and details of each health check CAS and Spring Boot run, such as memory, sessions, the "
            + "ticket registry and connection pools, and the checks that are down or out of service. A check that does not "
            + "answer within a few seconds is reported as SLOW.",
        mimeType = "application/json")
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public String describeHealth() {
        val order = statusOrder();
        val checks = new TreeMap<String, CompletableFuture<Map<String, Object>>>();
        applicationContext.getBeansOfType(HealthContributor.class).entrySet()
            .stream()
            .filter(entry -> !ScopedProxyUtils.isScopedTarget(entry.getKey()))
            .forEach(entry -> {
                val name = checkName(entry.getKey());
                checks.put(name, runningChecks.compute(name, (_, previous) -> previous != null && !previous.isDone()
                    ? previous
                    : CompletableFuture.supplyAsync(() -> describe(entry.getValue(), order), executor)));
            });
        val deadline = System.nanoTime() + HEALTH_TIMEOUT.toNanos();
        val components = new LinkedHashMap<String, Map<String, Object>>();
        checks.forEach((name, check) -> components.put(name, await(check, deadline)));
        val failing = components.entrySet()
            .stream()
            .filter(entry -> Set.of(Status.DOWN.getCode(), Status.OUT_OF_SERVICE.getCode()).contains(entry.getValue().get("status")))
            .map(Map.Entry::getKey)
            .toList();
        return MAPPER.writeValueAsString(Map.of("components", components, "failing", failing));
    }

    @Override
    public void destroy() {
        executor.shutdownNow();
    }

    private static Map<String, Object> await(final CompletableFuture<Map<String, Object>> check, final long deadline) {
        return check
            .copy()
            .completeOnTimeout(Map.of("status", SLOW), Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)
            .exceptionally(error -> Map.of("status", Status.DOWN.getCode(),
                "error", String.valueOf(Objects.requireNonNullElse(error.getCause(), error))))
            .join();
    }

    private static Map<String, Object> describe(final HealthContributor contributor, final List<String> order) {
        val result = new LinkedHashMap<String, Object>();
        if (contributor instanceof final HealthIndicator indicator) {
            val health = indicator.health(true);
            result.put("status", health != null ? health.getStatus().getCode() : Status.UNKNOWN.getCode());
            val details = new TreeMap<String, Object>();
            if (health != null) {
                health.getDetails().forEach((key, value) -> details.put(key, describeDetail(value)));
            }
            if (!details.isEmpty()) {
                result.put("details", details);
            }
        } else if (contributor instanceof final CompositeHealthContributor composite) {
            val components = new TreeMap<String, Map<String, Object>>();
            composite.forEach(entry -> components.put(entry.name(), describe(entry.contributor(), order)));
            val statuses = components.values().stream().map(component -> String.valueOf(component.get("status"))).collect(Collectors.toSet());
            result.put("status", order.stream().filter(statuses::contains).findFirst()
                .orElseGet(() -> statuses.stream().sorted().findFirst().orElseGet(Status.UNKNOWN::getCode)));
            result.put("components", components);
        } else {
            result.put("status", Status.UNKNOWN.getCode());
        }
        return result;
    }

    private static Object describeDetail(final Object value) {
        return value instanceof Number || value instanceof Boolean || value instanceof CharSequence
            ? value
            : String.valueOf(value);
    }

    /**
     * The order of health statuses, worst first, as the health endpoint is told to use it, such as a CAS deployment that
     * ranks its own {@code WARN} status; Spring Boot's order when none is given. A check made of several checks takes the
     * worst status of its members in this order.
     *
     * @return the status codes, worst first
     */
    private List<String> statusOrder() {
        val order = Binder.get(applicationContext.getEnvironment())
            .bind("management.endpoint.health.status.order", Bindable.listOf(String.class))
            .orElseGet(List::of)
            .stream()
            .map(String::trim)
            .filter(StringUtils::isNotBlank)
            .map(code -> code.toUpperCase(Locale.ENGLISH))
            .toList();
        return order.isEmpty() ? DEFAULT_STATUS_ORDER : order;
    }

    private static String checkName(final String beanName) {
        return Strings.CI.removeEnd(Strings.CI.removeEnd(beanName, "HealthIndicator"), "HealthContributor");
    }
}
