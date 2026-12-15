package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.web.BaseCasRestActuatorEndpoint;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionHandlerInterceptor;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.endpoint.Access;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * This is {@link ThrottledSubmissionHandlerEndpoint}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@Endpoint(id = "throttles", defaultAccess = Access.NONE)
public class ThrottledSubmissionHandlerEndpoint extends BaseCasRestActuatorEndpoint {

    private final ObjectProvider<AuthenticationThrottlingExecutionPlan> authenticationThrottlingExecutionPlan;
    private final ObjectProvider<ThrottledSubmissionsStore<ThrottledSubmission>> throttledSubmissionsStore;

    public ThrottledSubmissionHandlerEndpoint(final CasConfigurationProperties casProperties,
                                              final ConfigurableApplicationContext applicationContext,
                                              final ObjectProvider<AuthenticationThrottlingExecutionPlan> executionPlan,
                                              final ObjectProvider<ThrottledSubmissionsStore<ThrottledSubmission>> throttledSubmissionsStore) {
        super(casProperties, applicationContext);
        this.authenticationThrottlingExecutionPlan = executionPlan;
        this.throttledSubmissionsStore = throttledSubmissionsStore;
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
        val entries = throttledSubmissionsStore.getObject().entries();
        val matcher = ThrottledRequestFilter.usernameMatcher(username);
        return entries
            .filter(submission -> StringUtils.isBlank(username) || matcher.test(submission.getUsername()))
            .toList();
    }
    
    /**
     * Remove the throttled authentication records of a username or by key, or release or clear the throttled
     * interceptors as necessary. A username unlocks that user: every record submitted for it, matched the way
     * throttling matches usernames, regardless of case, accents and spacing, is removed, and how many were removed is answered.
     *
     * @param clear    whether to clear the records rather than release them, when neither a username nor a key is given
     * @param key      the key of the record to remove
     * @param username the username whose records are removed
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
        @RequestParam(value = "username", required = false) final String username) {
        if (StringUtils.isNotBlank(username)) {
            val store = throttledSubmissionsStore.getObject();
            val matcher = ThrottledRequestFilter.usernameMatcher(username);
            val keys = store.entries()
                .filter(submission -> matcher.test(submission.getUsername()))
                .map(ThrottledSubmission::getKey)
                .toList();
            keys.forEach(store::remove);
            return ResponseEntity.ok(Map.of("removed", keys.size()));
        }
        if (StringUtils.isNotBlank(key)) {
            throttledSubmissionsStore.getObject().remove(key);
        } else {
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
        }
        return ResponseEntity.ok().build();
    }
}
