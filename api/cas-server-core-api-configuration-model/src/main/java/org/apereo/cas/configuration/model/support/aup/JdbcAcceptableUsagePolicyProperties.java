package org.apereo.cas.configuration.model.support.aup;

import module java.base;
import org.apereo.cas.configuration.model.support.jpa.AbstractJpaProperties;
import org.apereo.cas.configuration.support.RequiresModule;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;

/**
 * This is {@link JdbcAcceptableUsagePolicyProperties}.
 * Acceptable usage policy decisions are kept in a table of their own that CAS manages, created and updated
 * according to the schema generation setting of the database.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@RequiresModule(name = "cas-server-support-aup-jdbc")
@Getter
@Setter
@Accessors(chain = true)
public class JdbcAcceptableUsagePolicyProperties extends AbstractJpaProperties {

    @Serial
    private static final long serialVersionUID = -1325011278378393385L;

    /**
     * The table name in the database that holds the AUP attribute to update for the user.
     *
     * @deprecated Since 8.2.0; decisions are kept in a table that CAS manages, and this setting is ignored.
     */
    @Deprecated(since = "8.2.0", forRemoval = true)
    private String tableName;

    /**
     * The column to store the AUP attribute.
     *
     * @deprecated Since 8.2.0; decisions are kept in a table that CAS manages, and this setting is ignored.
     */
    @Deprecated(since = "8.2.0", forRemoval = true)
    private String aupColumn;

    /**
     * The column to identify the principal.
     *
     * @deprecated Since 8.2.0; decisions are kept in a table that CAS manages, and this setting is ignored.
     */
    @Deprecated(since = "8.2.0", forRemoval = true)
    private String principalIdColumn = "username";

    /**
     * The profile attribute whose value identifies the user whose decision is kept. If empty, the principal ID is used.
     */
    private String principalIdAttribute;

    /**
     * The query template to update the AUP attribute.
     *
     * @deprecated Since 8.2.0; decisions are kept in a table that CAS manages, and this setting is ignored.
     */
    @Deprecated(since = "8.2.0", forRemoval = true)
    private String sqlUpdate = "UPDATE %s SET %s=true WHERE %s=?";

    /**
     * The query template to search for the AUP attribute.
     *
     * @deprecated Since 8.2.0; decisions are kept in a table that CAS manages, and this setting is ignored.
     */
    @Deprecated(since = "8.2.0", forRemoval = true)
    private String sqlSelect = "SELECT %s FROM %s WHERE %s=?";
}
