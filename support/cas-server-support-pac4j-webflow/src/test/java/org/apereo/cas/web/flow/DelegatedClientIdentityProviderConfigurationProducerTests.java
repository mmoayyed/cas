package org.apereo.cas.web.flow;

import module java.base;
import org.apereo.cas.services.DefaultRegisteredServiceAccessStrategy;
import org.apereo.cas.services.DefaultRegisteredServiceDelegatedAuthenticationPolicy;
import org.apereo.cas.services.HttpRequestRegisteredServiceAccessStrategy;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.util.MockRequestContext;
import org.apereo.cas.web.BaseDelegatedAuthenticationTests;
import org.apereo.cas.web.support.WebUtils;
import lombok.val;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link DelegatedClientIdentityProviderConfigurationProducerTests}.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@SpringBootTest(classes = BaseDelegatedAuthenticationTests.SharedTestConfiguration.class)
@Tag("Delegation")
@ExtendWith(CasTestExtension.class)
class DelegatedClientIdentityProviderConfigurationProducerTests {
    @Autowired
    @Qualifier(DelegatedClientIdentityProviderConfigurationProducer.BEAN_NAME)
    private DelegatedClientIdentityProviderConfigurationProducer producer;

    @Autowired
    @Qualifier(ServicesManager.BEAN_NAME)
    private ServicesManager servicesManager;

    @Autowired
    private ConfigurableApplicationContext applicationContext;
    
    @Test
    void verifyOperationAutoRedirect() throws Throwable {
        val context = MockRequestContext.create(applicationContext);

        val accessStrategy = new DefaultRegisteredServiceAccessStrategy();
        val policy = new DefaultRegisteredServiceDelegatedAuthenticationPolicy();
        policy.setAllowedProviders(List.of("CasClient"));
        policy.setPermitUndefined(false);

        accessStrategy.setDelegatedAuthenticationPolicy(policy);
        val registeredService = RegisteredServiceTestUtils.getRegisteredService("https://delegated2.example.org");
        registeredService.setAccessStrategy(accessStrategy);
        servicesManager.save(registeredService);
        WebUtils.putServiceIntoFlowScope(context, RegisteredServiceTestUtils.getService("https://delegated2.example.org"));
        assertNotNull(producer.produce(context));
        assertNotNull(DelegationWebflowUtils.getDelegatedAuthenticationProviderConfigurations(context));
        assertNotNull(DelegationWebflowUtils.getDelegatedAuthenticationProviderPrimary(context));
    }

    @Test
    void verifyOperationPrimaryProvider() throws Throwable {
        val context = MockRequestContext.create(applicationContext);

        val accessStrategy = new DefaultRegisteredServiceAccessStrategy();
        val policy = new DefaultRegisteredServiceDelegatedAuthenticationPolicy();
        policy.setAllowedProviders(List.of("CasClient"));
        policy.setPermitUndefined(false);
        accessStrategy.setDelegatedAuthenticationPolicy(policy);
        val registeredService = RegisteredServiceTestUtils.getRegisteredService("https://delegated.example.org");
        registeredService.setAccessStrategy(accessStrategy);
        servicesManager.save(registeredService);
        WebUtils.putServiceIntoFlowScope(context, RegisteredServiceTestUtils.getService("https://delegated.example.org"));
        assertNotNull(producer.produce(context));
        assertNotNull(DelegationWebflowUtils.getDelegatedAuthenticationProviderConfigurations(context));
        assertNotNull(DelegationWebflowUtils.getDelegatedAuthenticationProviderPrimary(context));
    }

    /**
     * Every provider is checked with the client details of the request at hand, whichever thread checks it. An
     * application limited to an address otherwise loses the providers checked on a thread without those details.
     *
     * @throws Throwable in case of failure
     */
    @Test
    void verifyProvidersAreCheckedWithClientInfoOfRequest() throws Throwable {
        val service = RegisteredServiceTestUtils.getService("https://delegated-address.example.org");
        val registeredService = RegisteredServiceTestUtils.getRegisteredService(service.getId());
        servicesManager.save(registeredService.setAccessStrategy(new DefaultRegisteredServiceAccessStrategy()));
        val context = MockRequestContext.create(applicationContext);
        WebUtils.putServiceIntoFlowScope(context, service);
        val unrestricted = producer.produce(context);
        assertTrue(unrestricted.size() > 1);

        servicesManager.save(registeredService.setAccessStrategy(
            new HttpRequestRegisteredServiceAccessStrategy().setIpAddress("^192\\.0\\.2\\.7$")));
        val previous = ClientInfoHolder.getClientInfo();
        try {
            ClientInfoHolder.setClientInfo(new ClientInfo("192.0.2.7", "192.0.2.1", "Chrome", "Paris"));
            assertEquals(unrestricted.size(), producer.produce(context).size());
            ClientInfoHolder.setClientInfo(new ClientInfo("203.0.113.9", "192.0.2.1", "Chrome", "Paris"));
            assertTrue(producer.produce(context).isEmpty());
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }
}
