package org.apereo.cas.config;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.features.CasFeatureModule;
import org.apereo.cas.ha.ClusterTopologyManager;
import org.apereo.cas.mongo.MongoDbClientRegistry;
import org.apereo.cas.mongo.MongoDbClusterTopologyManager;
import org.apereo.cas.util.spring.boot.ConditionalOnFeatureEnabled;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * This is {@link CasMongoDbCoreAutoConfiguration}.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@EnableConfigurationProperties(CasConfigurationProperties.class)
@AutoConfiguration
@ConditionalOnFeatureEnabled(feature = CasFeatureModule.FeatureCatalog.Monitoring, module = "mongo")
public class CasMongoDbCoreAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(name = "mongoDbClusterTopologyManager")
    public ClusterTopologyManager mongoDbClusterTopologyManager() {
        return new MongoDbClusterTopologyManager(MongoDbClientRegistry::registered);
    }
}
