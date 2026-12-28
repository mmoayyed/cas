package org.apereo.cas.configuration.model.support.javers;

import module java.base;
import org.apereo.cas.configuration.support.RequiresModule;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;
import org.springframework.boot.context.properties.NestedConfigurationProperty;

/**
 * This is {@link JaversProperties}.
 *
 * @author Misagh Moayyed
 * @since 7.1.0
 */
@RequiresModule(name = "cas-server-support-javers")
@Getter
@Setter
@Accessors(chain = true)
public class JaversProperties implements Serializable {
    @Serial
    private static final long serialVersionUID = 5599875416590735492L;

    /**
     * Family of sub-properties pertaining to MongoDb settings.
     */
    @NestedConfigurationProperty
    private JaversMongoDbProperties mongo = new JaversMongoDbProperties();

    /**
     * Family of sub-properties pertaining to SQL database settings.
     * The history is kept in this database, rather than in MongoDb, once its URL is defined.
     */
    @NestedConfigurationProperty
    private JaversJdbcProperties jdbc = new JaversJdbcProperties();
}
