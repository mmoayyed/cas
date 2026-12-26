package org.apereo.cas.config;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.features.CasFeatureModule;
import org.apereo.cas.support.saml.SamlIdPConstants;
import org.apereo.cas.throttle.AuthenticationThrottlingExecutionPlan;
import org.apereo.cas.throttle.AuthenticationThrottlingExecutionPlanConfigurer;
import org.apereo.cas.throttle.ThrottledRequestFilter;
import org.apereo.cas.util.spring.boot.ConditionalOnFeatureEnabled;
import lombok.val;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.NonNull;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfigureOrder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ScopedProxyMode;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * This is {@link SamlIdPThrottleConfiguration}.
 *
 * @author Misagh Moayyed
 * @since 7.0.0
 */
@AutoConfigureOrder(Ordered.LOWEST_PRECEDENCE)
@ConditionalOnFeatureEnabled(feature = {
    CasFeatureModule.FeatureCatalog.Throttling,
    CasFeatureModule.FeatureCatalog.SAMLIdentityProvider
})
@Configuration(value = "SamlIdPThrottleConfiguration", proxyBeanMethods = false)
class SamlIdPThrottleConfiguration {

    @Configuration(value = "SamlIdPThrottleFilterConfiguration", proxyBeanMethods = false)
    @EnableConfigurationProperties(CasConfigurationProperties.class)
    static class SamlIdPThrottleFilterConfiguration {
        /**
         * Claims SAML2 ECP requests, whose HTTP Basic credentials the endpoint checks on its own, and names the username
         * of those credentials, so that ECP logins are throttled by client address and username, and counted for the
         * username from every client address, as logins are.
         *
         * @return the throttled request filter
         */
        @Bean
        @ConditionalOnMissingBean(name = "samlIdPEcpThrottledRequestFilter")
        @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
        public ThrottledRequestFilter samlIdPEcpThrottledRequestFilter() {
            return ThrottledRequestFilter.httpBasic(request -> HttpMethod.POST.matches(request.getMethod())
                && Strings.CS.endsWith(request.getRequestURI(), SamlIdPConstants.ENDPOINT_SAML2_IDP_ECP_PROFILE_SSO));
        }

        @Bean
        @ConditionalOnMissingBean(name = "samlIdPEcpAuthenticationThrottlingExecutionPlanConfigurer")
        @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
        public AuthenticationThrottlingExecutionPlanConfigurer samlIdPEcpAuthenticationThrottlingExecutionPlanConfigurer(
            @Qualifier("samlIdPEcpThrottledRequestFilter")
            final ThrottledRequestFilter samlIdPEcpThrottledRequestFilter) {
            return plan -> plan.registerAuthenticationThrottleFilter(samlIdPEcpThrottledRequestFilter);
        }
    }

    @Configuration(value = "SamlIdPThrottleWebMvcConfiguration", proxyBeanMethods = false)
    @EnableConfigurationProperties(CasConfigurationProperties.class)
    static class SamlIdPThrottleWebMvcConfiguration {
        /**
         * Runs the throttle on the SAML2 ECP endpoint, the only endpoint of the identity provider that checks
         * credentials. Every other endpoint, such as POST and redirect SSO, single logout or the SOAP attribute query
         * and artifact resolution, is left alone: the throttling plan claims every {@code POST}, so they would
         * otherwise be refused for the failures of their client address, which service providers and users behind
         * the same address share.
         *
         * @param authenticationThrottlingExecutionPlan the authentication throttling execution plan
         * @return the web mvc configurer
         */
        @Bean
        @ConditionalOnMissingBean(name = "samlIdPThrottleWebMvcConfigurer")
        @RefreshScope(proxyMode = ScopedProxyMode.DEFAULT)
        public WebMvcConfigurer samlIdPThrottleWebMvcConfigurer(
            @Qualifier(AuthenticationThrottlingExecutionPlan.BEAN_NAME)
            final ObjectProvider<AuthenticationThrottlingExecutionPlan> authenticationThrottlingExecutionPlan) {
            return new WebMvcConfigurer() {
                @Override
                public void addInterceptors(@NonNull final InterceptorRegistry registry) {
                    authenticationThrottlingExecutionPlan.ifAvailable(_ -> {
                        val handler = AuthenticationThrottlingExecutionPlan.asHandlerInterceptor(authenticationThrottlingExecutionPlan);
                        registry.addInterceptor(handler)
                            .order(0)
                            .addPathPatterns(SamlIdPConstants.ENDPOINT_SAML2_IDP_ECP_PROFILE_SSO);
                    });
                }
            };
        }
    }
}
