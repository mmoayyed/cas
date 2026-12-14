package org.apereo.cas.config;

import module java.base;
import org.apereo.cas.audit.AuditTrailExecutionPlanConfigurer;
import org.apereo.cas.audit.DynamoDbAuditTrailManager;
import org.apereo.cas.audit.DynamoDbAuditTrailManagerFacilitator;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.features.CasFeatureModule;
import org.apereo.cas.dynamodb.AmazonDynamoDbClientFactory;
import org.apereo.cas.util.spring.boot.ConditionalOnFeatureEnabled;
import lombok.val;
import org.apereo.inspektr.audit.AuditTrailManager;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.ScopedProxyMode;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

/**
 * This is {@link CasSupportDynamoDbAuditAutoConfiguration}.
 *
 * @author Misagh Moayyed
 * @since 6.1.0
 */
@EnableConfigurationProperties(CasConfigurationProperties.class)
@ConditionalOnFeatureEnabled(feature = CasFeatureModule.FeatureCatalog.Audit, module = "dynamodb")
@AutoConfiguration
public class CasSupportDynamoDbAuditAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(name = "dynamoDbAuditTrailManager")
    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    public AuditTrailManager dynamoDbAuditTrailManager(
        final CasConfigurationProperties casProperties,
        @Qualifier("dynamoDbAuditTrailManagerFacilitator")
        final DynamoDbAuditTrailManagerFacilitator dynamoDbAuditTrailManagerFacilitator) {
        val db = casProperties.getAudit().getDynamoDb();
        return new DynamoDbAuditTrailManager(dynamoDbAuditTrailManagerFacilitator, db.isAsynchronous());
    }

    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    @Bean
    @ConditionalOnMissingBean(name = "amazonDynamoDbAuditTrailManagerClient")
    public DynamoDbClient amazonDynamoDbAuditTrailManagerClient(final CasConfigurationProperties casProperties) {
        val db = casProperties.getAudit().getDynamoDb();
        val factory = new AmazonDynamoDbClientFactory();
        return factory.createAmazonDynamoDb(db);
    }

    @Bean
    @ConditionalOnMissingBean(name = "dynamoDbAuditTrailManagerInitializer")
    public InitializingBean dynamoDbAuditTrailManagerInitializer(
        @Qualifier("amazonDynamoDbAuditTrailManagerClient")
        final DynamoDbClient amazonDynamoDbAuditTrailManagerClient,
        final CasConfigurationProperties casProperties) {
        return () -> {
            val db = casProperties.getAudit().getDynamoDb();
            if (!db.isPreventTableCreationOnStartup()) {
                new DynamoDbAuditTrailManagerFacilitator(db, amazonDynamoDbAuditTrailManagerClient).createTable(db.isDropTablesOnStartup());
            }
        };
    }

    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    @Bean
    @DependsOn("dynamoDbAuditTrailManagerInitializer")
    @ConditionalOnMissingBean(name = "dynamoDbAuditTrailManagerFacilitator")
    public DynamoDbAuditTrailManagerFacilitator dynamoDbAuditTrailManagerFacilitator(
        @Qualifier("amazonDynamoDbAuditTrailManagerClient")
        final DynamoDbClient amazonDynamoDbAuditTrailManagerClient,
        final CasConfigurationProperties casProperties) {
        return new DynamoDbAuditTrailManagerFacilitator(casProperties.getAudit().getDynamoDb(), amazonDynamoDbAuditTrailManagerClient);
    }

    @Bean
    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    @ConditionalOnMissingBean(name = "dynamoDbAuditTrailExecutionPlanConfigurer")
    public AuditTrailExecutionPlanConfigurer dynamoDbAuditTrailExecutionPlanConfigurer(
        @Qualifier("dynamoDbAuditTrailManager")
        final AuditTrailManager dynamoDbAuditTrailManager) {
        return plan -> plan.registerAuditTrailManager(dynamoDbAuditTrailManager);
    }
}
