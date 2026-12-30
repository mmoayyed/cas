package org.apereo.cas.mcp.tools;

import module java.base;
import org.apereo.cas.mcp.CasMcpTenantAware;
import org.apereo.cas.mcp.CasMcpTenants;
import org.apereo.cas.support.events.CasEventRepository;
import org.apereo.cas.support.events.dao.CasEvent;
import org.apereo.cas.util.spring.beans.BeanSupplier;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.apache.commons.lang3.ClassUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.prepost.PreAuthorize;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * This is {@link CasAuthenticationEventTools}.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@RequiredArgsConstructor
public class CasAuthenticationEventTools {
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static final int MAX_EVENTS = 100;

    private static final int DEFAULT_DAYS = 7;

    private final ObjectProvider<CasEventRepository> casEventRepository;

    /**
     * Find the most recent authentication events of a person. Device fingerprints are never returned.
     *
     * @param username the username
     * @param days     how many days to look back
     * @return the matching events, newest first
     */
    @McpTool(description = "Find the recorded authentication events of a person, newest first, such as single sign-on "
        + "sessions created and destroyed, authentication failures and risky authentication attempts, with the client IP "
        + "address, user agent and location of each. Risky authentication attempts also carry the overall risk score, the "
        + "threshold it went over and the score and weight of each risk calculator, which explain why the attempt was risky. "
        + "Events are only recorded when an events repository is configured. "
        + "At most " + MAX_EVENTS + " events are returned."
        + CasMcpToolDescriptions.UNTRUSTED_DATA,
        title = "Find Authentication Events",
        generateOutputSchema = true,
        annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
            idempotentHint = true, openWorldHint = false))
    @PreAuthorize("hasRole('MCP_ADMIN')")
    @CasMcpTenantAware
    public AuthenticationEvents findAuthenticationEvents(
        @McpToolParam(description = "The username (principal id) of the person")
        final String username,
        @McpToolParam(description = "How many days to look back; defaults to " + DEFAULT_DAYS, required = false)
        final @Nullable Integer days) {
        val lookBack = days != null && days > 0 ? days : DEFAULT_DAYS;
        val since = ZonedDateTime.now(Clock.systemUTC()).minusDays(lookBack);
        val repository = casEventRepository.getIfAvailable();
        if (repository == null || BeanSupplier.isProxy(repository)) {
            return new AuthenticationEvents(username, since.toString(), 0, List.of(), "Authentication events are not recorded");
        }
        val inTenant = CasMcpTenants.scope();
        try (val stream = repository.getEventsForPrincipal(username, since)) {
            val events = stream
                .filter(event -> event.getCreationTime() != null && event.getCreationTime().isAfter(since.toInstant()))
                .filter(event -> inTenant.test(event.getTenant()))
                .sorted(Comparator.comparing(CasEvent::getCreationTime).reversed())
                .limit(MAX_EVENTS)
                .map(CasAuthenticationEventTools::summarize)
                .toList();
            return new AuthenticationEvents(username, since.toString(), events.size(), events, null);
        }
    }

    private static AuthenticationEvent summarize(final CasEvent event) {
        val riskScore = Optional.ofNullable(event.get(CasEvent.FIELD_RISK_SCORE)).filter(NumberUtils::isParsable).map(BigDecimal::new);
        val riskThreshold = Optional.ofNullable(event.get(CasEvent.FIELD_RISK_THRESHOLD)).filter(NumberUtils::isParsable).map(Double::valueOf);
        return new AuthenticationEvent(event.getCreationTime().toString(), ClassUtils.getShortClassName(event.getType()),
            event.getEventId(), event.getClientIpAddress(), event.getServerIpAddress(), event.getAgent(),
            event.get(CasEvent.FIELD_GEO_ADDRESS), event.get(CasEvent.FIELD_GEO_LATITUDE), event.get(CasEvent.FIELD_GEO_LONGITUDE),
            event.getTenant(), riskScore.orElse(null), riskThreshold.orElse(null),
            riskCalculators(event.get(CasEvent.FIELD_RISK_CALCULATORS)));
    }

    private static @Nullable List<CasAuthenticationRiskTools.CalculatorScore> riskCalculators(@Nullable final String json) {
        if (StringUtils.isBlank(json)) {
            return null;
        }
        try {
            return MAPPER.readValue(json, new TypeReference<>() {
            });
        } catch (JacksonException _) {
            return null;
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AuthenticationEvents(String username, String since, int count, List<AuthenticationEvent> events,
                                       @Nullable String reason) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AuthenticationEvent(String when, String type, @Nullable String eventId, @Nullable String clientIpAddress,
                                      @Nullable String serverIpAddress, @Nullable String userAgent, @Nullable String geoAddress,
                                      @Nullable String geoLatitude, @Nullable String geoLongitude, @Nullable String tenant,
                                      @Nullable BigDecimal riskScore, @Nullable Double riskThreshold,
                                      @Nullable List<CasAuthenticationRiskTools.CalculatorScore> riskCalculators) {
    }
}
