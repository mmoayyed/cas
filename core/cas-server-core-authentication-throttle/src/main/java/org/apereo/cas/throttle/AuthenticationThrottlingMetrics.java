package org.apereo.cas.throttle;

import module java.base;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;

/**
 * This is {@link AuthenticationThrottlingMetrics}, the metrics authentication throttling records, counted on each CAS
 * node. Their tags take a few fixed values only; usernames and client addresses are never tags.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class AuthenticationThrottlingMetrics {
    /**
     * Failed attempts recorded, tagged {@code kind}: {@code user} for a client address and username, {@code account}
     * for a username from every client address, {@code address} for a client address alone, {@code unconfirmed} for
     * a client address whose requests named a username that did not fail, and {@code mcp} or {@code admin} for a client
     * address that failed to authenticate at the MCP endpoint or the administrative endpoints.
     */
    public static final String FAILURES = "cas.authn.throttle.failures";

    /**
     * Requests refused, tagged {@code cause}: {@code failures} when failures reached a threshold, {@code locked} while a
     * lock is open, {@code in_progress} when attempts in progress reached their cap, and {@code capacity} when the capacity
     * for authentication requests is used up.
     */
    public static final String REFUSED = "cas.authn.throttle.refused";

    /**
     * Keys locked when their failures turned into a throttle.
     */
    public static final String LOCKS = "cas.authn.throttle.locks";

    /**
     * Records released, tagged {@code source}: {@code cleanup} for records the scheduled cleanup removed because they
     * no longer throttle anyone, {@code admin} for records an administrator removed.
     */
    public static final String RELEASED = "cas.authn.throttle.released";

    /**
     * Records the store keeps, tagged {@code state}: {@code all} or {@code locked}.
     */
    public static final String RECORDS = "cas.authn.throttle.records";

    /**
     * Add to a counter of authentication throttling, when there is a meter registry and something to add.
     *
     * @param meterRegistry the meter registry, if any
     * @param name          the name of the counter
     * @param amount        how much to add
     * @param tags          the tags of the counter, as names and values
     */
    public static void increment(final @Nullable ObjectProvider<MeterRegistry> meterRegistry, final String name,
                                 final long amount, final String... tags) {
        if (amount > 0) {
            Optional.ofNullable(meterRegistry)
                .map(ObjectProvider::getIfAvailable)
                .ifPresent(registry -> registry.counter(name, tags).increment((double) amount));
        }
    }
}
