package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.CasProtocolConstants;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.support.Beans;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionHandlerInterceptor;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.ToString;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.BooleanUtils;
import org.apache.commons.lang3.StringUtils;
import org.apereo.inspektr.audit.AuditActionContext;
import org.apereo.inspektr.common.spi.PrincipalResolver;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.slf4j.event.Level;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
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

    /**
     * The most characters a part of a key that the client chooses, other than the username, may have.
     */
    protected static final int MAX_KEY_COMPONENT_LENGTH = 256;

    /**
     * Request attribute that holds the record counting the failures of the request's username from every client address,
     * when it throttles the request.
     */
    protected static final String REQUEST_ATTRIBUTE_ACCOUNT_SUBMISSION = ThrottledSubmission.class.getName() + ".account";

    /**
     * Request attribute that holds the record whose window already counted as many attempts as the threshold when the
     * request tried to reserve its attempt.
     */
    protected static final String REQUEST_ATTRIBUTE_FULL_SUBMISSION = ThrottledSubmission.class.getName() + ".full";

    /**
     * Request attribute that holds the attempts the request reserved, to be settled when it completes.
     */
    protected static final String REQUEST_ATTRIBUTE_RESERVED_SUBMISSIONS = ThrottledSubmission.class.getName() + ".reserved";

    /**
     * Request attribute that holds the in-progress authentication of the login flow step the request resumes, once read.
     */
    protected static final String REQUEST_ATTRIBUTE_LOGIN_FLOW_STEP = ThrottledSubmission.class.getName() + ".loginFlowStep";

    private static final int MAX_AUDITED_THROTTLES = 10_000;

    private static final Duration DEFAULT_THROTTLE_AUDIT_INTERVAL = Duration.ofMinutes(1);

    private final ThrottledSubmissionHandlerConfigurationContext configurationContext;

    @Getter(AccessLevel.NONE)
    @ToString.Exclude
    private @Nullable Cache<String, Boolean> auditedThrottles;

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
        this.auditedThrottles = Caffeine.newBuilder()
            .maximumSize(MAX_AUDITED_THROTTLES)
            .expireAfterWrite(getThrottleAuditInterval())
            .build();
        LOGGER.info("{}", getThrottlingSummary());
        if (isCleanupRequiredButOff()) {
            LOGGER.warn("The scheduled cleanup of authentication throttling is turned off, but [{}] removes failed attempts only "
                + "when cleanup releases them, so they accumulate until removed by hand", describeStore());
        }
    }

    /**
     * A summary of what throttling does, logged when the throttle starts or is rebuilt on a configuration refresh: whether
     * failure and capacity throttling are on, the failure threshold, range and lock window, where failed attempts are
     * kept and whether they expire on their own, what the key is made of, and how often the scheduled cleanup runs.
     *
     * @return the summary
     */
    public String getThrottlingSummary() {
        val throttle = getConfigurationContext().getCasProperties().getAuthn().getThrottle();
        val failure = throttle.getFailure();
        val capacityThrottling = throttle.getBucket4j().isEnabled() && !throttle.getBucket4j().getBandwidth().isEmpty();
        val store = getConfigurationContext().getThrottledSubmissionStore();
        val schedule = throttle.getSchedule();
        val keyedOn = StringUtils.isBlank(throttle.getCore().getHeaderName())
            ? "client address and username"
            : "client address, username and header [%s]".formatted(throttle.getCore().getHeaderName());
        val cleanup = schedule.isEnabled() ? "on, every " + schedule.getRepeatInterval() : "off";
        val growing = AbstractThrottledSubmissionsStore.isLockGrowing(getConfigurationContext().getCasProperties())
            ? ", growing by [%s] with every repeated lock up to [%s]".formatted(failure.getThrottleWindowMultiplier(), failure.getMaxThrottleWindowSeconds())
            : StringUtils.EMPTY;
        return ("Authentication throttling: failure throttling [%s] with a threshold of [%s] failures in [%s] seconds and a lock "
            + "window of [%s]%s; capacity throttling [%s]; failed attempts kept in [%s], which %s; keyed on the %s; scheduled "
            + "cleanup [%s]")
            .formatted(BooleanUtils.toStringOnOff(isFailureThrottlingEnabled()), failure.getThreshold(), failure.getRangeSeconds(),
                failure.getThrottleWindowSeconds(), growing, BooleanUtils.toStringOnOff(capacityThrottling), describeStore(),
                store != null && store.isExpiringOnItsOwn() ? "expires them on its own" : "removes them only when cleanup runs",
                keyedOn, cleanup);
    }

    private boolean isCleanupRequiredButOff() {
        val store = getConfigurationContext().getThrottledSubmissionStore();
        return isFailureThrottlingEnabled() && store != null && !store.isExpiringOnItsOwn()
            && !getConfigurationContext().getCasProperties().getAuthn().getThrottle().getSchedule().isEnabled();
    }

    private String describeStore() {
        return Optional.ofNullable(getConfigurationContext().getThrottledSubmissionStore())
            .map(store -> store.getClass().getSimpleName())
            .orElse("no store");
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

    /**
     * Whether the failures of a username are also counted from every client address together: while failed attempts
     * are throttled at all, and the account threshold and range are both positive.
     *
     * @return true if failures are counted per username
     */
    protected boolean isAccountThrottlingEnabled() {
        val throttle = getConfigurationContext().getCasProperties().getAuthn().getThrottle().getFailure();
        return isFailureThrottlingEnabled() && throttle.getAccountThreshold() > 0 && throttle.getAccountRangeSeconds() > 0;
    }

    /**
     * Count the request's attempt before it is made, so that attempts made at the same time cannot all pass before the
     * first of them fails. The default counts nothing.
     *
     * @param request the request
     * @return true if the attempt may go ahead, false if its window already counts as many attempts as the threshold
     */
    protected boolean reserveSubmission(final HttpServletRequest request) {
        return true;
    }

    /**
     * Why the request is refused, for the metrics of authentication throttling: {@code capacity} when the capacity for
     * authentication requests is used up, {@code locked} while the lock of the record that throttles it is open,
     * {@code in_progress} when only attempts in progress hold it back, and {@code failures} otherwise.
     *
     * @param request          the request
     * @param capacityExceeded whether the request is throttled for capacity
     * @return the cause
     */
    protected String getRefusalCause(final HttpServletRequest request, final boolean capacityExceeded) {
        if (capacityExceeded) {
            return "capacity";
        }
        val submission = (ThrottledSubmission) request.getAttribute(ThrottledSubmission.class.getSimpleName());
        if (submission != null && submission.isStillInExpirationWindow()) {
            return "locked";
        }
        if (submission == null && request.getAttribute(REQUEST_ATTRIBUTE_ACCOUNT_SUBMISSION) == null
            && request.getAttribute(REQUEST_ATTRIBUTE_FULL_SUBMISSION) != null) {
            return "in_progress";
        }
        return "failures";
    }

    /**
     * Add to a counter of authentication throttling, when there is a meter registry.
     *
     * @param name   the name of the counter
     * @param amount how much to add
     * @param tags   the tags of the counter, as names and values
     */
    protected void recordMetric(final String name, final long amount, final String... tags) {
        AuthenticationThrottlingMetrics.increment(configurationContext.getMeterRegistry(), name, amount, tags);
    }

    /**
     * Note that the request, which did not fail, verified a client or token credential (see
     * {@link ThrottledSubmissionHandlerInterceptor#markClientAuthenticationSuccess(HttpServletRequest)}). The default
     * does nothing.
     *
     * @param request the request
     */
    protected void recordClientAuthenticationSuccess(final HttpServletRequest request) {
    }

    /**
     * Give back the count of the request's attempt, which did not fail. The default does nothing.
     *
     * @param request the request
     */
    protected void giveBackSubmission(final HttpServletRequest request) {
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
        val throttled = capacityExceeded || (isFailureThrottlingEnabled() && (exceedsThreshold(request) || !reserveSubmission(request)));
        if (throttled) {
            val audited = shouldAuditThrottle(request, capacityExceeded);
            val level = audited ? Level.WARN : Level.DEBUG;
            if (capacityExceeded) {
                LOGGER.atLevel(level).log("Throttling submission from [{}]: the capacity for authentication requests is used up",
                    getClientIpAddress(request));
            } else {
                LOGGER.atLevel(level).log("Throttling submission from [{}]: authentication failures reached the threshold [{}] "
                    + "within [{}] seconds, or the lock window is open", getClientIpAddress(request), getFailureThreshold(), getFailureRange().toSeconds());
            }
            if (audited) {
                recordThrottle(request);
            }
            recordMetric(AuthenticationThrottlingMetrics.REFUSED, 1, "cause", getRefusalCause(request, capacityExceeded));
            updateThrottledSubmission(request);
            if (!capacityExceeded) {
                getRetryAfter(request).ifPresent(wait -> response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(wait.toSeconds())));
            }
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
        val failed = isFailureThrottlingEnabled() && shouldResponseBeRecordedAsFailure(request, response);
        if (isFailureThrottlingEnabled() && !failed && ThrottledSubmissionHandlerInterceptor.isClientAuthenticationSuccess(request)) {
            recordClientAuthenticationSuccess(request);
        }
        if (failed) {
            LOGGER.debug("Recording submission failure for request URI [{}]", request.getRequestURI());
            recordSubmissionFailure(request);
        } else if (isFailureThrottlingEnabled() && !ThrottledSubmissionHandlerInterceptor.getAuthenticatedUsernames(request).isEmpty()) {
            LOGGER.debug("Clearing failures after a successful authentication for request URI [{}]", request.getRequestURI());
            recordSubmissionSuccess(request);
        } else {
            LOGGER.trace("Skipping to record submission failure for [{}] with response status [{}]",
                request.getRequestURI(), response.getStatus());
            giveBackSubmission(request);
        }
    }

    /**
     * How long a client throttled for failures should wait before trying again, which the response tells in its
     * {@code Retry-After} header: until the lock window of its key has closed and, when its window of failures counts as
     * many failures as the threshold, until that window has closed, whichever comes later, since either throttles the
     * next attempt;
     * in whole seconds, rounded up, and at least one. A client throttled for capacity is told the wait of its bucket
     * instead. It is called once the key is locked: a record that carried no lock has just been locked, by this request
     * or a concurrent one, for the lock window from now, though the store hands back only the lock this request set. A
     * record whose lock closed while its window of failures is still open, with no failure recorded after the lock, is
     * not locked again, so only that window keeps the client waiting. The window of the username's failures from every
     * client address keeps the client waiting until it closes too, and a key whose attempts in progress hold the attempt
     * back asks for a second's wait.
     *
     * @param request the request
     * @return the time to wait, or nothing when the request carries no throttled submission
     */
    protected Optional<Duration> getRetryAfter(final HttpServletRequest request) {
        val now = Instant.now(Clock.systemUTC());
        val submission = Optional.ofNullable((ThrottledSubmission) request.getAttribute(ThrottledSubmission.class.getSimpleName()));
        val lockEnd = submission.flatMap(record -> record.isStillInExpirationWindow()
            ? Optional.of(record.getExpiration().toInstant())
            : Optional.of(AbstractThrottledSubmissionsStore.getLockWindow(getConfigurationContext().getCasProperties(), record.getLocks()))
                .filter(window -> record.getExpiration() == null && window.isPositive())
                .map(now::plus));
        val windowEnds = Stream.of(submission, Optional.ofNullable((ThrottledSubmission) request.getAttribute(REQUEST_ATTRIBUTE_ACCOUNT_SUBMISSION)))
            .flatMap(Optional::stream)
            .filter(record -> ThrottledSubmissionsStore.isThrottling(record, getFailureThreshold(record), getFailureRange(record)))
            .map(record -> Optional.of(ThrottledSubmissionsStore.getWindowEnd(record, getFailureRange(record))));
        val pendingEnd = Optional.ofNullable((ThrottledSubmission) request.getAttribute(REQUEST_ATTRIBUTE_FULL_SUBMISSION))
            .map(record -> ThrottledSubmissionsStore.isThrottling(record, getFailureThreshold(record), getFailureRange(record))
                ? ThrottledSubmissionsStore.getWindowEnd(record, getFailureRange(record))
                : now.plusSeconds(1));
        return Stream.concat(Stream.of(lockEnd, pendingEnd), windowEnds)
            .flatMap(Optional::stream)
            .max(Comparator.naturalOrder())
            .map(until -> Duration.between(now, until).toMillis())
            .map(millis -> Duration.ofSeconds(Math.max(1L, Math.ceilDiv(millis, TimeUnit.SECONDS.toMillis(1)))));
    }

    /**
     * How many failures a window of the failure range may count before further attempts are throttled.
     *
     * @return the threshold
     */
    protected int getFailureThreshold() {
        return getConfigurationContext().getCasProperties().getAuthn().getThrottle().getFailure().getThreshold();
    }

    /**
     * How many failures the record's window may count before further attempts are throttled: the account threshold for
     * a record that counts a username from every client address, the failure threshold otherwise.
     *
     * @param submission the record
     * @return the threshold
     */
    protected int getFailureThreshold(final ThrottledSubmission submission) {
        return AbstractThrottledSubmissionsStore.isAccountKey(submission)
            ? getConfigurationContext().getCasProperties().getAuthn().getThrottle().getFailure().getAccountThreshold()
            : getFailureThreshold();
    }

    /**
     * How long the record's window of failures lasts: the account range for a record that counts a username from every
     * client address, the failure range otherwise.
     *
     * @param submission the record
     * @return the range
     */
    protected Duration getFailureRange(final ThrottledSubmission submission) {
        return AbstractThrottledSubmissionsStore.getFailureRange(getConfigurationContext().getCasProperties(), submission);
    }

    /**
     * How long a window of failures lasts, from its first failure: the failure range, and at least a second.
     *
     * @return the failure range
     */
    protected Duration getFailureRange() {
        return Duration.ofSeconds(Math.max(1, getConfigurationContext().getCasProperties().getAuthn().getThrottle().getFailure().getRangeSeconds()));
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
     * Whether to record this throttled attempt in the audit trail and log it as a warning: only the first time its
     * client address and username, or its client address when it is throttled for capacity, are throttled on this node
     * within the failure range or the lock window, whichever is longer (a minute when neither is set). Repeated
     * attempts against a throttled key would otherwise write one audit record each. At most a bounded number of keys
     * are remembered.
     *
     * @param request          the request
     * @param capacityExceeded whether the request is throttled for capacity rather than for failures
     * @return true if the throttled attempt should be audited
     */
    protected boolean shouldAuditThrottle(final HttpServletRequest request, final boolean capacityExceeded) {
        if (auditedThrottles == null) {
            return true;
        }
        val username = capacityExceeded ? null : getUsernameParameterFromRequest(request);
        val key = (capacityExceeded ? "capacity;" : "failure;") + getClientIpAddress(request)
            + (StringUtils.isBlank(username) ? StringUtils.EMPTY : ';' + ThrottledRequestFilter.foldUsername(username));
        return auditedThrottles.asMap().putIfAbsent(key, Boolean.TRUE) == null;
    }

    /**
     * The tenant the request is made in, which CAS resolves from the request path or the tenant header, or nothing
     * outside any tenant. It is recorded on failures for operators to see, but is not part of the key: a tenant
     * authenticates against the global authentication handlers unless configured otherwise and any client can name a
     * tenant, so a key per tenant would give each tenant a failure budget of its own against the same accounts.
     *
     * @return the tenant id, or null
     */
    protected @Nullable String getTenant() {
        val clientInfo = ClientInfoHolder.getClientInfo();
        return clientInfo != null ? StringUtils.trimToNull(clientInfo.getTenant()) : null;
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
        return toKeyComponent(clientInfo != null && StringUtils.isNotBlank(clientInfo.getClientIpAddress())
            ? clientInfo.getClientIpAddress()
            : request.getRemoteAddr());
    }

    /**
     * A value the client chooses, such as its address from a configured header or the value of the throttle header, as
     * a part of a key: whitespace collapsed so that it stays on one line in logs, and at most
     * {@value #MAX_KEY_COMPONENT_LENGTH} characters long, so that keys and records stay small however large the value
     * is. Values that differ only past that length count as one.
     *
     * @param value the value
     * @return the key component
     */
    protected static String toKeyComponent(final @Nullable String value) {
        return StringUtils.left(StringUtils.normalizeSpace(value), MAX_KEY_COMPONENT_LENGTH);
    }

    /**
     * The username the throttle keys on: for a later step of a sign-in in the login flow, such as a multifactor token
     * submission or a passwordless token form, the account the flow established on the server, whatever username the
     * request sends along (see {@link InProgressLoginFlowAuthentication}): the account a resolver of the throttling plan
     * names for the step, or else the username the user submitted with the password of the flow's authentication, each
     * normalized and resolved as a username parameter is, so that the failures of the step count under the same key as
     * the failures of that password; or else the principal of the flow's authentication, or none when it names none; for
     * a request starting the login flow with HTTP Basic credentials,
     * which Basic authentication checks there, the username of those credentials; for a request whose credentials a
     * filter of the throttling plan names, such as the HTTP Basic credentials that SAML2 ECP and Heimdall check on their
     * own, the username it names; otherwise the configured username parameter. The username is normalized as LDAP string
     * preparation does (RFC 4518), keeping its case;
     * the key folds it further, see {@link ThrottledRequestFilter#foldUsername(String)}. A username that carries more
     * than the account whose credentials the request checks, such as the {@code surrogate+primary} syntax of surrogate
     * authentication, is resolved to that account by the resolvers of the throttling plan.
     *
     * @param request the request
     * @return the username, or null if there is none
     */
    protected @Nullable String getUsernameParameterFromRequest(final HttpServletRequest request) {
        val plan = getAuthenticationThrottlingExecutionPlan();
        val step = getInProgressLoginFlowAuthentication(request);
        if (step != null) {
            return StringUtils.isNotBlank(step.username())
                ? resolveUsername(request, plan, step.username())
                : ThrottledRequestFilter.normalizeUsername(step.principal());
        }
        val throttle = getConfigurationContext().getCasProperties().getAuthn().getThrottle().getCore();
        val credentialUsername = Optional.ofNullable(ThrottledRequestFilter.getBasicLoginUsername(request))
            .or(() -> Optional.ofNullable(plan).map(found -> found.getAuthenticationThrottleFilter().getUsername(request)))
            .orElse(null);
        return resolveUsername(request, plan, credentialUsername != null
            ? credentialUsername
            : request.getParameter(StringUtils.defaultIfBlank(throttle.getUsernameParameter(), "username")));
    }

    private static @Nullable String resolveUsername(final HttpServletRequest request,
                                                    final @Nullable AuthenticationThrottlingExecutionPlan plan,
                                                    final @Nullable String submitted) {
        val username = ThrottledRequestFilter.normalizeUsername(submitted);
        return StringUtils.isBlank(username) || plan == null
            ? username
            : ThrottledRequestFilter.normalizeUsername(plan.resolveUsername(request, username));
    }

    private @Nullable AuthenticationThrottlingExecutionPlan getAuthenticationThrottlingExecutionPlan() {
        return Optional.ofNullable(getConfigurationContext().getAuthenticationThrottlingExecutionPlan())
            .map(ObjectProvider::getIfAvailable)
            .orElse(null);
    }

    /**
     * The in-progress authentication of the login flow step the request resumes, when the request is a later step of a
     * sign-in, such as a multifactor token submission or a passwordless token form (see
     * {@link InProgressLoginFlowAuthentication#resolve}); read once per request.
     *
     * @param request the request
     * @return the in-progress authentication, or null when the request is no such step
     */
    protected @Nullable InProgressLoginFlowAuthentication getInProgressLoginFlowAuthentication(final HttpServletRequest request) {
        val cached = request.getAttribute(REQUEST_ATTRIBUTE_LOGIN_FLOW_STEP);
        if (cached instanceof final InProgressLoginFlowAuthentication step) {
            return step;
        }
        if (cached != null || getConfigurationContext().getApplicationContext() == null) {
            return null;
        }
        val step = InProgressLoginFlowAuthentication.resolve(getConfigurationContext().getApplicationContext(),
            getConfigurationContext().getCasProperties(), getAuthenticationThrottlingExecutionPlan(), request);
        request.setAttribute(REQUEST_ATTRIBUTE_LOGIN_FLOW_STEP, step != null ? step : Boolean.FALSE);
        return step;
    }

    /**
     * Whether the failures of the username the throttle keys the request on also count from every client address: for
     * a username the request names in a username parameter or in HTTP Basic credentials that start the login flow,
     * always; for a username a filter of the throttling plan names, as that filter tells
     * (see {@link ThrottledRequestFilter#isAccountUsername(HttpServletRequest)}), so that the client id of an AuthZEN
     * caller counts under the client address alone and cannot be locked out from every address.
     *
     * @param request the request
     * @return true if the failures of the request's username count from every client address
     */
    protected boolean isAccountUsername(final HttpServletRequest request) {
        if (ThrottledRequestFilter.getBasicLoginUsername(request) != null) {
            return true;
        }
        return Optional.ofNullable(getConfigurationContext().getAuthenticationThrottlingExecutionPlan())
            .map(ObjectProvider::getIfAvailable)
            .map(plan -> plan.getAuthenticationThrottleFilter().isAccountUsername(request))
            .orElse(Boolean.TRUE);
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
     * Lock the records that throttle the request, unless they carry a lock already, and hand back those this request
     * locked. The key of the request's submission is locked for the throttle window, which grows with every earlier lock
     * of the key that is still remembered; the count of the request's username from every client address is locked
     * until its window of failures closes, which refuses its attempts for as long as it did before, so that the lock
     * turns it into a throttle once per window. A record that carries a lock, still open or closed with no failure
     * recorded after it, is left alone without asking the store: a closed lock is not renewed, since the failures it
     * throttled keep attempts refused until their window closes, and a store is written once per window, rather than on
     * every refused request, even without a lock window. The store locks the key's current record in one operation, so
     * that a failure another request records at the same time is neither lost nor able to lift the lock, and replaces
     * the record rather than changing the object it may have handed out to other requests and listings. A locked record
     * replaces its submission on the request.
     *
     * @param request the request
     * @return the records this request locked, if any
     */
    protected List<ThrottledSubmission> updateThrottledSubmission(final HttpServletRequest request) {
        val now = ZonedDateTime.now(Clock.systemUTC());
        val submission = Optional.ofNullable((ThrottledSubmission) request.getAttribute(ThrottledSubmission.class.getSimpleName()))
            .filter(record -> record.getExpiration() == null)
            .flatMap(record -> lock(request, ThrottledSubmission.class.getSimpleName(), record, now.plus(
                AbstractThrottledSubmissionsStore.getLockWindow(getConfigurationContext().getCasProperties(), record.getLocks()))));
        val account = Optional.ofNullable((ThrottledSubmission) request.getAttribute(REQUEST_ATTRIBUTE_ACCOUNT_SUBMISSION))
            .filter(record -> record.getExpiration() == null)
            .flatMap(record -> lock(request, REQUEST_ATTRIBUTE_ACCOUNT_SUBMISSION, record,
                ThrottledSubmissionsStore.getWindowEnd(record, getFailureRange(record)).atZone(ZoneOffset.UTC)));
        return Stream.of(submission, account).flatMap(Optional::stream).toList();
    }

    private Optional<ThrottledSubmission> lock(final HttpServletRequest request, final String attribute,
                                               final ThrottledSubmission record, final ZonedDateTime expiration) {
        val locked = Optional.ofNullable(getConfigurationContext().getThrottledSubmissionStore().lock(record, expiration));
        locked.ifPresent(lock -> {
            LOGGER.debug("Updated throttled submission's expiration date: [{}]", lock);
            request.setAttribute(attribute, lock);
        });
        return locked;
    }

    private Duration getThrottleAuditInterval() {
        val failure = getConfigurationContext().getCasProperties().getAuthn().getThrottle().getFailure();
        val range = Duration.ofSeconds(Math.max(0, failure.getRangeSeconds()));
        val window = Beans.newDuration(failure.getThrottleWindowSeconds());
        val interval = range.compareTo(window) >= 0 ? range : window;
        return interval.isPositive() ? interval : DEFAULT_THROTTLE_AUDIT_INTERVAL;
    }
}
