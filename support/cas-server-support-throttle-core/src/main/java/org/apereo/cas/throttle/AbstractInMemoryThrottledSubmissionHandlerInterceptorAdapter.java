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

    private final AuthenticatedClientAddresses authenticatedAddresses = new AuthenticatedClientAddresses();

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
     * not counted again. The failure counts under the username the request is keyed on when that username is the one
     * whose username and password failed to authenticate, or the account of a later step of a sign-in in the login
     * flow, such as a multifactor token submission or a passwordless token form, which the flow established on the
     * server (see {@link InProgressLoginFlowAuthentication}), so that guesses of a second factor or of a token count
     * against that account from every address; any other failure of a request that names a username, such as a
     * credential other than a password whose form never checks that username, counts for the client address alone, so that
     * a username sent along with it can neither start a fresh count nor count against someone else; it counts on a key
     * of its own, which every request of the address is checked against. The attempts that the
     * request reserved and that do not count the failure are given back. A failure that counts for the client address
     * alone ends the address concurrency factor of the address on this node (see
     * {@link #reserveSubmission(HttpServletRequest)}) until it shows a valid client or token credential again; a refused
     * client or token credential is such a failure when the request names no username.
     *
     * @param request the request
     */
    @Override
    public void recordSubmissionFailure(final HttpServletRequest request) {
        val store = getConfigurationContext().getThrottledSubmissionStore();
        val reserved = getReservedSubmissionsByKey(request);
        request.removeAttribute(REQUEST_ATTRIBUTE_RESERVED_SUBMISSIONS);
        val usernameKey = ThrottledRequestFilter.usernameKey(getUsernameParameterFromRequest(request));
        val confirmed = usernameKey != null && (getInProgressLoginFlowAuthentication(request) != null
            || ThrottledSubmissionHandlerInterceptor.getFailedUsernames(request)
            .stream()
            .map(ThrottledRequestFilter::usernameKey)
            .anyMatch(usernameKey::equals));
        getSubmissions(request).forEach(submission -> {
            val reservation = reserved.get(submission.getKey());
            if (usernameKey == null || confirmed == StringUtils.isNotBlank(submission.getUsername())) {
                LOGGER.debug("Recording submission failure entry [{}]", submission);
                if (StringUtils.isBlank(submission.getUsername())) {
                    authenticatedAddresses.failed(constructAddressKey(request));
                }
                store.recordFailure(submission, reservation != null ? reservation.getValue() : null);
                recordMetric(AuthenticationThrottlingMetrics.FAILURES, 1, "kind", getFailureKind(submission));
            } else if (reservation != null) {
                store.giveBack(reservation);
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
     * The key of the client address and the given username, built as the key of the request is.
     *
     * @param request  the request
     * @param username the username
     * @return the key
     */
    protected abstract String constructUsernameKey(HttpServletRequest request, String username);

    /**
     * The principal of a later step of a sign-in in the login flow when the step is keyed on another username, the one
     * the user submitted with the password of the flow's authentication: the step also counts under the principal, so
     * that aliases of one account, such as a user id and an email address that a directory matches to the same entry,
     * share one count of the step's failures rather than each getting a count of its own. When the submitted username
     * and the principal compare equal, as throttling compares usernames, the step counts once.
     *
     * @param request the request
     * @return the normalized principal, or nothing when the step counts under one username only
     */
    protected Optional<String> getStepPrincipalUsername(final HttpServletRequest request) {
        val step = getInProgressLoginFlowAuthentication(request);
        if (step == null || StringUtils.isBlank(step.username())) {
            return Optional.empty();
        }
        val usernameKey = ThrottledRequestFilter.usernameKey(getUsernameParameterFromRequest(request));
        return Optional.ofNullable(ThrottledRequestFilter.normalizeUsername(step.principal()))
            .filter(principal -> !Objects.equals(ThrottledRequestFilter.usernameKey(principal), usernameKey));
    }

    /**
     * Count the request's attempt as pending for its key, and for its username from every client address when that is
     * turned on, before it is made. When the failures and pending attempts of a key already reach its threshold, the
     * counts taken so far are given back and the request is throttled, without locking the key. A key that names a
     * username is held back at its threshold. The other keys belong to the client address alone and are shared by
     * everyone behind it:
     * <ul>
     *     <li>The count of the failures of requests whose username was not what failed, which every request that names
     *     a username reserves, is held back at the threshold times the address concurrency factor: each username's own
     *     key holds back the guesses against that account.</li>
     *     <li>The key of a request of the login flow that names no username is held back at the threshold, whoever
     *     signed in from the address before. A later step of a sign-in, such as a multifactor token submission or a
     *     passwordless token form, is keyed by the account the flow established rather than by any username it sends
     *     along (see {@link #getUsernameParameterFromRequest(HttpServletRequest)}), so that a burst of token guesses gets
     *     no more through than the threshold of that user; it is keyed by the address alone when that account is
     *     unknown.</li>
     *     <li>The key of a request to another endpoint that names no username, such as a token request that authenticates
     *     an OAuth client or an authorization request that presents an access token, is held back at the threshold until
     *     a request from the address showed a valid client or token credential on this node (see
     *     {@link #recordClientAuthenticationSuccess(HttpServletRequest)}), and from then on, as long as no failure was
     *     counted for the address alone since and the open window of the key counts no failure, at the threshold times the address concurrency factor
     *     (see {@link AbstractThrottledSubmissionsStore#getAddressConcurrencyCap}), so that the clients behind an address
     *     that proved valid credentials may call at once.</li>
     * </ul>
     * A request belongs to the login flow when it is made to a flow the executor of the login flow runs, starting or
     * resuming it (see {@link ThrottledRequestFilter#isLoginFlowExecutorRequest(HttpServletRequest)}).
     *
     * @param request the request
     * @return true if the attempt may go ahead
     */
    @Override
    protected boolean reserveSubmission(final HttpServletRequest request) {
        val store = getConfigurationContext().getThrottledSubmissionStore();
        val reserved = new ArrayList<ThrottledSubmission>();
        val casProperties = getConfigurationContext().getCasProperties();
        val authenticated = !ThrottledRequestFilter.isLoginFlowExecutorRequest(request)
            && authenticatedAddresses.isAuthenticated(constructAddressKey(request));
        for (val submission : getSubmissions(request)) {
            val threshold = getFailureThreshold(submission);
            var cap = threshold;
            if (Strings.CS.startsWith(submission.getKey(), ThrottledSubmission.UNCONFIRMED_KEY_PREFIX)) {
                cap = getConcurrencyCap(threshold, casProperties.getAuthn().getThrottle().getFailure().getAddressConcurrencyFactor());
            } else if (StringUtils.isBlank(submission.getUsername())) {
                cap = AbstractThrottledSubmissionsStore.getAddressConcurrencyCap(casProperties, authenticated,
                    () -> store.get(submission.getKey()), submission.getValue().toInstant());
            }
            if (!store.reserve(submission, cap)) {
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
     * How many attempts of a client address alone may be in progress at once when they are held back at the address
     * concurrency factor, failed ones in the window included: the threshold times the address concurrency factor, a factor below one counting as one, and at
     * most the largest integer.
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
     * from every client address. A later step of a sign-in keyed on the username the user submitted also counts under
     * the principal of the sign-in, at the client address and from every client address, when the two differ (see
     * {@link #getStepPrincipalUsername(HttpServletRequest)}). Each tells the endpoint it was submitted to and the CAS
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
        val submissions = new ArrayList<ThrottledSubmission>();
        submissions.add(submission);
        if (StringUtils.isBlank(username)) {
            return submissions;
        }
        submissions.add(submission.withId(UUID.randomUUID().toString())
            .withKey(ThrottledSubmission.UNCONFIRMED_KEY_PREFIX + constructAddressKey(request))
            .withUsername(null));
        val principal = getStepPrincipalUsername(request).orElse(null);
        if (principal != null) {
            submissions.add(submission.withId(UUID.randomUUID().toString())
                .withKey(constructUsernameKey(request, principal))
                .withUsername(principal));
        }
        if (isAccountThrottlingEnabled() && isAccountUsername(request)) {
            Stream.concat(Stream.of(username), Stream.ofNullable(principal))
                .forEach(name -> submissions.add(submission
                    .withId(UUID.randomUUID().toString())
                    .withKey(ThrottledSubmission.ACCOUNT_KEY_PREFIX + ThrottledRequestFilter.foldUsername(name))
                    .withUsername(name)
                    .withClientIpAddress(null)));
        }
        return submissions;
    }

    @SuppressWarnings("unchecked")
    private static List<ThrottledSubmission> getReservedSubmissions(final HttpServletRequest request) {
        return request.getAttribute(REQUEST_ATTRIBUTE_RESERVED_SUBMISSIONS) instanceof final List<?> reserved
            ? (List<ThrottledSubmission>) reserved
            : List.of();
    }

    private static Map<String, ThrottledSubmission> getReservedSubmissionsByKey(final HttpServletRequest request) {
        return getReservedSubmissions(request).stream()
            .collect(Collectors.toMap(ThrottledSubmission::getKey, Function.identity(), (first, _) -> first));
    }

    /**
     * Clear the failures of the request's key after a successful authentication, so that earlier failures no longer
     * count toward the threshold, but only when the key names the user who authenticated: the request's username must
     * match, as throttling compares usernames, one that the authentication established. A later step of a sign-in in the
     * login flow, keyed on the username the user submitted with the password of the flow's authentication, also matches
     * when the authentication established the principal of the flow's authentication, which the server read from the
     * same authentication: a multifactor authentication names the principal, not the submitted username. A key of the
     * client address alone is shared by everyone at that address and is never cleared, and
     * neither is a key whose lock window is still open; the attempts the request reserved for those are given back. The
     * failures of the username from every client address are cleared the same way, as are those of the principal a later
     * step also counts under (see {@link #getStepPrincipalUsername(HttpServletRequest)}), and those of the request's client
     * address alone never are, nor does a successful sign-in earn the client address the address concurrency factor:
     * only a valid client or token credential does (see {@link #recordClientAuthenticationSuccess(HttpServletRequest)}).
     *
     * @param request the request
     */
    @Override
    public void recordSubmissionSuccess(final HttpServletRequest request) {
        val usernameKey = ThrottledRequestFilter.usernameKey(getUsernameParameterFromRequest(request));
        val step = getInProgressLoginFlowAuthentication(request);
        val principalKey = step != null ? ThrottledRequestFilter.usernameKey(step.principal()) : null;
        val authenticated = ThrottledSubmissionHandlerInterceptor.getAuthenticatedUsernames(request)
            .stream()
            .map(ThrottledRequestFilter::usernameKey)
            .anyMatch(key -> key != null && (key.equals(usernameKey) || key.equals(principalKey)));
        if (usernameKey == null || !authenticated) {
            LOGGER.debug("Keeping failures after a successful authentication; the key does not name the authenticated user");
            giveBackSubmission(request);
            return;
        }
        val store = getConfigurationContext().getThrottledSubmissionStore();
        val reserved = getReservedSubmissionsByKey(request);
        request.removeAttribute(REQUEST_ATTRIBUTE_RESERVED_SUBMISSIONS);
        getSubmissions(request).forEach(submission -> {
            val key = submission.getKey();
            val record = store.get(key);
            if (StringUtils.isNotBlank(submission.getUsername()) && record != null && !record.isStillInExpirationWindow()) {
                LOGGER.debug("Removing throttled submission [{}] after a successful authentication", StringUtils.normalizeSpace(key));
                store.remove(key);
            } else {
                Optional.ofNullable(reserved.get(key)).ifPresent(store::giveBack);
            }
        });
    }

    /**
     * Remember on this node that the client address of the request showed a valid client or token credential, so that
     * its attempts of the client address alone at endpoints other than the login flow are held back at the address
     * concurrency factor rather than at the threshold (see {@link #reserveSubmission(HttpServletRequest)}). The mark
     * clears no failures: a client id is no username.
     *
     * @param request the request
     */
    @Override
    protected void recordClientAuthenticationSuccess(final HttpServletRequest request) {
        authenticatedAddresses.authenticated(constructAddressKey(request));
    }

    /**
     * Determine whether the request is throttled, reading each key's submission from the store once: a submission
     * that the cleaner removes in the meantime counts as none rather than failing the request. The request is throttled
     * while the lock window of its key is open, or while its window of failures counts as many failures as the threshold.
     * Every request is throttled the same way by the failures its client address counted for requests whose username was
     * not what failed, such as a credential other than a password sent with a made-up username, so that a different
     * username, or none, with each such attempt escapes nothing; the failures of the address alone, which everyone behind
     * it shares, such as refused client credentials of applications, hold back only requests that name no username.
     *
     * @param request the request
     * @return true if the request is throttled
     */
    @Override
    public boolean exceedsThreshold(final HttpServletRequest request) {
        val store = getConfigurationContext().getThrottledSubmissionStore();
        val keys = new ArrayList<String>();
        keys.add(constructKey(request));
        getStepPrincipalUsername(request).ifPresent(principal -> keys.add(constructUsernameKey(request, principal)));
        keys.add(ThrottledSubmission.UNCONFIRMED_KEY_PREFIX + constructAddressKey(request));
        for (val key : keys) {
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
