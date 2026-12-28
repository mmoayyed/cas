package org.apereo.cas.pm.web.flow.actions;

import module java.base;
import org.apereo.cas.util.MockRequestContext;
import org.apereo.cas.web.flow.CasWebflowConstants;
import org.apereo.cas.web.support.ThrottledSubmissionHandlerInterceptor;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link VerifySecurityQuestionsActionTests}.
 *
 * @author Misagh Moayyed
 * @since 5.3.0
 */
@Tag("WebflowActions")
class VerifySecurityQuestionsActionTests extends BasePasswordManagementActionTests {

    /**
     * Right answers are marked as a successful authentication of the account the reset flow verified, which clears its
     * throttled failures, whatever username the submission sends along.
     */
    @Test
    void verifyAction() throws Throwable {
        val context = MockRequestContext.create(applicationContext);
        context.setParameter("q0", "securityAnswer1");
        context.setParameter("username", "attacker");
        context.getFlowScope().put("username", "casuser");
        assertEquals(CasWebflowConstants.TRANSITION_ID_SUCCESS, verifySecurityQuestionsAction.execute(context).getId());
        val request = context.getHttpServletRequest();
        assertEquals(Set.of("casuser"), ThrottledSubmissionHandlerInterceptor.getAuthenticatedUsernames(request));
        assertFalse(ThrottledSubmissionHandlerInterceptor.isAuthenticationFailure(request));
    }

    /**
     * Wrong answers are marked as a failed authentication of the account the reset flow verified, so that throttling
     * counts them against it, whatever username the submission sends along.
     */
    @Test
    void verifyFailsAction() throws Throwable {
        val context = MockRequestContext.create(applicationContext);
        context.setParameter("username", "attacker");
        context.getFlowScope().put("username", "casuser");
        assertEquals(CasWebflowConstants.TRANSITION_ID_ERROR, verifySecurityQuestionsAction.execute(context).getId());
        val request = context.getHttpServletRequest();
        assertTrue(ThrottledSubmissionHandlerInterceptor.isAuthenticationFailure(request));
        assertEquals(Set.of("casuser"), ThrottledSubmissionHandlerInterceptor.getFailedUsernames(request));
        assertTrue(ThrottledSubmissionHandlerInterceptor.getAuthenticatedUsernames(request).isEmpty());
    }

    /**
     * An account without security questions has nothing to answer, so the step is refused rather than passed with
     * none of none answered, and the refusal is marked neither as a right nor as a wrong answer.
     */
    @Test
    void verifyAccountWithoutQuestionsIsRefused() throws Throwable {
        val context = MockRequestContext.create(applicationContext);
        context.setParameter("q0", "securityAnswer1");
        context.getFlowScope().put("username", "noquestions");
        assertEquals(CasWebflowConstants.TRANSITION_ID_ERROR, verifySecurityQuestionsAction.execute(context).getId());
        val request = context.getHttpServletRequest();
        assertTrue(ThrottledSubmissionHandlerInterceptor.getAuthenticatedUsernames(request).isEmpty());
        assertFalse(ThrottledSubmissionHandlerInterceptor.isAuthenticationFailure(request));
        assertTrue(ThrottledSubmissionHandlerInterceptor.getFailedUsernames(request).isEmpty());
    }
}
