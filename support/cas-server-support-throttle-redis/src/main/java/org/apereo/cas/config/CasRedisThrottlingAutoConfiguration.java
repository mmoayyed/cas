package org.apereo.cas.config;

import module java.base;
import org.apereo.cas.authentication.CasSSLContext;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.features.CasFeatureModule;
import org.apereo.cas.redis.core.CasRedisTemplate;
import org.apereo.cas.redis.core.DefaultCasRedisTemplate;
import org.apereo.cas.redis.core.RedisObjectFactory;
import org.apereo.cas.throttle.ConcurrentThrottledSubmissionsStore;
import org.apereo.cas.util.spring.beans.BeanCondition;
import org.apereo.cas.util.spring.beans.BeanSupplier;
import org.apereo.cas.util.spring.boot.ConditionalOnFeatureEnabled;
import org.apereo.cas.web.support.RedisThrottledSubmissionsStore;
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
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.RedisSerializer;

/**
 * This is {@link CasRedisThrottlingAutoConfiguration}, which keeps the failed attempts and locks of authentication
 * throttling in Redis.
 *
 * @author Misagh Moayyed
 * @since 6.1.0
 */
@EnableConfigurationProperties(CasConfigurationProperties.class)
@ConditionalOnFeatureEnabled(feature = CasFeatureModule.FeatureCatalog.Throttling, module = "redis")
@AutoConfiguration(before = CasThrottlingAutoConfiguration.class)
public class CasRedisThrottlingAutoConfiguration {
    private static final BeanCondition CONDITION = BeanCondition.on("cas.authn.throttle.redis.enabled").isTrue().evenIfMissing();

    @Bean(defaultCandidate = false)
    @ConditionalOnMissingBean(name = "redisThrottleConnectionFactory")
    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    public RedisConnectionFactory redisThrottleConnectionFactory(
        final ConfigurableApplicationContext applicationContext,
        @Qualifier(CasSSLContext.BEAN_NAME)
        final CasSSLContext casSslContext,
        final CasConfigurationProperties casProperties) {
        return BeanSupplier.of(RedisConnectionFactory.class)
            .when(CONDITION.given(applicationContext.getEnvironment()))
            .supply(Unchecked.supplier(() -> RedisObjectFactory.newRedisConnectionFactory(
                casProperties.getAuthn().getThrottle().getRedis(), casSslContext)))
            .otherwiseProxy()
            .get();
    }

    @Bean
    @ConditionalOnMissingBean(name = "throttleRedisTemplate")
    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    public CasRedisTemplate throttleRedisTemplate(
        final ConfigurableApplicationContext applicationContext,
        @Qualifier("redisThrottleConnectionFactory")
        final RedisConnectionFactory redisThrottleConnectionFactory) {
        return BeanSupplier.of(CasRedisTemplate.class)
            .when(CONDITION.given(applicationContext.getEnvironment()))
            .supply(() -> {
                val template = new DefaultCasRedisTemplate<String, String>();
                template.setConnectionFactory(redisThrottleConnectionFactory);
                template.setKeySerializer(RedisSerializer.string());
                template.setValueSerializer(RedisSerializer.string());
                template.setHashKeySerializer(RedisSerializer.string());
                template.setHashValueSerializer(RedisSerializer.string());
                return template;
            })
            .otherwiseProxy()
            .get();
    }

    @Bean
    @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
    @ConditionalOnMissingBean(name = ThrottledSubmissionsStore.BEAN_NAME)
    public ThrottledSubmissionsStore<ThrottledSubmission> throttleSubmissionStore(
        final ConfigurableApplicationContext applicationContext,
        @Qualifier("throttleRedisTemplate")
        final CasRedisTemplate throttleRedisTemplate,
        final CasConfigurationProperties casProperties) {
        return BeanSupplier.of(ThrottledSubmissionsStore.class)
            .when(CONDITION.given(applicationContext.getEnvironment()))
            .supply(() -> new RedisThrottledSubmissionsStore(casProperties, throttleRedisTemplate))
            .otherwise(() -> new ConcurrentThrottledSubmissionsStore(casProperties))
            .get();
    }
}
