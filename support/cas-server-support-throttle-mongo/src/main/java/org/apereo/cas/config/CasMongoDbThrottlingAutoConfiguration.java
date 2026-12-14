package org.apereo.cas.config;

import module java.base;
import org.apereo.cas.authentication.CasSSLContext;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.features.CasFeatureModule;
import org.apereo.cas.mongo.MongoDbConnectionFactory;
import org.apereo.cas.util.spring.boot.ConditionalOnFeatureEnabled;
import org.apereo.cas.web.support.MongoDbThrottledSubmissionsStore;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import lombok.val;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.ScopedProxyMode;
import org.springframework.data.mongodb.core.MongoOperations;

/**
 * This is {@link CasMongoDbThrottlingAutoConfiguration}, which keeps the failed attempts and locks of authentication
 * throttling in MongoDb.
 *
 * @author Misagh Moayyed
 * @since 5.3.0
 */
@EnableConfigurationProperties(CasConfigurationProperties.class)
@ConditionalOnFeatureEnabled(feature = CasFeatureModule.FeatureCatalog.Throttling, module = "mongo")
@AutoConfiguration(before = CasThrottlingAutoConfiguration.class)
public class CasMongoDbThrottlingAutoConfiguration {
    @Bean(defaultCandidate = false)
    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    @ConditionalOnMissingBean(name = "mongoDbThrottleTemplate")
    public MongoOperations mongoDbThrottleTemplate(
        final CasConfigurationProperties casProperties,
        @Qualifier(CasSSLContext.BEAN_NAME)
        final CasSSLContext casSslContext) {
        val factory = new MongoDbConnectionFactory(casSslContext.getSslContext());
        return factory.buildMongoTemplate(casProperties.getAuthn().getThrottle().getMongo());
    }

    @Bean
    @Lazy
    @ConditionalOnMissingBean(name = "mongoDbThrottleInitializer")
    public InitializingBean mongoDbThrottleInitializer(
        final CasConfigurationProperties casProperties,
        @Qualifier("mongoDbThrottleTemplate")
        final MongoOperations mongoDbThrottleTemplate) {
        return () -> {
            val mongo = casProperties.getAuthn().getThrottle().getMongo();
            MongoDbThrottledSubmissionsStore.createCollection(mongoDbThrottleTemplate, mongo.getCollection(), mongo.isDropCollection());
        };
    }

    @Bean
    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    @ConditionalOnMissingBean(name = ThrottledSubmissionsStore.BEAN_NAME)
    @DependsOn("mongoDbThrottleInitializer")
    public ThrottledSubmissionsStore<ThrottledSubmission> throttleSubmissionStore(
        final CasConfigurationProperties casProperties,
        @Qualifier("mongoDbThrottleTemplate")
        final MongoOperations mongoDbThrottleTemplate) {
        return new MongoDbThrottledSubmissionsStore(casProperties, mongoDbThrottleTemplate,
            casProperties.getAuthn().getThrottle().getMongo().getCollection());
    }
}
