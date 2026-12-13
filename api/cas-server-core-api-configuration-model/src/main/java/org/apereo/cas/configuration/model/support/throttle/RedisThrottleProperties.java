package org.apereo.cas.configuration.model.support.throttle;

import module java.base;
import org.apereo.cas.configuration.model.support.redis.BaseRedisProperties;
import org.apereo.cas.configuration.support.RequiresModule;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;

/**
 * This is {@link RedisThrottleProperties}.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@RequiresModule(name = "cas-server-support-throttle-redis")
@Getter
@Setter
@Accessors(chain = true)
public class RedisThrottleProperties extends BaseRedisProperties {
    @Serial
    private static final long serialVersionUID = 4370981521384763309L;
}
