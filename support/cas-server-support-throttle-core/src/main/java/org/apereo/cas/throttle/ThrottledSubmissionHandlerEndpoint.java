package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.audit.AuditTrailExecutionPlan;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.web.BaseCasRestActuatorEndpoint;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionHandlerInterceptor;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import io.micrometer.core.instrument.MeterRegistry;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apereo.inspektr.audit.AuditActionContext;
import org.apereo.inspektr.common.spi.PrincipalResolver;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.endpoint.Access;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import jakarta.servlet.http.HttpServletRequest;

/**
 * This is {@link ThrottledSubmissionHandlerEndpoint}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@Slf4j
@Endpoint(id = "throttles", defaultAccess = Access.NONE)
public class ThrottledSubmissionHandlerEndpoint extends BaseCasRestActuatorEndpoint {
    /**
     * Audit action of throttled records removed, released or cleared through this endpoint.
     */
    public static final String ACTION_THROTTLED_LOGIN_RELEASE = "THROTTLED_LOGIN_RELEASE";

    private static final int MAX_AUDITED_VALUE_LENGTH = 256;

    private final ObjectProvider<AuthenticationThrottlingExecutionPlan> authenticationThrottlingExecutionPlan;
    private final ObjectProvider<ThrottledSubmissionsStore<ThrottledSubmission>> throttledSubmissionsStore;
    private final ObjectProvider<AuditTrailExecutionPlan> auditTrailExecutionPlan;
    private final ObjectProvider<MeterRegistry> meterRegistry;

    public ThrottledSubmissionHandlerEndpoint(final CasConfigurationProperties casProperties,
                                              final ConfigurableApplicationContext applicationContext,
                                              final ObjectProvider<AuthenticationThrottlingExecutionPlan> executionPlan,
                                              final ObjectProvider<ThrottledSubmissionsStore<ThrottledSubmission>> throttledSubmissionsStore,
                                              final ObjectProvider<AuditTrailExecutionPlan> auditTrailExecutionPlan,
                                              final ObjectProvider<MeterRegistry> meterRegistry) {
        super(casProperties, applicationContext);
        this.authenticationThrottlingExecutionPlan = executionPlan;
        this.throttledSubmissionsStore = throttledSubmissionsStore;
        this.auditTrailExecutionPlan = auditTrailExecutionPlan;
        this.meterRegistry = meterRegistry;
    }

    /**
     * Get throttled authentication records, all of them or only those submitted for one username.
     * The username is matched the way throttling matches usernames, regardless of case, accents and spacing.
     *
     * @param username the username whose records are returned; blank returns every record
     * @return the records
     */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Get throttled authentication records, optionally only those of a username",
        parameters = @Parameter(name = "username", required = false,
            description = "Return only the records submitted for this username, matched the way throttling matches usernames, regardless of case, accents and spacing"))
    public List<ThrottledSubmission> getRecords(@RequestParam(value = "username", required = false) final String username) {
        val store = throttledSubmissionsStore.getObject();
        if (StringUtils.isBlank(username)) {
            return store.entries().toList();
        }
        return Optional.ofNullable(ThrottledRequestFilter.usernameKey(username))
            .map(usernameKey -> store.find(usernameKey, null).toList())
            .orElseGet(List::of);
    }
    
    /**
     * Remove the throttled authentication records of a username or by key, or release or clear the throttled
     * interceptors as necessary. A username unlocks that user: every record submitted for it, matched the way
     * throttling matches usernames, regardless of case, accents and spacing, is removed, and how many were removed is answered.
     * Every removal, release or clearing is recorded in the audit trail under {@value #ACTION_THROTTLED_LOGIN_RELEASE},
     * with the user that called the endpoint and what was removed, and the records an administrator removed are counted
     * in the metrics of authentication throttling; records a release removes are counted as the cleanup's.
     *
     * @param clear    whether to clear the records rather than release them, when neither a username nor a key is given
     * @param key      the key of the record to remove
     * @param username the username whose records are removed
     * @param request  the request
     * @return the number of records removed for the username, or nothing
     */
    @DeleteMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Clean or release all throttled interceptors, remove a throttled authentication record by key, or remove the records of a username",
            parameters = { @Parameter(name = "clear", required = false, description = "Whether to clear/remove the records or simply release them"),
                           @Parameter(name = "key", required = false, description = "Selected key for removal"),
                           @Parameter(name = "username", required = false,
                               description = "Remove every record submitted for this username, matched the way throttling matches usernames, regardless of case, accents and spacing")})
    public ResponseEntity<Map<String, Integer>> deleteByKeyOrRelease(
        @RequestParam(value = "clear", required = false) final boolean clear,
        @RequestParam(value = "key", required = false) final String key,
        @RequestParam(value = "username", required = false) final String username,
        final HttpServletRequest request) {
        if (StringUtils.isNotBlank(username)) {
            val removed = (int) Optional.ofNullable(ThrottledRequestFilter.usernameKey(username))
                .map(usernameKey -> throttledSubmissionsStore.getObject().removeAll(usernameKey, null))
                .orElse(0L)
                .longValue();
            recordRelease(request, "username=%s, removed=%s".formatted(auditedValue(username), removed));
            countAdministrativeRelease(removed);
            return ResponseEntity.ok(Map.of("removed", removed));
        }
        if (StringUtils.isNotBlank(key)) {
            val store = throttledSubmissionsStore.getObject();
            val existed = store.contains(key);
            store.remove(key);
            recordRelease(request, "key=" + auditedValue(key));
            countAdministrativeRelease(existed ? 1 : 0);
        } else {
            val cleared = clear ? throttledSubmissionsStore.getObject().count() : 0;
            val interceptors = authenticationThrottlingExecutionPlan.getObject().getAuthenticationThrottleInterceptors();
            interceptors
                .stream()
                .filter(ThrottledSubmissionHandlerInterceptor.class::isInstance)
                .map(ThrottledSubmissionHandlerInterceptor.class::cast)
                .forEach(interceptor -> {
                    if (clear) {
                        interceptor.clear();
                    } else {
                        interceptor.release();
                    }
                });
            recordRelease(request, clear ? "cleared all records" : "released records that no longer throttle");
            countAdministrativeRelease(cleared);
        }
        return ResponseEntity.ok().build();
    }

    private void countAdministrativeRelease(final long removed) {
        AuthenticationThrottlingMetrics.increment(meterRegistry, AuthenticationThrottlingMetrics.RELEASED, removed, "source", "admin");
    }

    private void recordRelease(final HttpServletRequest request, final String resource) {
        auditTrailExecutionPlan.ifAvailable(plan -> {
            val administrator = Optional.ofNullable(request.getUserPrincipal())
                .map(Principal::getName)
                .filter(StringUtils::isNotBlank)
                .orElse(PrincipalResolver.UNKNOWN_USER);
            val clientInfo = Objects.requireNonNullElseGet(ClientInfoHolder.getClientInfo(), () -> ClientInfo.from(request));
            val context = new AuditActionContext(administrator, resource, ACTION_THROTTLED_LOGIN_RELEASE,
                casProperties.getAuthn().getThrottle().getCore().getAppCode(), LocalDateTime.now(ZoneOffset.UTC), clientInfo);
            LOGGER.info("Throttled records released by [{}]: [{}]", administrator, resource);
            plan.record(context);
        });
    }

    private static String auditedValue(final String value) {
        return StringUtils.abbreviate(StringUtils.normalizeSpace(value), MAX_AUDITED_VALUE_LENGTH);
    }
}
