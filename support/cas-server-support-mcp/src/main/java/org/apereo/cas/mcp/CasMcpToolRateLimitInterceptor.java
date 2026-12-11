package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.mcp.oauth.CasMcpBearerTokenAuthentication;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.aop.Pointcut;
import org.springframework.aop.support.annotation.AnnotationMatchingPointcut;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * This is {@link CasMcpToolRateLimitInterceptor}. It limits how often one caller, a user together with the OAuth client
 * they use, may call each MCP tool that calls systems outside of CAS, as {@link CasMcpDeadlineInterceptor} selects them,
 * or that changes CAS, as {@link CasMcpConfirmationInterceptor} selects them: a call over the limit within the last minute
 * fails with {@link CasMcpToolRateLimitExceededException} before the tool runs, and so before the person is asked to
 * confirm it, and the call is audited as throttled. It runs after method security, so calls that are denied are not
 * counted. A tool that calls other tools counts once: the calls it makes, on its own thread or on another thread that
 * carries the call with {@link #carryToolCall(ScopedValue.Carrier)}, are not counted. Calls are counted over a sliding window
 * of one minute, exactly in the memory of each CAS node and, through {@link CasMcpSharedCounters}, in the ticket registry
 * for all nodes; a call is refused when either count is over the limit.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
@RequiredArgsConstructor
public class CasMcpToolRateLimitInterceptor implements MethodInterceptor {
    /**
     * The pointcut that selects every MCP tool, so that the tools a tool calls in turn are recognized and not counted.
     */
    public static final Pointcut TOOLS = new AnnotationMatchingPointcut(null, McpTool.class, true);

    private static final Duration WINDOW = Duration.ofMinutes(1);

    private static final int MAX_TRACKED_CALLERS = 100_000;

    private static final ScopedValue<Boolean> TOOL_CALL = ScopedValue.newInstance();

    private final Cache<String, Deque<Instant>> calls = Caffeine.newBuilder()
        .expireAfterAccess(WINDOW.multipliedBy(2))
        .maximumSize(MAX_TRACKED_CALLERS)
        .build();

    private final ObjectProvider<CasConfigurationProperties> casProperties;

    private final ObjectProvider<CasMcpSharedCounters> sharedCounters;

    /**
     * Add the tool call running on the current thread, if any, to the bindings of work that is handed to another thread,
     * so that the tools called there are not counted again. Scoped values are not inherited by threads of an executor.
     *
     * @param carrier the bindings of the work
     * @return the bindings, with the tool call when one is running
     */
    public static ScopedValue.Carrier carryToolCall(final ScopedValue.Carrier carrier) {
        return TOOL_CALL.isBound() ? carrier.where(TOOL_CALL, TOOL_CALL.get()) : carrier;
    }

    /**
     * Whether calls of a method are limited: an MCP tool that only reads but calls systems outside of CAS, or one that
     * changes CAS.
     *
     * @param method the method
     * @return true or false
     */
    public static boolean isLimitedTool(final Method method) {
        return CasMcpDeadlineInterceptor.isOpenWorldReadTool(method) || CasMcpConfirmationInterceptor.isOperatorTool(method);
    }

    @Override
    public @Nullable Object invoke(final MethodInvocation invocation) throws Throwable {
        if (TOOL_CALL.isBound()) {
            return invocation.proceed();
        }
        return ScopedValue.where(TOOL_CALL, Boolean.TRUE).call(() -> limit(invocation));
    }

    private @Nullable Object limit(final MethodInvocation invocation) throws Throwable {
        val method = invocation.getMethod();
        val callsPerMinute = casProperties.getObject().getMcp().getToolCallsPerMinute();
        if (callsPerMinute > 0 && isLimitedTool(method)) {
            val tool = toolName(method);
            val caller = currentCaller();
            val key = caller + '|' + tool;
            val retryAfter = admit(key, callsPerMinute).or(() -> admitShared(key, callsPerMinute));
            if (retryAfter.isPresent()) {
                LOGGER.warn("Refusing call of MCP tool [{}] by [{}]: more than [{}] calls in the last minute", tool, caller, callsPerMinute);
                throw new CasMcpToolRateLimitExceededException(tool, retryAfter.get());
            }
        }
        return invocation.proceed();
    }

    /**
     * Count a call of a caller, unless as many calls as allowed fell within the last minute. The calls of one caller
     * are counted atomically, so calls made at once cannot exceed the limit together.
     *
     * @param key            the caller and the tool
     * @param callsPerMinute the calls allowed within a minute
     * @return how long the caller should wait, when the call is refused
     */
    private Optional<Duration> admit(final String key, final int callsPerMinute) {
        val now = Instant.now(Clock.systemUTC());
        val retryAfter = new AtomicReference<Duration>();
        calls.asMap().compute(key, (_, previous) -> {
            val recent = Objects.requireNonNullElseGet(previous, ArrayDeque<Instant>::new);
            while (!recent.isEmpty() && !recent.getFirst().isAfter(now.minus(WINDOW))) {
                recent.removeFirst();
            }
            if (recent.size() >= callsPerMinute) {
                retryAfter.set(waitUntil(recent.getFirst().plus(WINDOW)));
            } else {
                recent.addLast(now);
            }
            return recent;
        });
        return Optional.ofNullable(retryAfter.get());
    }

    /**
     * Count a call in the count all nodes share, unless as many calls as allowed fell within the last minute there.
     *
     * @param key            the caller and the tool
     * @param callsPerMinute the calls allowed within a minute
     * @return how long the caller should wait, when the call is refused
     */
    private Optional<Duration> admitShared(final String key, final int callsPerMinute) {
        val counters = sharedCounters.getIfAvailable();
        if (counters == null) {
            return Optional.empty();
        }
        val recent = counters.recent(CasMcpSharedCounters.TOOL_CALLS, key, WINDOW);
        if (recent.size() >= callsPerMinute) {
            return Optional.of(waitUntil(recent.getFirst().plus(WINDOW)));
        }
        counters.record(CasMcpSharedCounters.TOOL_CALLS, key, Instant.now(Clock.systemUTC()), WINDOW, callsPerMinute);
        return Optional.empty();
    }

    private static Duration waitUntil(final Instant when) {
        val wait = Duration.between(Instant.now(Clock.systemUTC()), when);
        val seconds = wait.toSeconds() + (wait.toNanosPart() > 0 ? 1 : 0);
        return Duration.ofSeconds(Math.max(1L, seconds));
    }

    private static String toolName(final Method method) {
        val tool = AnnotatedElementUtils.findMergedAnnotation(method, McpTool.class);
        return tool != null ? StringUtils.defaultIfBlank(tool.name(), method.getName()) : method.getName();
    }

    private static String currentCaller() {
        val authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            return StringUtils.EMPTY;
        }
        return authentication instanceof final CasMcpBearerTokenAuthentication token
            ? authentication.getName() + '|' + token.getClientId()
            : authentication.getName();
    }
}
