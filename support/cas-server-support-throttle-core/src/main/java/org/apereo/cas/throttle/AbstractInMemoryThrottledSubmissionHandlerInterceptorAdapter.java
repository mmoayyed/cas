package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.util.InetAddressUtils;
import org.apereo.cas.util.LoggingUtils;
import org.apereo.cas.web.support.InMemoryThrottledSubmissionHandlerInterceptor;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionHandlerInterceptor;
import org.apereo.cas.web.support.ThrottledSubmissionReceiver;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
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
     * submitted to and the CAS node that recorded it. A request that names a username also counts the failure for the
     * username from every client address, when that is turned on. An attempt that was counted when it was reserved is
     * not counted again. The failure counts under the username the request names only when that username is the one
     * whose username and password failed to authenticate; any other failure of a request that names a username, such as
     * a multifactor token submission whose form never checks the username, counts for the client address alone, so that
     * a username sent along with it can neither start a fresh count nor count against someone else; it counts on a key
     * of its own, which every request of the address is checked against. The attempts that the
     * request reserved and that do not count the failure are given back.
     *
     * @param request the request
     */
    @Override
    public void recordSubmissionFailure(final HttpServletRequest request) {
        val store = getConfigurationContext().getThrottledSubmissionStore();
        val reserved = getReservedSubmissions(request).stream().map(ThrottledSubmission::getKey).collect(Collectors.toSet());
        request.removeAttribute(REQUEST_ATTRIBUTE_RESERVED_SUBMISSIONS);
        val usernameKey = ThrottledRequestFilter.usernameKey(getUsernameParameterFromRequest(request));
        val confirmed = usernameKey != null && ThrottledSubmissionHandlerInterceptor.getFailedUsernames(request)
            .stream()
            .map(ThrottledRequestFilter::usernameKey)
            .anyMatch(usernameKey::equals);
        getSubmissions(request).forEach(submission -> {
            if (usernameKey == null || confirmed == StringUtils.isNotBlank(submission.getUsername())) {
                LOGGER.debug("Recording submission failure entry [{}]", submission);
                store.recordFailure(submission, reserved.contains(submission.getKey()));
                recordMetric(AuthenticationThrottlingMetrics.FAILURES, 1, "kind", getFailureKind(submission));
            } else if (reserved.contains(submission.getKey())) {
                store.giveBack(submission);
            }
        });
    }

    /**
     * The kind of a failed attempt, for the metrics of authentication throttling: {@code account} for a username from
     * every client address, {@code unconfirmed} for a client address whose requests named a username that did not fail,
     * {@code address} for a client address alone and {@code user} for a client address and username.
     *
     * @param submission the failed attempt
     * @return the kind
     */
    protected static String getFailureKind(final ThrottledSubmission submission) {
        if (AbstractThrottledSubmissionsStore.isAccountKey(submission)) {
            return "account";
        }
        if (Strings.CS.startsWith(submission.getKey(), ThrottledSubmission.UNCONFIRMED_KEY_PREFIX)) {
            return "unconfirmed";
        }
        return StringUtils.isBlank(submission.getUsername()) ? "address" : "user";
    }

    /**
     * The key of the client address alone, without the username the request names.
     *
     * @param request the request
     * @return the key
     */
    protected abstract String constructAddressKey(HttpServletRequest request);

    /**
     * Count the request's attempt as pending for its key, and for its username from every client address when that is
     * turned on, before it is made. When the failures and pending attempts of a key already reach its threshold, the
     * counts taken so far are given back and the request is throttled, without locking the key. A key of the client
     * address alone, as for multifactor token submissions, is shared by everyone behind that address, so its attempts in
     * progress are held back only at a multiple of its threshold, the address concurrency factor, rather than at the
     * threshold itself.
     *
     * @param request the request
     * @return true if the attempt may go ahead
     */
    @Override
    protected boolean reserveSubmission(final HttpServletRequest request) {
        val store = getConfigurationContext().getThrottledSubmissionStore();
        val reserved = new ArrayList<ThrottledSubmission>();
        val factor = getConfigurationContext().getCasProperties().getAuthn().getThrottle().getFailure().getAddressConcurrencyFactor();
        for (val submission : getSubmissions(request)) {
            val threshold = getFailureThreshold(submission);
            if (!store.reserve(submission, StringUtils.isBlank(submission.getUsername()) ? getConcurrencyCap(threshold, factor) : threshold)) {
                reserved.forEach(store::giveBack);
                Optional.ofNullable(store.get(submission.getKey()))
                    .ifPresent(full -> request.setAttribute(REQUEST_ATTRIBUTE_FULL_SUBMISSION, full));
                LOGGER.debug("Throttled submission [{}] counts as many attempts as its threshold",
                    StringUtils.normalizeSpace(submission.getKey()));
                return false;
            }
            reserved.add(submission);
        }
        request.setAttribute(REQUEST_ATTRIBUTE_RESERVED_SUBMISSIONS, List.copyOf(reserved));
        return true;
    }

    /**
     * How many attempts of a client address alone may be in progress at once, failed ones in the window included: the
     * threshold times the address concurrency factor, a factor below one counting as one, and at most the largest integer.
     *
     * @param threshold the failure threshold
     * @param factor    the address concurrency factor
     * @return the cap
     */
    public static int getConcurrencyCap(final int threshold, final int factor) {
        return AbstractThrottledSubmissionsStore.getConcurrencyCap(threshold, factor);
    }

    /**
     * Give back the counts of the attempts the request reserved, since it did not fail.
     *
     * @param request the request
     */
    @Override
    protected void giveBackSubmission(final HttpServletRequest request) {
        val store = getConfigurationContext().getThrottledSubmissionStore();
        getReservedSubmissions(request).forEach(store::giveBack);
        request.removeAttribute(REQUEST_ATTRIBUTE_RESERVED_SUBMISSIONS);
    }

    /**
     * The attempts of the request to count: the attempt of its key, and, when the request names a username, the attempt
     * of its client address for failures whose username was not what failed and, when counting per username is turned
     * on and the username is an account (see {@link #isAccountUsername(HttpServletRequest)}), the attempt of the username
     * from every client address. Each tells the endpoint it was submitted to and the CAS
     * node that recorded it: the configured host name of CAS, or the name of the machine when none is configured, as
     * ticket identifiers use.
     *
     * @param request the request
     * @return the attempts
     */
    protected List<ThrottledSubmission> getSubmissions(final HttpServletRequest request) {
        val username = getUsernameParameterFromRequest(request);
        val submission = ThrottledSubmission
            .builder()
            .id(UUID.randomUUID().toString())
            .key(constructKey(request))
            .username(username)
            .clientIpAddress(getClientIpAddress(request))
            .tenant(getTenant())
            .endpoint(toKeyComponent(request.getRequestURI()))
            .node(StringUtils.defaultIfBlank(getConfigurationContext().getCasProperties().getHost().getName(),
                InetAddressUtils.getCasServerHostName()))
            .build();
        if (StringUtils.isBlank(username)) {
            return List.of(submission);
        }
        val address = submission.withId(UUID.randomUUID().toString())
            .withKey(ThrottledSubmission.UNCONFIRMED_KEY_PREFIX + constructAddressKey(request))
            .withUsername(null);
        if (!isAccountThrottlingEnabled() || !isAccountUsername(request)) {
            return List.of(submission, address);
        }
        return List.of(submission, address, submission
            .withId(UUID.randomUUID().toString())
            .withKey(ThrottledSubmission.ACCOUNT_KEY_PREFIX + ThrottledRequestFilter.foldUsername(username))
            .withClientIpAddress(null));
    }

    @SuppressWarnings("unchecked")
    private static List<ThrottledSubmission> getReservedSubmissions(final HttpServletRequest request) {
        return request.getAttribute(REQUEST_ATTRIBUTE_RESERVED_SUBMISSIONS) instanceof final List<?> reserved
            ? (List<ThrottledSubmission>) reserved
            : List.of();
    }

    /**
     * Clear the failures of the request's key after a successful authentication, so that earlier failures no longer
     * count toward the threshold, but only when the key names the user who authenticated: the request's username must
     * match, as throttling compares usernames, one that the authentication established. A key of the client address
     * alone, as for multifactor token submissions, is shared by everyone at that address and is never cleared, and
     * neither is a key whose lock window is still open; the attempts the request reserved for those are given back. The
     * failures of the username from every client address are cleared the same way, and those of the request's client
     * address alone never are.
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
            giveBackSubmission(request);
            return;
        }
        val store = getConfigurationContext().getThrottledSubmissionStore();
        val reserved = getReservedSubmissions(request).stream().map(ThrottledSubmission::getKey).collect(Collectors.toSet());
        request.removeAttribute(REQUEST_ATTRIBUTE_RESERVED_SUBMISSIONS);
        getSubmissions(request).forEach(submission -> {
            val key = submission.getKey();
            val record = store.get(key);
            if (StringUtils.isNotBlank(submission.getUsername()) && record != null && !record.isStillInExpirationWindow()) {
                LOGGER.debug("Removing throttled submission [{}] after a successful authentication", StringUtils.normalizeSpace(key));
                store.remove(key);
            } else if (reserved.contains(key)) {
                store.giveBack(submission);
            }
        });
    }

    /**
     * Determine whether the request is throttled, reading each key's submission from the store once: a submission
     * that the cleaner removes in the meantime counts as none rather than failing the request. The request is throttled
     * while the lock window of its key is open, or while its window of failures counts as many failures as the threshold.
     * Every request is throttled the same way by the failures its client address counted for requests whose username was
     * not what failed, such as multifactor token submissions with a made-up username, so that a different username, or
     * none, with each such attempt escapes nothing; the failures of the address alone, which everyone behind it shares,
     * such as mistyped multifactor tokens, hold back only requests that name no username.
     *
     * @param request the request
     * @return true if the request is throttled
     */
    @Override
    public boolean exceedsThreshold(final HttpServletRequest request) {
        val store = getConfigurationContext().getThrottledSubmissionStore();
        for (val key : List.of(constructKey(request), ThrottledSubmission.UNCONFIRMED_KEY_PREFIX + constructAddressKey(request))) {
            LOGGER.trace("Throttling threshold key is [{}] with threshold [{}]", key, getFailureThreshold());
            val submission = store.get(key);
            if (submission != null && !submission.hasExpiredAlready()) {
                LOGGER.debug("Throttled submission [{}] remains throttled; submission expires at [{}]",
                    StringUtils.normalizeSpace(key), submission.getExpiration());
                request.setAttribute(ThrottledSubmission.class.getSimpleName(), submission);
                return true;
            }
            if (submission != null && ThrottledSubmissionsStore.isThrottling(submission, getFailureThreshold(), getFailureRange())) {
                request.setAttribute(ThrottledSubmission.class.getSimpleName(), submission);
                return true;
            }
        }
        return exceedsAccountThreshold(request);
    }

    /**
     * Whether the failures of the request's username from every client address throttle it: when counting per username
     * is turned on and the username's window counts as many failures as the account threshold.
     *
     * @param request the request
     * @return true if the request is throttled
     */
    protected boolean exceedsAccountThreshold(final HttpServletRequest request) {
        val store = getConfigurationContext().getThrottledSubmissionStore();
        return getSubmissions(request).stream()
            .filter(AbstractThrottledSubmissionsStore::isAccountKey)
            .map(account -> store.get(account.getKey()))
            .filter(Objects::nonNull)
            .filter(account -> ThrottledSubmissionsStore.isThrottling(account, getFailureThreshold(account), getFailureRange(account)))
            .findFirst()
            .map(account -> {
                LOGGER.debug("Failures of [{}] from every client address reached the account threshold", account.getUsername());
                request.setAttribute(REQUEST_ATTRIBUTE_ACCOUNT_SUBMISSION, account);
                return true;
            })
            .orElse(false);
    }

    /**
     * Lock the records that throttle the request, then hand each record to the receivers if this request is the one
     * that locked it, which is when failures have just turned into a throttle: a concurrent request that throttled the
     * same failure first has already handed it over. That includes the count of the request's username from every
     * client address, which is locked once per window of its failures and carries the username but no client address.
     * The lock is stored before the receivers run, so that requests arriving while a receiver is slow see the throttle
     * and do not hand the record over again. A record that stays locked, or a request throttled for capacity rather than
     * for failures, is not handed over. A receiver that fails is logged, and the other receivers still run and the
     * request is still throttled.
     *
     * @param request the request
     * @return the records this request locked, if any
     */
    @Override
    protected List<ThrottledSubmission> updateThrottledSubmission(final HttpServletRequest request) {
        val locked = super.updateThrottledSubmission(request);
        locked.forEach(lock -> {
            recordMetric(AuthenticationThrottlingMetrics.LOCKS, 1);
            throttledSubmissionReceivers.forEach(receiver -> {
                try {
                    receiver.receive(lock);
                } catch (final Exception e) {
                    LoggingUtils.error(LOGGER, e);
                }
            });
        });
        return locked;
    }

    @Override
    public void release() {
        try {
            LOGGER.debug("Releasing throttled submissions...");
            val released = getConfigurationContext().getThrottledSubmissionStore().release();
            recordMetric(AuthenticationThrottlingMetrics.RELEASED, released, "source", "cleanup");
        } finally {
            LOGGER.debug("Done releasing throttled entries.");
        }
    }

    @Override
    public void clear() {
        getConfigurationContext().getThrottledSubmissionStore().clear();
    }
}
