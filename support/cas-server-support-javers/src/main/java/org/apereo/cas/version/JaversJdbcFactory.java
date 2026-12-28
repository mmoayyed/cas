package org.apereo.cas.version;

import module java.base;
import org.apereo.cas.configuration.model.support.javers.JaversJdbcProperties;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.apache.commons.lang3.Strings;
import org.javers.core.Javers;
import org.javers.core.JaversBuilder;
import org.javers.repository.sql.DialectName;
import org.javers.repository.sql.SqlRepositoryBuilder;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.jdbc.support.MetaDataAccessException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.interceptor.DefaultTransactionAttribute;
import org.springframework.transaction.interceptor.MatchAlwaysTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;
import java.sql.DatabaseMetaData;

/**
 * Creates {@link Javers} instances that keep their history in a SQL database.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@UtilityClass
public class JaversJdbcFactory {
    private static final Map<String, DialectName> DIALECTS = Map.of(
        "H2", DialectName.H2,
        "PostgreSQL", DialectName.POSTGRES,
        "MySQL", DialectName.MYSQL,
        "MariaDB", DialectName.MYSQL,
        "Oracle", DialectName.ORACLE,
        "Microsoft SQL Server", DialectName.MSSQL);

    /**
     * Create the instance, and the tables it needs unless the settings leave the schema alone. Javers never commits,
     * rolls back or closes the connection it is given, so each call to the instance runs in a transaction of the
     * given manager, which does. Javers would remember the keys of rows that a transaction rolls back, so its cache
     * of keys is turned off.
     *
     * @param javersBuilder      the builder of the instance, which is given its repository here
     * @param dataSource         the data source of the history
     * @param transactionManager the transaction manager of the data source
     * @param jdbc               the settings of the database
     * @return the instance
     * @throws MetaDataAccessException if the database cannot be reached
     */
    public Javers newJavers(final JaversBuilder javersBuilder,
                            final DataSource dataSource,
                            final PlatformTransactionManager transactionManager,
                            final JaversJdbcProperties jdbc)
            throws MetaDataAccessException {
        val repository = SqlRepositoryBuilder.sqlRepository()
            .withConnectionProvider(() -> DataSourceUtils.getConnection(dataSource))
            .withDialect(determineDialect(dataSource))
            .withSchema(jdbc.getDefaultSchema())
            .withSchemaManagementEnabled(!Strings.CI.equalsAny(jdbc.getDdlAuto(), "none", "validate"))
            .withGlobalIdCacheDisabled(true)
            .build();

        val transaction = new DefaultTransactionAttribute();
        transaction.setIsolationLevelName(jdbc.getIsolationLevelName());
        transaction.setPropagationBehaviorName(jdbc.getPropagationBehaviorName());
        val javers = new TransactionTemplate(transactionManager, transaction).execute(_ ->
            javersBuilder.registerJaversRepository(repository).build());

        val attributes = new MatchAlwaysTransactionAttributeSource();
        attributes.setTransactionAttribute(transaction);
        val proxyFactory = new ProxyFactory(Javers.class, new TransactionInterceptor(transactionManager, attributes));
        proxyFactory.setTarget(javers);
        return (Javers) proxyFactory.getProxy(Javers.class.getClassLoader());
    }

    private static DialectName determineDialect(final DataSource dataSource) throws MetaDataAccessException {
        val product = JdbcUtils.extractDatabaseMetaData(dataSource, DatabaseMetaData::getDatabaseProductName);
        return Optional.ofNullable(DIALECTS.get(product))
            .orElseThrow(() -> new IllegalArgumentException("Service history cannot be kept in a %s database; use one of %s"
                .formatted(product, DIALECTS.keySet())));
    }
}
