package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.mcp.audit.CasMcpAuditor;
import org.apereo.cas.mcp.audit.CasMcpOperation;
import org.apereo.cas.web.BaseCasRestActuatorEndpoint;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apereo.inspektr.common.spi.PrincipalResolver;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.endpoint.Access;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * Lists the MCP sessions of all CAS nodes, as the ticket registry keeps them, with the user and OAuth client each is bound
 * to and when it was started and last used, and lets an administrator end one from any node. Sessions are named by their
 * reference, never their identifier, which a client presents to use the session. Ending a session is audited; its client
 * starts a new session with its next request. A request that names a tenant with the tenant header only lists and ends
 * the sessions started in that tenant. It also summarizes the MCP calls this node measured.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Endpoint(id = "mcpSessions", defaultAccess = Access.NONE)
public class CasMcpSessionsEndpoint extends BaseCasRestActuatorEndpoint {
    private final ObjectProvider<CasMcpSessionRegistry> sessionRegistry;

    private final ObjectProvider<CasMcpAuditor> auditor;

    private final ObjectProvider<MeterRegistry> meterRegistry;

    public CasMcpSessionsEndpoint(final CasConfigurationProperties casProperties,
                                  final ConfigurableApplicationContext applicationContext,
                                  final ObjectProvider<CasMcpSessionRegistry> sessionRegistry,
                                  final ObjectProvider<CasMcpAuditor> auditor,
                                  final ObjectProvider<MeterRegistry> meterRegistry) {
        super(casProperties, applicationContext);
        this.sessionRegistry = sessionRegistry;
        this.auditor = auditor;
        this.meterRegistry = meterRegistry;
    }

    /**
     * List the MCP sessions of all nodes, or of the tenant the request names.
     *
     * @return the sessions, the most recently used first
     */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "List the MCP sessions of all CAS nodes, the most recently used first")
    public List<CasMcpSessionRegistry.McpSession> sessions() {
        val inTenant = CasMcpTenants.scope();
        return sessionRegistry.stream()
            .flatMap(registry -> registry.sessions().stream())
            .filter(session -> inTenant.test(session.tenant()))
            .toList();
    }

    /**
     * Summarize the MCP calls this node measured since it started, from the timer of {@link CasMcpObservationInterceptor}:
     * for each tool, resource and prompt, how many calls there were, how many did not succeed, and how long they took on
     * average and at most, the slowest on average first. Nothing is listed when CAS keeps no metrics.
     *
     * @return the summaries
     */
    @GetMapping(path = "/calls", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Summarize the MCP calls this CAS node measured: calls, failures, mean and maximum time per tool, resource and prompt")
    public List<McpCallSummary> calls() {
        val registry = meterRegistry.getIfAvailable();
        if (registry == null) {
            return List.of();
        }
        val timers = registry.find(CasMcpObservationInterceptor.OBSERVATION_NAME).timers();
        return timers.stream()
            .collect(Collectors.groupingBy(timer -> List.of(StringUtils.defaultString(timer.getId().getTag(CasMcpObservationInterceptor.KIND)),
                StringUtils.defaultString(timer.getId().getTag(CasMcpObservationInterceptor.NAME))), LinkedHashMap::new, Collectors.toList()))
            .entrySet()
            .stream()
            .map(entry -> McpCallSummary.of(entry.getKey().getFirst(), entry.getKey().getLast(), entry.getValue()))
            .filter(summary -> summary.calls() > 0)
            .sorted(Comparator.comparingDouble(McpCallSummary::meanMillis).reversed())
            .toList();
    }

    /**
     * End an MCP session, whichever node started it; a request that names a tenant only ends a session of that tenant.
     *
     * @param reference the reference of the session
     * @return the ended session, or {@code 404} when no node has a session with that reference
     */
    @DeleteMapping(path = "/{reference}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "End an MCP session of any CAS node; its client starts a new session with its next request",
        parameters = @Parameter(name = "reference", required = true, in = ParameterIn.PATH, description = "The reference of the session"))
    public ResponseEntity<CasMcpSessionRegistry.McpSession> end(@PathVariable final String reference) {
        if (CasMcpTenants.currentTenant() != null && sessions().stream().noneMatch(session -> session.reference().equals(reference))) {
            return ResponseEntity.notFound().build();
        }
        val ended = sessionRegistry.stream().flatMap(registry -> registry.end(reference).stream()).findFirst();
        ended.ifPresent(session -> auditor.ifAvailable(instance -> instance.recordSessionEnded(new CasMcpOperation(currentAdministrator(),
            "session", Map.of("session", session.reference(), "user", session.user()), CasMcpOperation.Outcome.SUCCESS, session.client()))));
        return ResponseEntity.of(ended);
    }

    private static String currentAdministrator() {
        val authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && StringUtils.isNotBlank(authentication.getName())
            ? authentication.getName()
            : PrincipalResolver.UNKNOWN_USER;
    }

    /**
     * The calls of one MCP tool, resource or prompt that a node measured.
     *
     * @param kind       {@code tool}, {@code resource} or {@code prompt}
     * @param name       the tool name, the URI template of the resource or the prompt name
     * @param calls      how many calls there were
     * @param failures   how many calls did not succeed
     * @param meanMillis how long a call took on average, in milliseconds
     * @param maxMillis  how long the longest recent call took, in milliseconds
     */
    public record McpCallSummary(String kind, String name, long calls, long failures, double meanMillis, double maxMillis) {
        static McpCallSummary of(final String kind, final String name, final List<Timer> timers) {
            val calls = timers.stream().mapToLong(Timer::count).sum();
            val failures = timers.stream()
                .filter(timer -> !Strings.CS.equals(timer.getId().getTag(CasMcpObservationInterceptor.OUTCOME), "success"))
                .mapToLong(Timer::count)
                .sum();
            val total = timers.stream().mapToDouble(timer -> timer.totalTime(TimeUnit.MILLISECONDS)).sum();
            val max = timers.stream().mapToDouble(timer -> timer.max(TimeUnit.MILLISECONDS)).max().orElse(0D);
            return new McpCallSummary(kind, name, calls, failures, calls > 0 ? total / calls : 0D, max);
        }
    }
}
