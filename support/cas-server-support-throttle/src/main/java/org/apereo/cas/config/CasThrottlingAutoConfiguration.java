package org.apereo.cas.config;

import module java.base;
import org.apereo.cas.audit.AuditTrailExecutionPlan;
import org.apereo.cas.authentication.principal.PrincipalResolver;
import org.apereo.cas.authentication.principal.attribute.PersonAttributeDao;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.features.CasFeatureModule;
import org.apereo.cas.notifications.CommunicationsManager;
import org.apereo.cas.throttle.AbstractThrottledSubmissionHandlerInterceptorAdapter;
import org.apereo.cas.throttle.AuthenticationThrottlingExecutionPlan;
import org.apereo.cas.throttle.AuthenticationThrottlingExecutionPlanConfigurer;
import org.apereo.cas.throttle.AuthenticationThrottlingHealthIndicator;
import org.apereo.cas.throttle.AuthenticationThrottlingMetrics;
import org.apereo.cas.throttle.AuthenticationThrottlingSuccessListener;
import org.apereo.cas.throttle.ConcurrentThrottledSubmissionsStore;
import org.apereo.cas.throttle.DefaultAuthenticationThrottlingExecutionPlan;
import org.apereo.cas.throttle.DefaultThrottledRequestResponseHandler;
import org.apereo.cas.throttle.DefaultThrottledSubmissionHandlerInterceptorAdapter;
import org.apereo.cas.throttle.InMemoryThrottledSubmissionCleaner;
import org.apereo.cas.throttle.ThrottledRequestExecutor;
import org.apereo.cas.throttle.ThrottledRequestFilter;
import org.apereo.cas.throttle.ThrottledRequestResponseHandler;
import org.apereo.cas.throttle.ThrottledSubmissionHandlerConfigurationContext;
import org.apereo.cas.throttle.ThrottledSubmissionHandlerEndpoint;
import org.apereo.cas.throttle.ThrottledSubmissionNotificationReceiver;
import org.apereo.cas.throttle.ThrottledSubmissionsStatistics;
import org.apereo.cas.util.spring.beans.BeanCondition;
import org.apereo.cas.util.spring.beans.BeanSupplier;
import org.apereo.cas.util.spring.boot.ConditionalOnFeatureEnabled;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionHandlerInterceptor;
import org.apereo.cas.web.support.ThrottledSubmissionReceiver;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.actuate.autoconfigure.endpoint.condition.ConditionalOnAvailableEndpoint;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.ScopedProxyMode;

/**
 * This is {@link CasThrottlingAutoConfiguration}.
 *
 * @author Misagh Moayyed
 * @since 5.0.0
 */
@EnableConfigurationProperties(CasConfigurationProperties.class)
@Slf4j
@ConditionalOnFeatureEnabled(feature = CasFeatureModule.FeatureCatalog.Throttling)
@AutoConfiguration
public class CasThrottlingAutoConfiguration {

    @Configuration(value = "CasThrottlingInterceptorConfiguration", proxyBeanMethods = false)
    @EnableConfigurationProperties(CasConfigurationProperties.class)
    static class CasThrottlingInterceptorConfiguration {
        @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
        @ConditionalOnMissingBean(name = ThrottledSubmissionHandlerInterceptor.BEAN_NAME)
        @Bean
        public ThrottledSubmissionHandlerInterceptor authenticationThrottle(
            final CasConfigurationProperties casProperties,
            @Qualifier("authenticationThrottlingConfigurationContext")
            final ThrottledSubmissionHandlerConfigurationContext authenticationThrottlingConfigurationContext) {
            AbstractThrottledSubmissionHandlerInterceptorAdapter.verifyFailureThrottlingSettings(casProperties);
            val throttle = casProperties.getAuthn().getThrottle();
            val failure = throttle.getFailure();
            val failureThrottling = failure.getRangeSeconds() > 0 && failure.getThreshold() > 0;
            val capacityThrottling = throttle.getBucket4j().isEnabled() && !throttle.getBucket4j().getBandwidth().isEmpty();
            if (!failureThrottling && !capacityThrottling) {
                LOGGER.trace("Authentication throttling is disabled since neither failure nor capacity throttling is defined");
                return ThrottledSubmissionHandlerInterceptor.noOp();
            }
            return new DefaultThrottledSubmissionHandlerInterceptorAdapter(authenticationThrottlingConfigurationContext);
        }
    }

    @Configuration(value = "CasThrottlingContextConfiguration", proxyBeanMethods = false)
    @EnableConfigurationProperties(CasConfigurationProperties.class)
    static class CasThrottlingContextConfiguration {

