package org.apereo.cas.pm.web.flow;

import module java.base;
import org.apereo.cas.authentication.AuthenticationManager;
import org.apereo.cas.authentication.DefaultAuthenticationBuilder;
import org.apereo.cas.authentication.principal.Principal;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.util.MockRequestContext;
import org.apereo.cas.web.support.WebUtils;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link PasswordManagementWebflowUtilsTests}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@Tag("Webflow")
class PasswordManagementWebflowUtilsTests {
    @Test
    void verifyResetQs() throws Throwable {
        val context = MockRequestContext.create();
        PasswordManagementWebflowUtils.putPasswordResetSecurityQuestions(context, List.of("Q1", "Q2"));
        WebUtils.putPasswordPolicyPattern(context, ".*");
        assertFalse(PasswordManagementWebflowUtils.getPasswordResetQuestions(context, List.class).isEmpty());
    }

    /**
     * An authentication in which an account acts as another is recognized by the impersonation attribute surrogate
     * authentication records, or by a principal owned by another account.
     */
    @Test
    void verifyImpersonation() {
        val principal = RegisteredServiceTestUtils.getPrincipal("casuser");
        assertFalse(PasswordManagementWebflowUtils.isImpersonation(DefaultAuthenticationBuilder.newInstance(principal).build()));
        assertTrue(PasswordManagementWebflowUtils.isImpersonation(DefaultAuthenticationBuilder.newInstance(principal)
            .addAttribute(AuthenticationManager.AUTHENTICATION_IMPERSONATION_ATTRIBUTE, Boolean.TRUE).build()));

        val impersonator = RegisteredServiceTestUtils.getPrincipal("impersonator");
        val impersonated = mock(Principal.class);
        when(impersonated.getId()).thenReturn("casuser");
        when(impersonated.getOwner()).thenReturn(impersonator);
        when(impersonated.getAttributes()).thenReturn(new HashMap<>());
        assertTrue(PasswordManagementWebflowUtils.isImpersonation(DefaultAuthenticationBuilder.newInstance(impersonated).build()));
    }

}
