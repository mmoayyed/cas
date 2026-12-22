package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;

/**
 * This is {@link AuthenticationThrottlingHealthIndicator}, which reports whether authentication throttling can read its
 * store: up, with the kind of store, how many records it keeps and how many are locked, and whether failure and
 * capacity throttling are on; down when the store cannot be read, since every throttled login then fails.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
@RequiredArgsConstructor
public class AuthenticationThrottlingHealthIndicator extends AbstractHealthIndicator {
    private final ThrottledSubmissionsStatistics statistics;

    private final CasConfigurationProperties casProperties;

    @Override
    protected void doHealthCheck(final Health.Builder builder) {
        val throttle = casProperties.getAuthn().getThrottle();
        val failure = throttle.getFailure();
        builder
            .withDetail("failureThrottling", failure.getThreshold() > 0 && failure.getRangeSeconds() > 0)
            .withDetail("capacityThrottling", throttle.getBucket4j().isEnabled() && !throttle.getBucket4j().getBandwidth().isEmpty());
        try {
            val counts = statistics.getCounts();
            builder.up()
                .withDetail("store", counts.store())
                .withDetail("records", counts.records())
                .withDetail("locked", counts.locked());
        } catch (final Exception e) {
            LOGGER.warn("Unable to read the store of authentication throttling: [{}]", e.getMessage());
            LOGGER.debug(e.getMessage(), e);
            builder.down().withDetail("error", e.getClass().getSimpleName());
        }
    }
}