        @Bean
        @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
        @ConditionalOnMissingBean(name = "authenticationThrottlingConfigurationContext")
        public ThrottledSubmissionHandlerConfigurationContext authenticationThrottlingConfigurationContext(
            final ConfigurableApplicationContext applicationContext,
            @Qualifier(AuditTrailExecutionPlan.BEAN_NAME)
            final AuditTrailExecutionPlan auditTrailExecutionPlan,
            final CasConfigurationProperties casProperties,
            @Qualifier(ThrottledRequestResponseHandler.BEAN_NAME)
            final ThrottledRequestResponseHandler throttledRequestResponseHandler,
            @Qualifier(ThrottledRequestExecutor.DEFAULT_BEAN_NAME)
            final ThrottledRequestExecutor throttledRequestExecutor,
            @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
            final ThrottledSubmissionsStore throttledSubmissionStore,
            @Qualifier(AuthenticationThrottlingExecutionPlan.BEAN_NAME)
            final ObjectProvider<AuthenticationThrottlingExecutionPlan> authenticationThrottlingExecutionPlan,
            final ObjectProvider<MeterRegistry> meterRegistry) {
            return ThrottledSubmissionHandlerConfigurationContext.builder()
                .casProperties(casProperties)
                .throttledSubmissionStore(throttledSubmissionStore)
                .auditTrailExecutionPlan(auditTrailExecutionPlan)
                .throttledRequestResponseHandler(throttledRequestResponseHandler)
                .throttledRequestExecutor(throttledRequestExecutor)
                .applicationContext(applicationContext)
                .authenticationThrottlingExecutionPlan(authenticationThrottlingExecutionPlan)
                .meterRegistry(meterRegistry)
                .build();
        }
    }

    @Configuration(value = "CasThrottlingCoreConfiguration", proxyBeanMethods = false)
    @EnableConfigurationProperties(CasConfigurationProperties.class)
    static class CasThrottlingCoreConfiguration {
        @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
        @Bean
        @ConditionalOnMissingBean(name = "throttledRequestResponseHandler")
        public ThrottledRequestResponseHandler throttledRequestResponseHandler(
            final CasConfigurationProperties casProperties) {
            val throttle = casProperties.getAuthn().getThrottle();
            return new DefaultThrottledRequestResponseHandler(throttle.getCore().getUsernameParameter());
        }

        @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
        @Bean
        @ConditionalOnMissingBean(name = ThrottledRequestExecutor.DEFAULT_BEAN_NAME)
        public ThrottledRequestExecutor throttledRequestExecutor() {
            return ThrottledRequestExecutor.noOp();
        }

        @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
        @ConditionalOnMissingBean(name = ThrottledSubmissionsStore.BEAN_NAME)
        @Bean
        public ThrottledSubmissionsStore throttleSubmissionStore(final CasConfigurationProperties casProperties) {
            return new ConcurrentThrottledSubmissionsStore(casProperties);
        }

        @Bean
        @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
        @ConditionalOnMissingBean(name = "httpPostMethodThrottlingRequestFilter")
        public ThrottledRequestFilter httpPostMethodThrottlingRequestFilter() {
            return ThrottledRequestFilter.httpPost();
        }

        @Bean
        @ConditionalOnMissingBean(name = "authenticationThrottlingSuccessListener")
        public AuthenticationThrottlingSuccessListener authenticationThrottlingSuccessListener() {
            return new AuthenticationThrottlingSuccessListener();
        }

        @Bean
        @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
        @ConditionalOnMissingBean(name = "throttledSubmissionNotificationReceiver")
        public ThrottledSubmissionReceiver<ThrottledSubmission> throttledSubmissionNotificationReceiver(
            final CasConfigurationProperties casProperties,
            @Qualifier(CommunicationsManager.BEAN_NAME)
            final ObjectProvider<CommunicationsManager> communicationsManager,
            @Qualifier(PrincipalResolver.BEAN_NAME_ATTRIBUTE_REPOSITORY)
            final ObjectProvider<PersonAttributeDao> attributeRepository) {
            return new ThrottledSubmissionNotificationReceiver(casProperties, communicationsManager, attributeRepository);
        }

    }

    @Configuration(value = "CasThrottlingPlanExecutionConfiguration", proxyBeanMethods = false)
    @EnableConfigurationProperties(CasConfigurationProperties.class)
    static class CasThrottlingPlanExecutionConfiguration {
        @ConditionalOnMissingBean(name = AuthenticationThrottlingExecutionPlan.BEAN_NAME)
        @Bean
        @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
        public AuthenticationThrottlingExecutionPlan authenticationThrottlingExecutionPlan(
            final List<AuthenticationThrottlingExecutionPlanConfigurer> configurers) {
            val plan = new DefaultAuthenticationThrottlingExecutionPlan();
            configurers.forEach(configurer -> {
                LOGGER.trace("Registering authentication throttler [{}]", configurer.getName());
                configurer.configureAuthenticationThrottlingExecutionPlan(plan);
            });
            return plan;
        }
    }

