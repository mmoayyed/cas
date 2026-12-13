package org.apereo.cas.configuration.model.support.throttle;

import module java.base;
import org.apereo.cas.configuration.model.support.mongo.SingleCollectionMongoDbProperties;
import org.apereo.cas.configuration.support.RequiresModule;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;

/**
 * This is {@link MongoDbThrottleProperties}.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@RequiresModule(name = "cas-server-support-throttle-mongo")
@Getter
@Setter
@Accessors(chain = true)
public class MongoDbThrottleProperties extends SingleCollectionMongoDbProperties {
    @Serial
    private static final long serialVersionUID = -2185478419562823581L;

    public MongoDbThrottleProperties() {
        setCollection("MongoDbCasThrottleRepository");
    }
}
