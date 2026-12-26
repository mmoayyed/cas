package org.apereo.cas.config;

import module java.base;
import org.apereo.cas.aup.AcceptableUsagePolicyRepository;
import org.apereo.cas.aup.JdbcAcceptableUsagePolicyRepository;
import org.apereo.cas.aup.jpa.JpaAcceptableUsagePolicyRecord;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.features.CasFeatureModule;
import org.apereo.cas.configuration.support.JpaBeans;
import org.apereo.cas.jpa.JpaBeanFactory;
import org.apereo.cas.jpa.JpaConfigurationContext;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.spring.PseudoPlatformTransactionManager;
import org.apereo.cas.util.spring.beans.BeanContainer;
import org.apereo.cas.util.spring.beans.BeanSupplier;
import org.apereo.cas.util.spring.boot.ConditionalOnFeatureEnabled;
import lombok.val;
import org.jooq.lambda.Unchecked;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ScopedProxyMode;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.JpaVendorAdapter;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;
import jakarta.persistence.EntityManagerFactory;
import module java.sql;

/**
 * This is {@link CasAcceptableUsagePolicyJdbcAutoConfiguration} that stores AUP decisions in a relational database,
 * through JPA, in a table that CAS manages.
 *
 * @author Misagh Moayyed
 * @since 5.2.0
 */
@EnableConfigurationProperties(CasConfigurationProperties.class)
@ConditionalOnFeatureEnabled(feature = CasFeatureModule.FeatureCatalog.AcceptableUsagePolicy, module = "jdbc")
@AutoConfiguration
public class CasAcceptableUsagePolicyJdbcAutoConfiguration {

    @Bean
    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    @ConditionalOnMissingBean(name = "acceptableUsagePolicyDataSource")
    public DataSource acceptableUsagePolicyDataSource(
        final ConfigurableApplicationContext applicationContext,
        final CasConfigurationProperties casProperties) {
        return BeanSupplier.of(DataSource.class)
            .when(AcceptableUsagePolicyRepository.CONDITION_AUP_ENABLED.given(applicationContext.getEnvironment()))
            .supply(() -> JpaBeans.newDataSource(casProperties.getAcceptableUsagePolicy().getJdbc()))
            .otherwiseProxy()
            .get();
    }

    @Bean
    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    public JpaVendorAdapter jpaAcceptableUsagePolicyVendorAdapter(
        final ConfigurableApplicationContext applicationContext,
        @Qualifier(JpaBeanFactory.DEFAULT_BEAN_NAME)
        final JpaBeanFactory jpaBeanFactory,
        final CasConfigurationProperties casProperties) {
        return BeanSupplier.of(JpaVendorAdapter.class)
            .when(AcceptableUsagePolicyRepository.CONDITION_AUP_ENABLED.given(applicationContext.getEnvironment()))
            .supply(() -> jpaBeanFactory.newJpaVendorAdapter(casProperties.getJdbc()))
            .otherwiseProxy()
            .get();
    }

    @Bean
    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    public BeanContainer<String> jpaAcceptableUsagePolicyPackagesToScan() {
        return BeanContainer.of(CollectionUtils.wrapSet(JpaAcceptableUsagePolicyRecord.class.getPackage().getName()));
    }

