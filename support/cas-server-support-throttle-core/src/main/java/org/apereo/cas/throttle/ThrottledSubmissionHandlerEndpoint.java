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
import org.jspecify.annotations.Nullable;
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

    /**
     * Response header that tells how many records match a listing, of which at most the limit are returned.
     */
    public static final String TOTAL_COUNT_HEADER = "X-Total-Count";

    /**
     * How many records a listing returns unless asked for another number.
     */
    public static final String DEFAULT_LIMIT = "1000";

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
     * Get throttled authentication records, all of them or only those submitted for one username, from one client
     * address, or both. The username is matched the way throttling matches usernames, regardless of case, accents and
     * spacing, and the client address as recorded. At most the limit of records are returned, in no particular order,
     * so that a store with many records is not sent whole to every caller that polls it; the
     * {@value #TOTAL_COUNT_HEADER} header tells how many records match, and a limit of zero returns only that count.
     *
     * @param username the username whose records are returned; blank matches any
     * @param address  the client address whose records are returned; blank matches any
     * @param limit    how many records to return at most
     * @return the records, with the number of matching records as a header, or a bad request for a negative limit
     */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Get throttled authentication records, optionally only those of a username or a client address",
        parameters = {@Parameter(name = "username", required = false,
            description = "Return only the records submitted for this username, matched the way throttling matches usernames, regardless of case, accents and spacing"),
                      @Parameter(name = "address", required = false, description = "Return only the records submitted from this client IP address"),
                      @Parameter(name = "limit", required = false,
                          description = "Return at most this many records, " + DEFAULT_LIMIT + " unless given; the " + TOTAL_COUNT_HEADER
                              + " response header tells how many records match")})
    public ResponseEntity<List<ThrottledSubmission>> getRecords(
        @RequestParam(value = "username", required = false) final String username,
        @RequestParam(value = "address", required = false) final String address,
        @RequestParam(value = "limit", required = false, defaultValue = DEFAULT_LIMIT) final int limit) {
        if (limit < 0) {
            return ResponseEntity.badRequest().build();
        }
        val store = throttledSubmissionsStore.getObject();
        val clientIpAddress = toClientIpAddress(address);
        if (StringUtils.isBlank(username) && clientIpAddress == null) {
            val total = store.count();
            val records = store.entries(limit).toList();
            return listed(records, Math.max(total, records.size()));
        }
        val records = isUnmatchableUsername(username) ? List.<ThrottledSubmission>of() : store.find(toUsernameKey(username), clientIpAddress).toList();
        return listed(records.stream().limit(limit).toList(), records.size());
    }

    private static ResponseEntity<List<ThrottledSubmission>> listed(final List<ThrottledSubmission> records, final long total) {
        return ResponseEntity.ok().header(TOTAL_COUNT_HEADER, String.valueOf(total)).body(records);
    }

    /**
     * Remove the throttled authentication records of a username, of a client address or by key, or release or clear the
     * throttled interceptors as necessary. A username unlocks that user: every record submitted for it, matched the way
     * throttling matches usernames, regardless of case, accents and spacing, is removed, and how many were removed is
     * answered. A client address unlocks that address the same way, every record submitted from it, as recorded, and
     * both together remove only the records of the username from that address. The count of a username from every
     * client address is kept by itself, and is removed by the username only.
     * Every removal, release or clearing is recorded in the audit trail under {@value #ACTION_THROTTLED_LOGIN_RELEASE},
     * with the user that called the endpoint and what was removed, and the records an administrator removed are counted
     * in the metrics of authentication throttling; records a release removes are counted as the cleanup's.
     *
     * @param clear    whether to clear the records rather than release them, when neither a username nor a key is given
     * @param key      the key of the record to remove
     * @param username the username whose records are removed
     * @param address  the client address whose records are removed
     * @param request  the request
     * @return the number of records removed for the username or the client address, or nothing
     */
    @DeleteMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Clean or release all throttled interceptors, remove a throttled authentication record by key, or remove the records of a username or a client address",
            parameters = { @Parameter(name = "clear", required = false, description = "Whether to clear/remove the records or simply release them"),
                           @Parameter(name = "key", required = false, description = "Selected key for removal"),
                           @Parameter(name = "username", required = false,
                               description = "Remove every record submitted for this username, matched the way throttling matches usernames, regardless of case, accents and spacing"),
                           @Parameter(name = "address", required = false, description = "Remove every record submitted from this client IP address")})
    public ResponseEntity<Map<String, Integer>> deleteByKeyOrRelease(
        @RequestParam(value = "clear", required = false) final boolean clear,
        @RequestParam(value = "key", required = false) final String key,
        @RequestParam(value = "username", required = false) final String username,
        @RequestParam(value = "address", required = false) final String address,
        final HttpServletRequest request) {
        val clientIpAddress = toClientIpAddress(address);
        if (StringUtils.isNotBlank(username) || clientIpAddress != null) {
            val removed = isUnmatchableUsername(username)
                ? 0
                : (int) throttledSubmissionsStore.getObject().removeAll(toUsernameKey(username), clientIpAddress);
            val criteria = Stream.of(
                    Optional.ofNullable(username).filter(StringUtils::isNotBlank).map(value -> "username=" + auditedValue(value)),
                    Optional.ofNullable(clientIpAddress).map(value -> "address=" + auditedValue(value)))
                .flatMap(Optional::stream)
                .collect(Collectors.joining(", "));
            recordRelease(request, "%s, removed=%s".formatted(criteria, removed));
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

    /**
     * The username as throttling compares usernames, or nothing to match any username when none is given.
     *
     * @param username the username, if any
     * @return the username key, if any
     */
    private static @Nullable String toUsernameKey(final @Nullable String username) {
        return StringUtils.isBlank(username) ? null : ThrottledRequestFilter.usernameKey(username);
    }

    /**
     * Whether a username is given that throttling reduces to nothing, such as one of spaces and control characters
     * only, which then matches no record rather than every record.
     *
     * @param username the username, if any
     * @return true or false
     */
    private static boolean isUnmatchableUsername(final @Nullable String username) {
        return StringUtils.isNotBlank(username) && toUsernameKey(username) == null;
    }

    /**
     * The client address to match records by, with its whitespace collapsed, or nothing to match any address.
     *
     * @param address the client address, if any
     * @return the client address, if any
     */
    private static @Nullable String toClientIpAddress(final @Nullable String address) {
        return StringUtils.trimToNull(StringUtils.normalizeSpace(address));
    }

    private static String auditedValue(final String value) {
        return StringUtils.abbreviate(StringUtils.normalizeSpace(value), MAX_AUDITED_VALUE_LENGTH);
    }
}
