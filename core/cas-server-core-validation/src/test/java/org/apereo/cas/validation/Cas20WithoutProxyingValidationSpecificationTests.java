package org.apereo.cas.validation;

import module java.base;
import org.apereo.cas.BaseCasCoreTests;
import org.apereo.cas.CoreValidationTestUtils;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.ticket.proxy.ProxyTicket;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;

/**
 * @author Scott Battaglia
 * @since 3.0.0
 */
@Tag("CAS")
class Cas20WithoutProxyingValidationSpecificationTests extends BaseCasCoreTests {
    @Autowired
    @Qualifier("casSingleAuthenticationProtocolValidationSpecification")
    private CasProtocolValidationSpecification validationSpecification;


    @Test
    void verifySatisfiesSpecOfTrue() {
        assertTrue(validationSpecification.isSatisfiedBy(CoreValidationTestUtils.getAssertion(true), new MockHttpServletRequest()));
    }

    @Test
    void verifyNotSatisfiesSpecOfTrue() {
        validationSpecification.setRenew(true);
        assertFalse(validationSpecification.isSatisfiedBy(CoreValidationTestUtils.getAssertion(false), new MockHttpServletRequest()));
    }

    @Test
    void verifySatisfiesSpecOfFalse() {
        assertTrue(validationSpecification.isSatisfiedBy(CoreValidationTestUtils.getAssertion(false), new MockHttpServletRequest()));
    }

    /**
     * A stateless proxy ticket carries only the authentication of the user, so its assertion has a single authentication;
     * the context of the assertion still marks it as validated from a proxy ticket, which the specification refuses.
     */
    @Test
    void verifyStatelessProxyTicketDoesNotSatisfySpec() {
        val authentication = CoreAuthenticationTestUtils.getAuthentication();
        val context = new HashMap<String, Serializable>();
        context.put(ProxyTicket.class.getName(), Boolean.TRUE);
        val assertion = new ImmutableAssertion(authentication, authentication, List.of(authentication), true, true,
            RegisteredServiceTestUtils.getService(), CoreAuthenticationTestUtils.getRegisteredService(), context);
        assertFalse(validationSpecification.isSatisfiedBy(assertion, new MockHttpServletRequest()));
    }

    @Test
    void verifyDoesNotSatisfiesSpecOfFalse() {
        assertFalse(validationSpecification.isSatisfiedBy(
            CoreValidationTestUtils.getAssertion(false, new String[]{"test2"}), new MockHttpServletRequest()));
    }
}
