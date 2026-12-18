package org.apereo.cas.util;

import module java.base;
import org.apereo.cas.CasProtocolConstants;
import org.apereo.cas.CentralAuthenticationService;
import org.apereo.cas.authentication.DefaultAuthenticationAttributeReleasePolicy;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.ticket.InvalidTicketException;
import org.apereo.cas.ticket.proxy.ProxyTicket;
import org.apereo.cas.validation.Assertion;
import org.apereo.cas.validation.AuthenticationAttributeReleasePolicy;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link InternalTicketValidatorTests}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@Tag("Tickets")
class InternalTicketValidatorTests {

    @Test
    void verifyProxyTicketRejectedBeforeAttributeRelease() throws Throwable {
        val cas = mock(CentralAuthenticationService.class);
        val assertion = mock(Assertion.class);
        val authentication = RegisteredServiceTestUtils.getAuthentication();
        when(cas.validateServiceTicket(anyString(), any(Service.class))).thenReturn(assertion);
        val policy = mock(AuthenticationAttributeReleasePolicy.class);
        val validator = new InternalTicketValidator(cas, RegisteredServiceTestUtils.getWebApplicationServiceFactory(),
            policy, mock(ServicesManager.class));

        when(assertion.getChainedAuthentications()).thenReturn(List.of(authentication, authentication));
        assertThrows(InvalidTicketException.class, () -> validator.validate("ST-12345", RegisteredServiceTestUtils.CONST_TEST_URL2));

        when(assertion.getChainedAuthentications()).thenReturn(List.of(authentication));
        when(assertion.getContext()).thenReturn(Map.of(ProxyTicket.class.getName(), Boolean.TRUE));
        assertThrows(InvalidTicketException.class, () -> validator.validate("PT-12345", RegisteredServiceTestUtils.CONST_TEST_URL2));
        verifyNoInteractions(policy);
    }

    @Test
    void verifyOperation() throws Throwable {
        val cas = mock(CentralAuthenticationService.class);
        val assertion = mock(Assertion.class);
        val authentication = RegisteredServiceTestUtils.getAuthentication();
        when(assertion.getPrimaryAuthentication()).thenReturn(authentication);
        when(assertion.getChainedAuthentications()).thenReturn(List.of(authentication));
        when(cas.validateServiceTicket(anyString(), any(Service.class))).thenReturn(assertion);

        val servicesManager = mock(ServicesManager.class);
        val authnReleasePolicy = new DefaultAuthenticationAttributeReleasePolicy(
            List.of(CasProtocolConstants.VALIDATION_CAS_MODEL_ATTRIBUTE_NAME_FROM_NEW_LOGIN, CasProtocolConstants.VALIDATION_REMEMBER_ME_ATTRIBUTE_NAME),
            List.of(CasProtocolConstants.VALIDATION_CAS_MODEL_ATTRIBUTE_NAME_AUTHENTICATION_DATE), "authnContextAttribute");
        when(servicesManager.findServiceBy(any(Service.class))).thenReturn(RegisteredServiceTestUtils.getRegisteredService());
        val webApplicationServiceFactory = RegisteredServiceTestUtils.getWebApplicationServiceFactory();
        val validator = new InternalTicketValidator(cas, webApplicationServiceFactory, authnReleasePolicy, servicesManager);
        val assertionResult = validator.validate("ST-12345", RegisteredServiceTestUtils.CONST_TEST_URL2);
        assertNotNull(assertionResult);
        assertTrue(assertionResult.getAttributes().containsKey(CasProtocolConstants.VALIDATION_CAS_MODEL_ATTRIBUTE_NAME_FROM_NEW_LOGIN));
        assertTrue(assertionResult.getAttributes().containsKey(CasProtocolConstants.VALIDATION_REMEMBER_ME_ATTRIBUTE_NAME));
        assertFalse(assertionResult.getAttributes().containsKey(CasProtocolConstants.VALIDATION_CAS_MODEL_ATTRIBUTE_NAME_AUTHENTICATION_DATE));
    }

}
