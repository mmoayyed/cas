package org.apereo.cas.config;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.features.CasFeatureModule;
import org.apereo.cas.discovery.CasServerProfileCustomizer;
import org.apereo.cas.util.spring.boot.ConditionalOnFeatureEnabled;
import lombok.val;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ScopedProxyMode;
import org.springframework.util.ClassUtils;

/**
 * This is {@link CasJpaUtilAutoConfiguration}.
 * This will import {@link DataSourceAutoConfiguration}
 * but only conditionally, if a datasource url is found in properties.
 *
 * @author Misagh Moayyed
 * @since 8.0.0
 */
@ConditionalOnFeatureEnabled(feature = CasFeatureModule.FeatureCatalog.JDBC)
@AutoConfiguration
public class CasJpaUtilAutoConfiguration {

    @Configuration(value = "CasJpaUtilDiscoveryConfiguration", proxyBeanMethods = false)
    @EnableConfigurationProperties(CasConfigurationProperties.class)
    @ConditionalOnClass(CasServerProfileCustomizer.class)
    @ConditionalOnFeatureEnabled(feature = CasFeatureModule.FeatureCatalog.Discovery)
    static class CasJpaUtilDiscoveryConfiguration {
        private static final List<String> JDBC_DRIVERS = List.of(
            "org.postgresql.Driver",
            "com.mysql.cj.jdbc.Driver",
            "oracle.jdbc.driver.OracleDriver",
            "com.microsoft.sqlserver.jdbc.SQLServerDriver",
            "org.mariadb.jdbc.Driver"
        );

        private static final List<String> HIBERNATE_DIALECTS = List.of(
            "org.hibernate.dialect.PostgreSQLDialect",
            "org.hibernate.dialect.MySQLDialect",
            "org.hibernate.dialect.OracleDialect",
            "org.hibernate.dialect.SQLServerDialect",
            "org.hibernate.dialect.MariaDBDialect"
        );

        /**
         * Report the JDBC drivers and Hibernate dialects of the deployment in the discovery profile.
         * Drivers are not part of the CAS modules that use a database, so only the classes
         * present on the class path are listed.
         *
         * @param casProperties the CAS properties
         * @return the customizer
         */
        @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
        @ConditionalOnMissingBean(name = "jpaUtilCasServerProfileCustomizer")
        @Bean
        public CasServerProfileCustomizer jpaUtilCasServerProfileCustomizer(
            final CasConfigurationProperties casProperties) {
            return (profile, request, response) -> {
                val classLoader = CasJpaUtilAutoConfiguration.class.getClassLoader();
                val drivers = JDBC_DRIVERS.stream().filter(name -> ClassUtils.isPresent(name, classLoader)).toList();
                val dialects = HIBERNATE_DIALECTS.stream().filter(name -> ClassUtils.isPresent(name, classLoader)).toList();
                profile.getDetails().put("jdbcInfo",
                    Map.of("drivers", drivers, "dialects", dialects));
            };
        }
    }
}
