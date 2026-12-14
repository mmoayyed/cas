package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.mcp.audit.CasMcpOperation;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;

/**
 * This is {@link CasMcpObservationInterceptor}. It observes every call of an MCP tool, resource or prompt with Micrometer,
 * as the observation {@value #OBSERVATION_NAME} with the low-cardinality keys {@value #KIND} ({@code tool},
 * {@code resource} or {@code prompt}), {@value #NAME} (the tool name, the URI template of the resource or the prompt name)
 * and {@value #OUTCOME} (how the call ended, as the audit trail records it). With the metrics of CAS, each call is timed;
 * with a tracing module, each call is a span, a child of the span of the HTTP request, which takes its parent from the
 * trace context headers the client sends. A tool that calls other tools is observed once: the calls it makes, on its own
 * thread or on another thread that carries the call with {@link #carryObservedCall(ScopedValue.Carrier)}, are not.
 * It runs outside method security, so denied calls are observed too. A call that fails is recorded with the class name of
 * what it threw and nothing else: exception messages, causes and stack traces can carry people's names, directory entries or
 * queries, and tracing would send them to the tracing backend with the span.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@RequiredArgsConstructor
public class CasMcpObservationInterceptor implements MethodInterceptor {
    /**
     * The name of the observation of MCP calls, and of the timer that measures them.
     */
    public static final String OBSERVATION_NAME = "cas.mcp.calls";

    /**
     * The key that tells a tool, a resource and a prompt apart.
     */
    public static final String KIND = "kind";

    /**
     * The key that names the tool, resource or prompt.
     */
    public static final String NAME = "name";

    /**
     * The key that tells how the call ended.
     */
    public static final String OUTCOME = "outcome";

    private static final ScopedValue<Boolean> OBSERVED_CALL = ScopedValue.newInstance();

    private final ObjectProvider<ObservationRegistry> observationRegistry;

    /**
     * Add the observed call running on the current thread, if any, to the bindings of work that is handed to another
     * thread, so that the tools called there are not observed again.
     *
     * @param carrier the bindings of the work
     * @return the bindings, with the observed call when one is running
     */
    public static ScopedValue.Carrier carryObservedCall(final ScopedValue.Carrier carrier) {
        return OBSERVED_CALL.isBound() ? carrier.where(OBSERVED_CALL, OBSERVED_CALL.get()) : carrier;
    }

    @Override
    public @Nullable Object invoke(final MethodInvocation invocation) throws Throwable {
        if (OBSERVED_CALL.isBound()) {
            return invocation.proceed();
        }
        val method = invocation.getMethod();
        val kind = CasMcpOperation.kindOf(method);
        val name = CasMcpOperation.nameOf(method);
        val observation = Observation.createNotStarted(OBSERVATION_NAME, observationRegistry.getIfAvailable(() -> ObservationRegistry.NOOP))
            .contextualName("mcp " + kind + ' ' + name)
            .lowCardinalityKeyValue(KIND, kind)
            .lowCardinalityKeyValue(NAME, name)
            .start();
        try (var _ = observation.openScope()) {
            val result = ScopedValue.where(OBSERVED_CALL, Boolean.TRUE).call(invocation::proceed);
            observation.lowCardinalityKeyValue(OUTCOME, outcomeOf(CasMcpOperation.Outcome.SUCCESS));
            return result;
        } catch (final Throwable e) {
            observation.lowCardinalityKeyValue(OUTCOME, outcomeOf(CasMcpOperation.Outcome.of(e)));
            observation.error(new ObservedFailure(e));
            throw e;
        } finally {
            observation.stop();
        }
    }

    private static String outcomeOf(final CasMcpOperation.Outcome outcome) {
        return outcome.name().toLowerCase(Locale.ENGLISH);
    }

    /**
     * The failure of an observed call, as observation handlers see it: the class name of what the call threw, without its
     * message, cause or stack trace.
     */
    static final class ObservedFailure extends Exception {
        @Serial
        private static final long serialVersionUID = -4162367906436258217L;

        ObservedFailure(final Throwable failure) {
            super(failure.getClass().getName(), null, false, false);
        }
    }
}
