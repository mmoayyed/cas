package org.apereo.cas.configuration.model.support.throttle;

import module java.base;
import org.apereo.cas.configuration.model.support.jpa.AbstractJpaProperties;
import org.apereo.cas.configuration.support.RequiresModule;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;

/**
 * This is {@link JdbcThrottleProperties}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@RequiresModule(name = "cas-server-support-throttle-jdbc")
@Getter
@Setter
@Accessors(chain = true)
public class JdbcThrottleProperties extends AbstractJpaProperties {
    @Serial
    private static final long serialVersionUID = -9199878384425691919L;

    /**
     * Whether failed authentication attempts and throttling locks are kept in the database.
     * When turned off, they are kept in memory.
     */
    private boolean enabled = true;

}
