package org.apereo.cas.configuration.model.support.javers;

import module java.base;
import org.apereo.cas.configuration.model.support.jpa.AbstractJpaProperties;
import org.apereo.cas.configuration.support.RequiresModule;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;

/**
 * This is {@link JaversJdbcProperties}.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@RequiresModule(name = "cas-server-support-javers")
@Getter
@Setter
@Accessors(chain = true)
public class JaversJdbcProperties extends AbstractJpaProperties {
    @Serial
    private static final long serialVersionUID = 6157302948811736425L;
}
