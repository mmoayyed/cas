package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.CasProtocolConstants;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.support.Beans;
import org.apereo.cas.util.DateTimeUtils;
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
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.jspecify.annotations.NonNull;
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

    private static final double NUMBER_OF_MILLISECONDS_IN_SECOND = 1000.0;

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

    protected void recordThrottle(final HttpServletRequest request) {
    }

    protected boolean calculateFailureThresholdRateAndCompare(final List<? extends ThrottledSubmission> failures) {
        if (failures.size() >= 2) {
            val lastTime = DateTimeUtils.dateOf(failures.getFirst().getValue()).getTime();
            val secondToLastTime = DateTimeUtils.dateOf(failures.get(1).getValue()).getTime();
            val difference = lastTime - secondToLastTime;
            val rate = NUMBER_OF_MILLISECONDS_IN_SECOND / difference;
            LOGGER.debug("Last attempt was at [{}] and the one before that was at [{}]. Difference is [{}] calculated as rate of [{}]",
                lastTime, secondToLastTime, difference, rate);
            if (rate > getThresholdRate()) {
                LOGGER.warn("Authentication throttling rate [{}] exceeds the defined threshold [{}]", rate, getThresholdRate());
                return true;
            }
        }
        return false;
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

    protected String getUsernameParameterFromRequest(final HttpServletRequest request) {
        val throttle = getConfigurationContext().getCasProperties().getAuthn().getThrottle().getCore();
        return request.getParameter(StringUtils.defaultIfBlank(throttle.getUsernameParameter(), "username"));
    }

    protected LocalDateTime getFailureInRangeCutOffDate() {
        val throttle = getConfigurationContext().getCasProperties().getAuthn().getThrottle().getFailure();
        return LocalDateTime.now(ZoneOffset.UTC).minusSeconds(throttle.getRangeSeconds());
    }

    protected void recordAuditAction(final HttpServletRequest request, final String actionName) {
        val userToUse = getUsernameParameterFromRequest(request);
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
        val plan = configurationContext.getApplicationContext().getBean(AuthenticationThrottlingExecutionPlan.class);
        return !plan.getAuthenticationThrottleFilter().supports(request, response);
    }

    protected ThrottledSubmission toThrottledSubmission(
        final AuditActionContext context) {
        return ThrottledSubmission.builder()
            .key(UUID.randomUUID().toString())
            .value(context.getWhenActionWasPerformed().atZone(ZoneOffset.UTC))
            .build();
    }

    protected void updateThrottledSubmission(final HttpServletRequest request) {
        val duration = Beans.newDuration(getConfigurationContext().getCasProperties()
            .getAuthn().getThrottle().getFailure().getThrottleWindowSeconds());
        val expiration = ZonedDateTime.now(Clock.systemUTC()).plusSeconds(duration.toSeconds());
        val submission = (ThrottledSubmission) request.getAttribute(ThrottledSubmission.class.getSimpleName());
        if (submission != null && !submission.isStillInExpirationWindow()) {
            submission.setExpiration(expiration);
            LOGGER.debug("Updated throttled submission's expiration date: [{}]", submission);
            getConfigurationContext().getThrottledSubmissionStore().put(submission);
        }
    }
}
