package org.apereo.cas.pm.web.flow.actions;

import module java.base;
import org.apereo.cas.pm.PasswordManagementQuery;
import org.apereo.cas.pm.PasswordManagementService;
import org.apereo.cas.pm.web.flow.PasswordManagementWebflowUtils;
import org.apereo.cas.web.support.ThrottledSubmissionHandlerInterceptor;
import org.apereo.cas.web.support.WebUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.webflow.execution.Event;
import org.springframework.webflow.execution.RequestContext;

/**
 * This is {@link VerifySecurityQuestionsAction}, which checks the answers to the security questions of the account whose
 * password is being reset. Wrong answers are marked on the request as a failed authentication of that account, so that
 * authentication throttling counts them against it, as it counts failed passwords, and right answers as a successful
 * one, which clears its failures; the account is the one the reset flow verified, kept on the server, which authentication
 * throttling also keys the submission on (see {@code PasswordManagementLoginFlowStepUsernameResolver}). An account
 * without security questions is refused, as the reset request is when the link is opened: there is nothing to answer,
 * so the step must not pass, and the refusal is marked neither as a right nor as a wrong answer.
 *
 * @author Misagh Moayyed
 * @since 5.0.0
 */
@RequiredArgsConstructor
@Slf4j
public class VerifySecurityQuestionsAction extends BasePasswordManagementAction {
    private final PasswordManagementService passwordManagementService;

    @Override
    protected @Nullable Event doExecuteInternal(final RequestContext requestContext) throws Throwable {
        val request = WebUtils.getHttpServletRequestFromExternalWebflowContext(requestContext);
        val username = PasswordManagementWebflowUtils.getPasswordResetUsername(requestContext);

        val query = PasswordManagementQuery.builder().username(username).build();
        val questions = passwordManagementService.getSecurityQuestions(query);
        val canonicalQuestions = PasswordManagementService.canonicalizeSecurityQuestions(questions);
        LOGGER.debug("Canonical security questions are [{}]", canonicalQuestions);
        if (canonicalQuestions.isEmpty()) {
            LOGGER.warn("No security questions could be found for [{}]; the password reset request is refused", username);
            return error();
        }

        val index = new AtomicInteger(0);
        val count = canonicalQuestions
            .stream()
            .filter(question -> {
                val answer = request.getParameter("q%d".formatted(index.getAndIncrement()));
                val answerOnRecord = questions.get(question);
                LOGGER.trace("Validating security question [{}] by username [{}]", question, username);
                return passwordManagementService.isAnswerValidForSecurityQuestion(query, question, answerOnRecord, answer);
            })
            .count();
        val usernames = StringUtils.isNotBlank(username) ? List.of(username) : List.<String>of();
        if (count == questions.size()) {
            ThrottledSubmissionHandlerInterceptor.markAuthenticationSuccess(request, usernames);
            return success();
        }
        LOGGER.error("Unable to validate answers to all security questions; only validated [{}] question(s) successfully", count);
        ThrottledSubmissionHandlerInterceptor.markFailedUsernames(request, usernames);
        ThrottledSubmissionHandlerInterceptor.markAuthenticationFailure(request);
        return error();
    }
}
