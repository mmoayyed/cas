package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.util.LoggingUtils;
import org.apereo.cas.web.support.InMemoryThrottledSubmissionHandlerInterceptor;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionReceiver;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Implementation of a {@link InMemoryThrottledSubmissionHandlerInterceptor} that keeps track of a mapping
 * of IP Addresses to number of failures to authenticate.
 * This class relies on an external configuration to clean it up.
 * It ignores the threshold data in the parent class.
 *
 * @author Scott Battaglia
 * @since 3.0.0
 */
@Slf4j
public abstract class AbstractInMemoryThrottledSubmissionHandlerInterceptorAdapter
    extends AbstractThrottledSubmissionHandlerInterceptorAdapter
    implements InMemoryThrottledSubmissionHandlerInterceptor {

    private final List<ThrottledSubmissionReceiver> throttledSubmissionReceivers;

    protected AbstractInMemoryThrottledSubmissionHandlerInterceptorAdapter(
        final ThrottledSubmissionHandlerConfigurationContext configurationContext) {
        super(configurationContext);

        throttledSubmissionReceivers = new ArrayList<>(getConfigurationContext().getApplicationContext()
            .getBeansOfType(ThrottledSubmissionReceiver.class).values());
        AnnotationAwareOrderComparator.sort(throttledSubmissionReceivers);
    }

    /**
     * Record the failure as the key's last failure. A lock that is still open for the key is kept, so that a request
     * that started before the key was locked does not lift the lock when it fails.
     *
     * @param request the request
     */
    @Override
    public void recordSubmissionFailure(final HttpServletRequest request) {
        val key = constructKey(request);
        val store = getConfigurationContext().getThrottledSubmissionStore();
        val existing = store.get(key);
        val submission = ThrottledSubmission
            .builder()
            .id(UUID.randomUUID().toString())
            .key(key)
            .username(getUsernameParameterFromRequest(request))
            .clientIpAddress(getClientIpAddress(request))
            .expiration(existing != null && existing.isStillInExpirationWindow() ? existing.getExpiration() : null)
            .build();
        LOGGER.debug("Recording submission failure entry [{}]", submission);
        store.put(submission);
    }

    /**
     * Determine whether the request is throttled, reading the key's submission from the store once: a submission
     * that the cleaner removes in the meantime counts as none rather than failing the request.
     *
     * @param request the request
     * @return true if the request is throttled
     */
    @Override
    public boolean exceedsThreshold(final HttpServletRequest request) {
        val key = constructKey(request);
        LOGGER.trace("Throttling threshold key is [{}] with calculated threshold [{}]", key, getThresholdRate());
        val store = getConfigurationContext().getThrottledSubmissionStore();
        val submission = store.get(key);
        if (submission == null) {
            return false;
        }
        LOGGER.trace("Found existing throttled submission [{}] for key [{}]", submission, key);
        if (!submission.hasExpiredAlready()) {
            LOGGER.warn("Throttled submission [{}] remains throttled; submission expires at [{}]",
                StringUtils.normalizeSpace(key), submission.getExpiration());
            request.setAttribute(ThrottledSubmission.class.getSimpleName(), submission);
            return true;
        }
        if (store.exceedsThreshold(key, getThresholdRate())) {
            request.setAttribute(ThrottledSubmission.class.getSimpleName(), submission);
            return true;
        }
        return false;
    }

    /**
     * Store the throttle on the submission, then hand the submission to the receivers if a failure has just turned
     * into a throttle, which is when neither the submission the request checked nor the one stored now carries an
     * expiration yet: a concurrent request that read the same failure and throttled it first has already handed it
     * over. The submission is never changed in place; the store gets a throttled copy. The expiration is stored before the
     * receivers run, so that requests arriving while a receiver is slow see the throttle and do not hand the
     * submission over again. A submission that stays throttled, or a request throttled for capacity rather than for
     * failures, is not handed over. A receiver that fails is logged, and the other receivers still run and the request
     * is still throttled.
     *
     * @param request the request
     */
    @Override
    protected void updateThrottledSubmission(final HttpServletRequest request) {
        val checked = (ThrottledSubmission) request.getAttribute(ThrottledSubmission.class.getSimpleName());
        val firstThrottle = checked != null && checked.getExpiration() == null
            && Optional.ofNullable(getConfigurationContext().getThrottledSubmissionStore().get(checked.getKey()))
                .map(ThrottledSubmission::getExpiration)
                .isEmpty();
        super.updateThrottledSubmission(request);
        if (firstThrottle) {
            val submission = (ThrottledSubmission) request.getAttribute(ThrottledSubmission.class.getSimpleName());
            throttledSubmissionReceivers.forEach(receiver -> {
                try {
                    receiver.receive(submission);
                } catch (final Exception e) {
                    LoggingUtils.error(LOGGER, e);
                }
            });
        }
    }

    @Override
    public void release() {
        try {
            LOGGER.debug("Releasing throttled submissions...");
            getConfigurationContext().getThrottledSubmissionStore().release(getThresholdRate());
        } finally {
            LOGGER.debug("Done releasing throttled entries.");
        }
    }

    @Override
    public void clear() {
        getConfigurationContext().getThrottledSubmissionStore().clear();
    }
}
