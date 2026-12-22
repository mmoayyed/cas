package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.audit.AuditTrailExecutionPlan;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.Getter;
import lombok.Setter;
import lombok.SuperBuilder;
import lombok.ToString;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * This is {@link ThrottledSubmissionHandlerConfigurationContext}.
 *
 * @author Misagh Moayyed
 * @since 6.1.0
 */
@ToString
@Getter
@Setter
@SuperBuilder
public class ThrottledSubmissionHandlerConfigurationContext {
    private final AuditTrailExecutionPlan auditTrailExecutionPlan;

    private final ThrottledRequestResponseHandler throttledRequestResponseHandler;

    private final ThrottledRequestExecutor throttledRequestExecutor;

    private final ConfigurableApplicationContext applicationContext;

    private final CasConfigurationProperties casProperties;

    private final ThrottledSubmissionsStore<ThrottledSubmission> throttledSubmissionStore;

    /**
     * The throttling plan, resolved when it is needed: the plan holds the throttle, and it is rebuilt on a
     * configuration refresh.
     */
    private final ObjectProvider<AuthenticationThrottlingExecutionPlan> authenticationThrottlingExecutionPlan;

    /**
     * The meter registry that the metrics of authentication throttling are counted in, if any.
     */
    private final ObjectProvider<MeterRegistry> meterRegistry;
}
