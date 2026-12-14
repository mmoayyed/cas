package org.apereo.cas.config;

import module java.base;
import org.apereo.cas.authentication.CasSSLContext;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.features.CasFeatureModule;
import org.apereo.cas.consent.ConsentRepositoryBuilder;
import org.apereo.cas.consent.MongoDbConsentRepository;
import org.apereo.cas.consent.TenantConsentRepositoryBuilder;
import org.apereo.cas.consent.TenantMongoDbConsentRepositoryBuilder;
import org.apereo.cas.mongo.MongoDbConnectionFactory;
import org.apereo.cas.util.spring.beans.BeanCondition;
import org.apereo.cas.util.spring.beans.BeanSupplier;
import org.apereo.cas.util.spring.boot.ConditionalOnFeatureEnabled;
import lombok.val;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.ScopedProxyMode;
import org.springframework.data.mongodb.core.MongoOperations;

/**
 * This is {@link CasConsentMongoDbAutoConfiguration}.
 *
 * @author Misagh Moayyed
 * @since 5.2.0
 */
@EnableConfigurationProperties(CasConfigurationProperties.class)
@ConditionalOnFeatureEnabled(feature = CasFeatureModule.FeatureCatalog.Consent, module = "mongo")
@AutoConfiguration
public class CasConsentMongoDbAutoConfiguration {
    private static final BeanCondition CONDITION = BeanCondition.on("cas.consent.mongo.enabled").isTrue().evenIfMissing();

    @Bean(defaultCandidate = false)
    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    @ConditionalOnMissingBean(name = "mongoDbConsentTemplate")
    public MongoOperations mongoDbConsentTemplate(
        final ConfigurableApplicationContext applicationContext,
        final CasConfigurationProperties casProperties,
        @Qualifier(CasSSLContext.BEAN_NAME) final CasSSLContext casSslContext) {
        return BeanSupplier.of(MongoOperations.class)
            .when(CONDITION.given(applicationContext.getEnvironment()))
            .supply(() -> new MongoDbConnectionFactory(casSslContext.getSslContext()).buildMongoTemplate(casProperties.getConsent().getMongo()))
            .otherwiseProxy()
            .get();
    }

    @Bean
    @ConditionalOnMissingBean(name = "mongoDbConsentInitializer")
    public InitializingBean mongoDbConsentInitializer(
        final CasConfigurationProperties casProperties,
        @Qualifier("mongoDbConsentTemplate") final MongoOperations mongoDbConsentTemplate) {
        return () -> {
            if (BeanSupplier.isNotProxy(mongoDbConsentTemplate)) {
                val mongo = casProperties.getConsent().getMongo();
                MongoDbConnectionFactory.createCollection(mongoDbConsentTemplate, mongo.getCollection(), mongo.isDropCollection());
            }
        };
    }

    @Bean
    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    @ConditionalOnMissingBean(name = "mongoDbConsentRepositoryBuilder")
    @DependsOn("mongoDbConsentInitializer")
    public ConsentRepositoryBuilder mongoDbConsentRepositoryBuilder(
        final ConfigurableApplicationContext applicationContext,
        final CasConfigurationProperties casProperties,
        @Qualifier("mongoDbConsentTemplate") final MongoOperations mongoDbConsentTemplate) {
        return BeanSupplier.of(ConsentRepositoryBuilder.class)
            .when(CONDITION.given(applicationContext.getEnvironment()))
            .supply(() -> () -> new MongoDbConsentRepository(mongoDbConsentTemplate, casProperties.getConsent().getMongo().getCollection()))
            .otherwiseProxy()
            .get();
    }

    @Configuration(value = "CasConsentMongoDbMultitenancyConfiguration", proxyBeanMethods = false)
    @ConditionalOnFeatureEnabled(feature = CasFeatureModule.FeatureCatalog.Multitenancy)
    @EnableConfigurationProperties(CasConfigurationProperties.class)
    static class CasConsentMongoDbMultitenancyConfiguration {

        @Bean
        @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
        @ConditionalOnMissingBean(name = "mongoDbConsentMultitenancyRepositoryBuilder")
        public TenantConsentRepositoryBuilder mongoDbConsentMultitenancyRepositoryBuilder(
            final ConfigurableApplicationContext applicationContext,
            @Qualifier(CasSSLContext.BEAN_NAME) final CasSSLContext casSslContext) {

            return BeanSupplier.of(TenantConsentRepositoryBuilder.class)
                .when(BeanCondition.on("cas.multitenancy.core.enabled").isTrue().given(applicationContext))
                .supply(() -> new TenantMongoDbConsentRepositoryBuilder(casSslContext))
                .otherwise(TenantConsentRepositoryBuilder::noOp)
                .get();
        }
    }
}
