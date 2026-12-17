package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.util.LoggingUtils;
import org.apereo.cas.web.support.InMemoryThrottledSubmissionHandlerInterceptor;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionHandlerInterceptor;
import org.apereo.cas.web.support.ThrottledSubmissionReceiver;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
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
     * that started before the key was locked does not lift the lock when it fails; the store records the failure in
     * one operation, so that a lock set at the same time is kept too. The record also tells the endpoint the failure was
     * submitted to and the CAS node that recorded it.
     *
     * @param request the request
     */
    @Override
    public void recordSubmissionFailure(final HttpServletRequest request) {
        val key = constructKey(request);
        val submission = ThrottledSubmission
            .builder()
            .id(UUID.randomUUID().toString())
            .key(key)
            .username(getUsernameParameterFromRequest(request))
            .clientIpAddress(getClientIpAddress(request))
            .tenant(getTenant())
            .endpoint(toKeyComponent(request.getRequestURI()))
            .node(getConfigurationContext().getCasProperties().getHost().getName())
            .build();
        LOGGER.debug("Recording submission failure entry [{}]", submission);
        getConfigurationContext().getThrottledSubmissionStore().recordFailure(submission);
    }

    /**
     * Clear the failures of the request's key after a successful authentication, so that earlier failures no longer
     * count toward the threshold, but only when the key names the user who authenticated: the request's username must
     * match, as throttling compares usernames, one that the authentication established. A key of the client address
     * alone, as for multifactor token submissions, is shared by everyone at that address and is never cleared, and
     * neither is a key whose lock window is still open.
     *
     * @param request the request
     */
    @Override
    public void recordSubmissionSuccess(final HttpServletRequest request) {
        val usernameKey = ThrottledRequestFilter.usernameKey(getUsernameParameterFromRequest(request));
        val authenticated = ThrottledSubmissionHandlerInterceptor.getAuthenticatedUsernames(request)
            .stream()
            .map(ThrottledRequestFilter::usernameKey)
            .anyMatch(key -> key != null && key.equals(usernameKey));
        if (usernameKey == null || !authenticated) {
            LOGGER.debug("Keeping failures after a successful authentication; the key does not name the authenticated user");
            return;
        }
        val key = constructKey(request);
        val store = getConfigurationContext().getThrottledSubmissionStore();
        Optional.ofNullable(store.get(key))
            .filter(submission -> !submission.isStillInExpirationWindow())
            .ifPresent(_ -> {
                LOGGER.debug("Removing throttled submission [{}] after a successful authentication", StringUtils.normalizeSpace(key));
                store.remove(key);
            });
    }

    /**
     * Determine whether the request is throttled, reading the key's submission from the store once: a submission
     * that the cleaner removes in the meantime counts as none rather than failing the request. The request is throttled
     * while the key's lock window is open, or while its window of failures counts as many failures as the threshold.
     *
     * @param request the request
     * @return true if the request is throttled
     */
    @Override
    public boolean exceedsThreshold(final HttpServletRequest request) {
        val key = constructKey(request);
        LOGGER.trace("Throttling threshold key is [{}] with threshold [{}]", key, getFailureThreshold());
        val store = getConfigurationContext().getThrottledSubmissionStore();
        val submission = store.get(key);
        if (submission == null) {
            return false;
        }
        LOGGER.trace("Found existing throttled submission [{}] for key [{}]", submission, key);
        if (!submission.hasExpiredAlready()) {
            LOGGER.debug("Throttled submission [{}] remains throttled; submission expires at [{}]",
                StringUtils.normalizeSpace(key), submission.getExpiration());
            request.setAttribute(ThrottledSubmission.class.getSimpleName(), submission);
            return true;
        }
        if (ThrottledSubmissionsStore.isThrottling(submission, getFailureThreshold(), getFailureRange())) {
            request.setAttribute(ThrottledSubmission.class.getSimpleName(), submission);
            return true;
        }
        return false;
    }

    /**
     * Lock the key, then hand the locked record to the receivers if this request is the one that locked it, which is
     * when failures have just turned into a throttle: a concurrent request that throttled the same failure first has
     * already handed it over. The lock is stored before the receivers run, so that requests arriving while a receiver
     * is slow see the throttle and do not hand the record over again. A key that stays locked, or a request throttled
     * for capacity rather than for failures, is not handed over. A receiver that fails is logged, and the other
     * receivers still run and the request is still throttled.
     *
     * @param request the request
     * @return the locked record when this request locked the key, or null when it did not
     */
    @Override
    protected @Nullable ThrottledSubmission updateThrottledSubmission(final HttpServletRequest request) {
        val locked = super.updateThrottledSubmission(request);
        if (locked != null) {
            throttledSubmissionReceivers.forEach(receiver -> {
                try {
                    receiver.receive(locked);
                } catch (final Exception e) {
                    LoggingUtils.error(LOGGER, e);
                }
            });
        }
        return locked;
    }

    @Override
    public void release() {
        try {
            LOGGER.debug("Releasing throttled submissions...");
            getConfigurationContext().getThrottledSubmissionStore().release();
        } finally {
            LOGGER.debug("Done releasing throttled entries.");
        }
    }

    @Override
    public void clear() {
        getConfigurationContext().getThrottledSubmissionStore().clear();
    }
}
