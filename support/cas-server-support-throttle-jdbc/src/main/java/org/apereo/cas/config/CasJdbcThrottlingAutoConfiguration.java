package org.apereo.cas.config;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.features.CasFeatureModule;
import org.apereo.cas.configuration.support.CloseableDataSource;
import org.apereo.cas.configuration.support.JpaBeans;
import org.apereo.cas.jpa.JpaBeanFactory;
import org.apereo.cas.jpa.JpaConfigurationContext;
import org.apereo.cas.throttle.ConcurrentThrottledSubmissionsStore;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.spring.beans.BeanCondition;
import org.apereo.cas.util.spring.beans.BeanContainer;
import org.apereo.cas.util.spring.beans.BeanSupplier;
import org.apereo.cas.util.spring.boot.ConditionalOnFeatureEnabled;
import org.apereo.cas.web.support.JpaThrottledSubmission;
import org.apereo.cas.web.support.JpaThrottledSubmissionsStore;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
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
import org.springframework.transaction.support.TransactionTemplate;
import jakarta.persistence.EntityManagerFactory;

/**
 * This is {@link CasJdbcThrottlingAutoConfiguration}, which keeps the failed attempts and locks of authentication
 * throttling in a relational database.
 *
 * @author Misagh Moayyed
 * @since 5.0.0
 */
@EnableConfigurationProperties(CasConfigurationProperties.class)
@ConditionalOnFeatureEnabled(feature = CasFeatureModule.FeatureCatalog.Throttling, module = "jdbc")
@AutoConfiguration(before = CasThrottlingAutoConfiguration.class)
public class CasJdbcThrottlingAutoConfiguration {
    private static final BeanCondition CONDITION = BeanCondition.on("cas.authn.throttle.jdbc.enabled").isTrue().evenIfMissing();

    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    @Bean
    @ConditionalOnMissingBean(name = "dataSourceThrottle")
    public CloseableDataSource dataSourceThrottle(
        final ConfigurableApplicationContext applicationContext,
        final CasConfigurationProperties casProperties) {
        return BeanSupplier.of(CloseableDataSource.class)
            .when(CONDITION.given(applicationContext.getEnvironment()))
            .supply(() -> JpaBeans.newDataSource(casProperties.getAuthn().getThrottle().getJdbc()))
            .otherwiseProxy()
            .get();
    }

    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    @Bean
    @ConditionalOnMissingBean(name = "jpaThrottleVendorAdapter")
    public JpaVendorAdapter jpaThrottleVendorAdapter(
        final ConfigurableApplicationContext applicationContext,
        @Qualifier(JpaBeanFactory.DEFAULT_BEAN_NAME) final JpaBeanFactory jpaBeanFactory,
        final CasConfigurationProperties casProperties) {
        return BeanSupplier.of(JpaVendorAdapter.class)
            .when(CONDITION.given(applicationContext.getEnvironment()))
            .supply(() -> jpaBeanFactory.newJpaVendorAdapter(casProperties.getJdbc()))
            .otherwiseProxy()
            .get();
    }

    @Bean
    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    @ConditionalOnMissingBean(name = "jpaThrottlePackagesToScan")
    public BeanContainer<String> jpaThrottlePackagesToScan() {
        return BeanContainer.of(CollectionUtils.wrapSet(JpaThrottledSubmission.class.getPackage().getName()));
    }

    @Bean
    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    @ConditionalOnMissingBean(name = "throttleEntityManagerFactory")
    public EntityManagerFactory throttleEntityManagerFactory(
        final ConfigurableApplicationContext applicationContext,
        @Qualifier("jpaThrottleVendorAdapter") final JpaVendorAdapter jpaThrottleVendorAdapter,
        @Qualifier("dataSourceThrottle") final CloseableDataSource dataSourceThrottle,
        @Qualifier("jpaThrottlePackagesToScan") final BeanContainer<String> jpaThrottlePackagesToScan,
        @Qualifier(JpaBeanFactory.DEFAULT_BEAN_NAME) final JpaBeanFactory jpaBeanFactory,
        final CasConfigurationProperties casProperties) {
        return BeanSupplier.of(EntityManagerFactory.class)
            .when(CONDITION.given(applicationContext.getEnvironment()))
            .supply(Unchecked.supplier(() -> {
                val ctx = JpaConfigurationContext.builder()
                    .jpaVendorAdapter(jpaThrottleVendorAdapter)
                    .persistenceUnitName("jpaThrottleContext")
                    .dataSource(dataSourceThrottle)
                    .packagesToScan(jpaThrottlePackagesToScan.toSet())
                    .build();
                return Objects.requireNonNull(jpaBeanFactory.newEntityManagerFactoryBean(ctx,
                    casProperties.getAuthn().getThrottle().getJdbc()).getObject());
            }))
            .otherwiseProxy()
            .get();
    }

    @Bean
    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    @ConditionalOnMissingBean(name = "transactionManagerThrottle")
    public PlatformTransactionManager transactionManagerThrottle(
        final ConfigurableApplicationContext applicationContext,
        @Qualifier("throttleEntityManagerFactory") final EntityManagerFactory emf) {
        return BeanSupplier.of(PlatformTransactionManager.class)
            .when(CONDITION.given(applicationContext.getEnvironment()))
            .supply(() -> new JpaTransactionManager(emf))
            .otherwiseProxy()
            .get();
    }

    @Bean
    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    @ConditionalOnMissingBean(name = ThrottledSubmissionsStore.BEAN_NAME)
    public ThrottledSubmissionsStore<ThrottledSubmission> throttleSubmissionStore(
        final ConfigurableApplicationContext applicationContext,
        @Qualifier("throttleEntityManagerFactory") final EntityManagerFactory emf,
        @Qualifier("transactionManagerThrottle") final PlatformTransactionManager transactionManagerThrottle,
        final CasConfigurationProperties casProperties) {
        return BeanSupplier.of(ThrottledSubmissionsStore.class)
            .when(CONDITION.given(applicationContext.getEnvironment()))
            .supply(() -> new JpaThrottledSubmissionsStore(casProperties,
                SharedEntityManagerCreator.createSharedEntityManager(emf), new TransactionTemplate(transactionManagerThrottle)))
            .otherwise(() -> new ConcurrentThrottledSubmissionsStore(casProperties))
            .get();
    }
}
