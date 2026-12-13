package org.apereo.cas.mcp.tools;

import module java.base;
import org.apereo.cas.consent.ConsentRepository;
import org.apereo.cas.mcp.CasMcpTenantAware;
import org.apereo.cas.mcp.CasMcpTenants;
import org.apereo.cas.util.function.FunctionUtils;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.prepost.PreAuthorize;

/**
 * This is {@link CasConsentAdministrationTools}, available when attribute consent is included in the build and the
 * {@code mcp-write} feature is turned on.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@RequiredArgsConstructor
public class CasConsentAdministrationTools {
    private final ObjectProvider<ConsentRepository> consentRepository;

    /**
     * Revoke the attribute consent decisions of a person. Within a tenant, only the decisions made in that tenant are
     * revoked, one by one.
     *
     * @param username   the username
     * @param decisionId the id of a single decision, optional
     * @param exchange the MCP exchange, to ask the person at the MCP client to confirm
     * @return the number of revoked decisions
     */
    @McpTool(description = "Revoke the attribute consent decisions of a person, or a single decision given its id from "
        + "findConsentDecisions, so CAS asks the person for consent again at the next login to those applications.",
        title = "Revoke Consent Decisions",
        generateOutputSchema = true,
        annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
            idempotentHint = true, openWorldHint = false))
    @PreAuthorize("hasRole('MCP_OPERATOR')")
    @CasMcpTenantAware
    public RevokedConsentDecisions revokeConsentDecisions(
        @McpToolParam(description = "The username (principal id) of the person")
        final String username,
        @McpToolParam(description = "Only revoke the decision with this id, as returned by findConsentDecisions", required = false)
        @Nullable final Long decisionId,
        @Nullable final McpSyncServerExchange exchange) {
        val repository = consentRepository.getIfAvailable();
        if (repository == null) {
            return new RevokedConsentDecisions(username, 0, "Attribute consent is not configured");
        }
        val tenant = CasMcpTenants.currentTenant();
        val inTenant = CasMcpTenants.scope();
        if (decisionId != null) {
            val id = decisionId.longValue();
            val withinTenant = tenant == null || repository.findConsentDecisions(username).stream()
                .anyMatch(decision -> decision.getId() == id && inTenant.test(decision.getTenant()));
            val deleted = withinTenant && FunctionUtils.doUnchecked(() -> repository.deleteConsentDecision(id, username));
            return new RevokedConsentDecisions(username, deleted ? 1 : 0,
                deleted ? null : "No consent decision of the person has this id");
        }
        if (tenant != null) {
            val decisions = repository.findConsentDecisions(username).stream()
                .filter(decision -> inTenant.test(decision.getTenant()))
                .toList();
            decisions.forEach(decision -> FunctionUtils.doUnchecked(() -> repository.deleteConsentDecision(decision.getId(), username)));
            return new RevokedConsentDecisions(username, decisions.size(), null);
        }
        val decisions = repository.findConsentDecisions(username).size();
        FunctionUtils.doUnchecked(() -> repository.deleteConsentDecisions(username));
        return new RevokedConsentDecisions(username, decisions, null);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RevokedConsentDecisions(String username, int revoked, @Nullable String reason) {
    }
}
