package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.CasProtocolConstants;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.support.Beans;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionHandlerInterceptor;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.ToString;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apereo.inspektr.audit.AuditActionContext;
import org.apereo.inspektr.common.spi.PrincipalResolver;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.http.HttpStatus;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Abstract implementation of the handler that has all of the logic.  Encapsulates the logic in case we get it wrong!
 *
 * @author Scott Battaglia
 * @since 3.3.5
 */
@Slf4j
@ToString
@Getter
@RequiredArgsConstructor(access = AccessLevel.PROTECTED)
public abstract class AbstractThrottledSubmissionHandlerInterceptorAdapter
    implements ThrottledSubmissionHandlerInterceptor, InitializingBean {

    /**
     * Throttled login attempt action code used to tag the attempt in audit records.
     */
    public static final String ACTION_THROTTLED_LOGIN_ATTEMPT = "THROTTLED_LOGIN_ATTEMPT";

    private final ThrottledSubmissionHandlerConfigurationContext configurationContext;

    private double thresholdRate = -1;

    /**
     * Refuse a failure throttling configuration that defines only one of the threshold and its range: such a
     * configuration used to throttle after a single failure, and silently turning it off would drop protection a
     * deployment may rely on. Both or neither must be positive.
     *
     * @param casProperties the CAS properties
     */
    public static void verifyFailureThrottlingSettings(final CasConfigurationProperties casProperties) {
        val failure = casProperties.getAuthn().getThrottle().getFailure();
        if ((failure.getThreshold() > 0) != (failure.getRangeSeconds() > 0)) {
            throw new IllegalStateException(("Throttling of failed authentication attempts needs both "
                + "cas.authn.throttle.failure.threshold and cas.authn.throttle.failure.range-seconds to be positive, "
                + "but they are [%s] and [%s]. Define both, or neither to turn it off.")
                .formatted(failure.getThreshold(), failure.getRangeSeconds()));
        }
    }

    @Override
    public void afterPropertiesSet() {
        verifyFailureThrottlingSettings(getConfigurationContext().getCasProperties());
        val throttle = getConfigurationContext().getCasProperties().getAuthn().getThrottle().getFailure();
        this.thresholdRate = isFailureThrottlingEnabled() ? (double) throttle.getThreshold() / throttle.getRangeSeconds() : -1;
        LOGGER.trace("Calculated threshold rate as [{}]", this.thresholdRate);
    }

    /**
     * Whether failed attempts are tracked and throttled: only when both the failure threshold and its range are
     * positive. Otherwise only capacity throttling, if any, applies.
     *
     * @return true if failure throttling is enabled
     */
    protected boolean isFailureThrottlingEnabled() {
        val throttle = getConfigurationContext().getCasProperties().getAuthn().getThrottle().getFailure();
        return throttle.getThreshold() > 0 && throttle.getRangeSeconds() > 0;
    }

    @Override
    public final boolean preHandle(final @NonNull HttpServletRequest request,
                                   final @NonNull HttpServletResponse response,
                                   final @NonNull Object handler) {
        if (isRequestIgnoredForThrottling(request, response)) {
            LOGGER.trace("Letting the request through without throttling; No request filters support it");
            return true;
        }

        val capacityExceeded = throttleRequest(request, response);
        val throttled = capacityExceeded || (isFailureThrottlingEnabled() && exceedsThreshold(request));
        if (throttled) {
            if (capacityExceeded) {
                LOGGER.warn("Throttling submission from [{}]: the capacity for authentication requests is used up", getClientIpAddress(request));
            } else {
                LOGGER.warn("Throttling submission from [{}]: authentication failures exceed the threshold rate [{}]",
                    getClientIpAddress(request), this.thresholdRate);
            }
            recordThrottle(request);
            updateThrottledSubmission(request);
            return configurationContext.getThrottledRequestResponseHandler().handle(request, response);
        }
        return true;
    }

    @Override
    public void afterCompletion(final @NonNull HttpServletRequest request, final @NonNull HttpServletResponse response,
                                final @NonNull Object handler, final Exception e) {
        if (isRequestIgnoredForThrottling(request, response)) {
            LOGGER.trace("Skipping authentication throttling for requests; no filters support it.");
            return;
        }
        if (isFailureThrottlingEnabled() && shouldResponseBeRecordedAsFailure(request, response)) {
            LOGGER.debug("Recording submission failure for request URI [{}]", request.getRequestURI());
            recordSubmissionFailure(request);
        } else {
            LOGGER.trace("Skipping to record submission failure for [{}] with response status [{}]",
                request.getRequestURI(), response.getStatus());
        }
    }

    protected boolean throttleRequest(final HttpServletRequest request, final HttpServletResponse response) {
        val executor = configurationContext.getThrottledRequestExecutor();
        return executor != null && executor.throttle(request, response);
    }

    protected boolean shouldResponseBeRecordedAsFailure(final HttpServletRequest request, final HttpServletResponse response) {
        return response.getStatus() == HttpStatus.UNAUTHORIZED.value()
            || ThrottledSubmissionHandlerInterceptor.isAuthenticationFailure(request);
    }

    /**
     * Record the throttled attempt in the audit trail.
     *
     * @param request the request
     */
    protected void recordThrottle(final HttpServletRequest request) {
        recordAuditAction(request, ACTION_THROTTLED_LOGIN_ATTEMPT);
    }

    /**
     * The client address the throttle keys on, which is the address resolved for the request
     * (honoring the configured client address header) rather than the address of the last proxy,
     * with whitespace collapsed so that it stays on one line in logs.
     *
     * @param request the request
     * @return the client address
     */
    protected String getClientIpAddress(final HttpServletRequest request) {
        val clientInfo = ClientInfoHolder.getClientInfo();
        return StringUtils.normalizeSpace(clientInfo != null && StringUtils.isNotBlank(clientInfo.getClientIpAddress())
            ? clientInfo.getClientIpAddress()
            : request.getRemoteAddr());
    }

    /**
     * The username the throttle keys on: for a request starting the login flow with HTTP Basic credentials,
     * which Basic authentication checks there, the username of those credentials; otherwise the configured
     * username parameter. The username is normalized as LDAP string preparation does (RFC 4518), keeping its case;
     * the key folds it further, see {@link ThrottledRequestFilter#foldUsername(String)}.
     *
     * @param request the request
     * @return the username, or null if there is none
     */
    protected @Nullable String getUsernameParameterFromRequest(final HttpServletRequest request) {
        val throttle = getConfigurationContext().getCasProperties().getAuthn().getThrottle().getCore();
        val basicUsername = ThrottledRequestFilter.getBasicLoginUsername(request);
        return ThrottledRequestFilter.normalizeUsername(basicUsername != null
            ? basicUsername
            : request.getParameter(StringUtils.defaultIfBlank(throttle.getUsernameParameter(), "username")));
    }

    protected void recordAuditAction(final HttpServletRequest request, final String actionName) {
        val userToUse = StringUtils.defaultIfBlank(getUsernameParameterFromRequest(request), PrincipalResolver.UNKNOWN_USER);
        val clientInfo = ClientInfoHolder.getClientInfo();
        val throttle = getConfigurationContext().getCasProperties().getAuthn().getThrottle().getCore();
        val resource = StringUtils.defaultIfBlank(request.getParameter(CasProtocolConstants.PARAMETER_SERVICE), "N/A");
        val context = new AuditActionContext(
            userToUse,
            resource,
            actionName,
            throttle.getAppCode(),
            LocalDateTime.now(ZoneOffset.UTC),
            clientInfo);
        LOGGER.debug("Recording throttled audit action [{}]", context);
        configurationContext.getAuditTrailExecutionPlan().record(context);
    }

    private boolean isRequestIgnoredForThrottling(final HttpServletRequest request, final HttpServletResponse response) {
        val plan = configurationContext.getAuthenticationThrottlingExecutionPlan().getObject();
        return !plan.getAuthenticationThrottleFilter().supports(request, response);
    }

    /**
     * Lock the key of the request's submission for the throttle window, unless a lock is still open for it. The store
     * locks the key's current record in one operation, so that a failure another request records at the same time is
     * neither lost nor able to lift the lock, and replaces the record rather than changing the object it may have
     * handed out to other requests and listings. The locked record replaces the submission on the request.
     *
     * @param request the request
     * @return the locked record when this request locked the key, or null when it did not
     */
    protected @Nullable ThrottledSubmission updateThrottledSubmission(final HttpServletRequest request) {
        val duration = Beans.newDuration(getConfigurationContext().getCasProperties()
            .getAuthn().getThrottle().getFailure().getThrottleWindowSeconds());
        val expiration = ZonedDateTime.now(Clock.systemUTC()).plusSeconds(duration.toSeconds());
        val submission = (ThrottledSubmission) request.getAttribute(ThrottledSubmission.class.getSimpleName());
        if (submission == null || submission.isStillInExpirationWindow()) {
            return null;
        }
        val locked = getConfigurationContext().getThrottledSubmissionStore().lock(submission, expiration);
        if (locked != null) {
            LOGGER.debug("Updated throttled submission's expiration date: [{}]", locked);
            request.setAttribute(ThrottledSubmission.class.getSimpleName(), locked);
        }
        return locked;
    }
}