    @Configuration(value = "CasThrottlingPlanConfiguration", proxyBeanMethods = false)
    @EnableConfigurationProperties(CasConfigurationProperties.class)
    static class CasThrottlingPlanConfiguration {
        @ConditionalOnMissingBean(name = "authenticationThrottlingExecutionPlanConfigurer")
        @Bean
        @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
        public AuthenticationThrottlingExecutionPlanConfigurer authenticationThrottlingExecutionPlanConfigurer(
            @Qualifier("httpPostMethodThrottlingRequestFilter")
            final ThrottledRequestFilter httpPostMethodThrottlingRequestFilter,
            @Qualifier(ThrottledSubmissionHandlerInterceptor.BEAN_NAME)
            final ThrottledSubmissionHandlerInterceptor authenticationThrottle) {
            return plan -> {
                plan.registerAuthenticationThrottleFilter(httpPostMethodThrottlingRequestFilter);
                plan.registerAuthenticationThrottleInterceptor(authenticationThrottle);
            };
        }
    }

    @Configuration(value = "CasThrottlingWebConfiguration", proxyBeanMethods = false)
    @EnableConfigurationProperties(CasConfigurationProperties.class)
    static class CasThrottlingWebConfiguration {
        @Bean
        @ConditionalOnAvailableEndpoint
        @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
        public ThrottledSubmissionHandlerEndpoint throttledSubmissionHandlerEndpoint(
            final ConfigurableApplicationContext applicationContext,
            @Qualifier(AuthenticationThrottlingExecutionPlan.BEAN_NAME)
            final ObjectProvider<AuthenticationThrottlingExecutionPlan> plan,
            @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
            final ObjectProvider<ThrottledSubmissionsStore<ThrottledSubmission>> throttledSubmissionStore,
            @Qualifier(AuditTrailExecutionPlan.BEAN_NAME)
            final ObjectProvider<AuditTrailExecutionPlan> auditTrailExecutionPlan,
            final ObjectProvider<MeterRegistry> meterRegistry,
            final CasConfigurationProperties casProperties) {
            return new ThrottledSubmissionHandlerEndpoint(
                casProperties, applicationContext, plan, throttledSubmissionStore, auditTrailExecutionPlan, meterRegistry);
        }
    }

    @Configuration(value = "CasThrottlingMonitorConfiguration", proxyBeanMethods = false)
    @EnableConfigurationProperties(CasConfigurationProperties.class)
    static class CasThrottlingMonitorConfiguration {
        @Bean
        @ConditionalOnMissingBean(name = "throttledSubmissionsStatistics")
        public ThrottledSubmissionsStatistics throttledSubmissionsStatistics(
            @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
            final ObjectProvider<ThrottledSubmissionsStore<ThrottledSubmission>> throttledSubmissionStore) {
            return new ThrottledSubmissionsStatistics(throttledSubmissionStore);
        }

        @Bean
        @ConditionalOnEnabledHealthIndicator("authenticationThrottling")
        @ConditionalOnMissingBean(name = "authenticationThrottlingHealthIndicator")
        public HealthIndicator authenticationThrottlingHealthIndicator(
            @Qualifier("throttledSubmissionsStatistics")
            final ThrottledSubmissionsStatistics throttledSubmissionsStatistics,
            final CasConfigurationProperties casProperties) {
            return new AuthenticationThrottlingHealthIndicator(throttledSubmissionsStatistics, casProperties);
        }

        @Bean
        @ConditionalOnMissingBean(name = "authenticationThrottlingMeterBinder")
        public MeterBinder authenticationThrottlingMeterBinder(
            @Qualifier("throttledSubmissionsStatistics")
            final ThrottledSubmissionsStatistics throttledSubmissionsStatistics) {
            return registry -> {
                Gauge.builder(AuthenticationThrottlingMetrics.RECORDS, throttledSubmissionsStatistics, ThrottledSubmissionsStatistics::getRecords)
                    .description("Records of authentication throttling")
                    .tag("state", "all")
                    .register(registry);
                Gauge.builder(AuthenticationThrottlingMetrics.RECORDS, throttledSubmissionsStatistics, ThrottledSubmissionsStatistics::getLockedRecords)
                    .description("Records of authentication throttling")
                    .tag("state", "locked")
                    .register(registry);
            };
        }
    }

    @Configuration(value = "CasThrottlingSchedulerConfiguration", proxyBeanMethods = false)
    @EnableConfigurationProperties(CasConfigurationProperties.class)
    static class CasThrottlingSchedulerConfiguration {
        @Bean
        @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
        @Lazy(false)
        public Runnable throttleSubmissionCleaner(
            final ConfigurableApplicationContext applicationContext,
            @Qualifier(AuthenticationThrottlingExecutionPlan.BEAN_NAME)
            final ObjectProvider<AuthenticationThrottlingExecutionPlan> plan) {
            return BeanSupplier.of(Runnable.class)
                .when(BeanCondition.on("cas.authn.throttle.schedule.enabled").isTrue()
                    .evenIfMissing().given(applicationContext.getEnvironment()))
                .supply(() -> new InMemoryThrottledSubmissionCleaner(plan.getObject()))
                .otherwiseProxy()
                .get();
        }
    }
}