    @Bean
    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    public EntityManagerFactory acceptableUsagePolicyEntityManagerFactory(
        final ConfigurableApplicationContext applicationContext,
        @Qualifier("jpaAcceptableUsagePolicyVendorAdapter")
        final JpaVendorAdapter jpaAcceptableUsagePolicyVendorAdapter,
        @Qualifier("acceptableUsagePolicyDataSource")
        final DataSource acceptableUsagePolicyDataSource,
        @Qualifier("jpaAcceptableUsagePolicyPackagesToScan")
        final BeanContainer<String> jpaAcceptableUsagePolicyPackagesToScan,
        @Qualifier(JpaBeanFactory.DEFAULT_BEAN_NAME)
        final JpaBeanFactory jpaBeanFactory,
        final CasConfigurationProperties casProperties) {
        return BeanSupplier.of(EntityManagerFactory.class)
            .when(AcceptableUsagePolicyRepository.CONDITION_AUP_ENABLED.given(applicationContext.getEnvironment()))
            .supply(Unchecked.supplier(() -> {
                val ctx = JpaConfigurationContext.builder()
                    .jpaVendorAdapter(jpaAcceptableUsagePolicyVendorAdapter)
                    .persistenceUnitName("jpaAcceptableUsagePolicyContext")
                    .dataSource(acceptableUsagePolicyDataSource)
                    .packagesToScan(jpaAcceptableUsagePolicyPackagesToScan.toSet())
                    .build();
                return Objects.requireNonNull(jpaBeanFactory.newEntityManagerFactoryBean(ctx,
                    casProperties.getAcceptableUsagePolicy().getJdbc()).getObject());
            }))
            .otherwiseProxy()
            .get();
    }

    @Bean
    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    public PlatformTransactionManager jdbcAcceptableUsagePolicyTransactionManager(
        final ConfigurableApplicationContext applicationContext,
        @Qualifier("acceptableUsagePolicyEntityManagerFactory")
        final EntityManagerFactory acceptableUsagePolicyEntityManagerFactory) {
        return BeanSupplier.of(PlatformTransactionManager.class)
            .when(AcceptableUsagePolicyRepository.CONDITION_AUP_ENABLED.given(applicationContext.getEnvironment()))
            .supply(() -> new JpaTransactionManager(acceptableUsagePolicyEntityManagerFactory))
            .otherwise(PseudoPlatformTransactionManager::new)
            .get();
    }

    @ConditionalOnMissingBean(name = "jdbcAcceptableUsagePolicyTransactionTemplate")
    @Bean
    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    public TransactionOperations jdbcAcceptableUsagePolicyTransactionTemplate(
        final ConfigurableApplicationContext applicationContext,
        @Qualifier("jdbcAcceptableUsagePolicyTransactionManager")
        final PlatformTransactionManager jdbcAcceptableUsagePolicyTransactionManager,
        final CasConfigurationProperties casProperties) {
        return BeanSupplier.of(TransactionOperations.class)
            .when(AcceptableUsagePolicyRepository.CONDITION_AUP_ENABLED.given(applicationContext.getEnvironment()))
            .supply(() -> {
                val t = new TransactionTemplate(jdbcAcceptableUsagePolicyTransactionManager);
                t.setIsolationLevelName(casProperties.getAcceptableUsagePolicy().getJdbc().getIsolationLevelName());
                t.setPropagationBehaviorName(casProperties.getAcceptableUsagePolicy().getJdbc().getPropagationBehaviorName());
                return t;
            })
            .otherwiseProxy()
            .get();
    }

    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    @Bean
    public AcceptableUsagePolicyRepository acceptableUsagePolicyRepository(
        final ConfigurableApplicationContext applicationContext,
        @Qualifier("acceptableUsagePolicyEntityManagerFactory")
        final EntityManagerFactory acceptableUsagePolicyEntityManagerFactory,
        @Qualifier("jdbcAcceptableUsagePolicyTransactionTemplate")
        final TransactionOperations jdbcAcceptableUsagePolicyTransactionTemplate,
        final CasConfigurationProperties casProperties) {
        return BeanSupplier.of(AcceptableUsagePolicyRepository.class)
            .when(AcceptableUsagePolicyRepository.CONDITION_AUP_ENABLED.given(applicationContext.getEnvironment()))
            .supply(() -> new JdbcAcceptableUsagePolicyRepository(
                casProperties.getAcceptableUsagePolicy(),
                SharedEntityManagerCreator.createSharedEntityManager(acceptableUsagePolicyEntityManagerFactory),
                jdbcAcceptableUsagePolicyTransactionTemplate))
            .otherwise(AcceptableUsagePolicyRepository::noOp)
            .get();
    }
}
