package org.apereo.cas.pm.web.flow;

import module java.base;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.authentication.AuthenticationManager;
import org.apereo.cas.authentication.credential.UsernamePasswordCredential;
import org.apereo.cas.pm.PasswordManagementService;
import org.apereo.cas.web.flow.CasWebflowConstants;
import org.apereo.cas.web.support.WebUtils;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.webflow.execution.FlowSession;
import org.springframework.webflow.execution.RequestContext;

/**
 * This is {@link PasswordManagementWebflowUtils}.
 *
 * @author Misagh Moayyed
 * @since 6.1.0
 */
@UtilityClass
public class PasswordManagementWebflowUtils {
    /**
     * Flow scope attribute that marks a password change offered right after a successful sign-in.
     */
    public static final String ATTRIBUTE_PASSWORD_CHANGE_AFTER_LOGIN = "pswdChangePostLogin";

    /**
     * Whether the password change follows a successful sign-in of the flow, rather than a sign-in refused because the
     * password must change.
     *
     * @param requestContext the request context
     * @return true if the change follows a successful sign-in
     */
    public static boolean isPasswordChangeAfterLogin(final RequestContext requestContext) {
        return Boolean.TRUE.equals(requestContext.getFlowScope().get(ATTRIBUTE_PASSWORD_CHANGE_AFTER_LOGIN));
    }

    /**
     * Put password reset token.
     *
     * @param requestContext the request context
     * @param token          the token
     */
    public void putPasswordResetToken(final RequestContext requestContext, final String token) {
        val flowScope = requestContext.getFlowScope();
        flowScope.put(PasswordManagementService.PARAMETER_TOKEN, token);
    }

    /**
     * Put password reset security questions.
     *
     * @param requestContext the request context
     * @param value          the value
     */
    public void putPasswordResetSecurityQuestions(final RequestContext requestContext, final List<String> value) {
        val flowScope = requestContext.getFlowScope();
        flowScope.put("questions", value);
    }

    /**
     * Put password reset security questions.
     *
     * @param requestContext the request context
     * @param value          the value
     */
    public void putPasswordResetSecurityQuestions(final RequestContext requestContext, final Map<String, String> value) {
        val flowScope = requestContext.getFlowScope();
        flowScope.put("questions", value);
    }

    /**
     * Gets password reset questions.
     *
     * @param <T>            the type parameter
     * @param requestContext the request context
     * @param clazz          the clazz
     * @return the password reset questions
     */
    public static <T> T getPasswordResetQuestions(final RequestContext requestContext,
                                                  final Class<T> clazz) {
        val flowScope = requestContext.getFlowScope();
        return flowScope.get("questions", clazz);
    }

    /**
     * Put password reset security questions enabled.
     *
     * @param requestContext the request context
     * @param value          the value
     */
    public static void putPasswordResetSecurityQuestionsEnabled(final RequestContext requestContext, final boolean value) {
        val flowScope = requestContext.getFlowScope();
        flowScope.put("questionsEnabled", value);
    }

    /**
     * Is password reset security questions enabled boolean.
     *
     * @param requestContext the request context
     * @return true /false
     */
    public static boolean isPasswordResetSecurityQuestionsEnabled(final RequestContext requestContext) {
        val flowScope = requestContext.getFlowScope();
        return flowScope.getBoolean("questionsEnabled");
    }

    /**
     * Put password reset username.
     *
     * @param requestContext the request context
     * @param username       the username
     */
    public static void putPasswordResetUsername(final RequestContext requestContext, final String username) {
        val flowScope = requestContext.getFlowScope();
        flowScope.put("username", username);
    }

    /**
     * The password credential typed in this flow by the account the flow authenticated: the flow's own credential
     * (the login form's, copied before the ticket-granting ticket forgot its password) when it carries a password and
     * names an account whose password credential is part of the authentication of the flow. A single sign-on session,
     * a multifactor step-up or a sign-in without a password has none: the authentication it reuses or builds proves no
     * password typed now.
     *
     * @param requestContext the request context
     * @return the credential, or null
     */
    public static @Nullable UsernamePasswordCredential getPasswordSignInCredential(final RequestContext requestContext) {
        val authentication = WebUtils.getAuthentication(requestContext);
        if (authentication != null
            && requestContext.getFlowScope().get(CasWebflowConstants.VAR_ID_CREDENTIAL) instanceof final UsernamePasswordCredential credential
            && StringUtils.isNotBlank(credential.getId())
            && StringUtils.isNotEmpty(credential.toPassword())
            && authentication.getCredentials()
                .stream()
                .filter(UsernamePasswordCredential.class::isInstance)
                .anyMatch(authenticated -> credential.getId().equals(authenticated.getId()))) {
            return credential;
        }
        return null;
    }

    /**
     * Whether the authentication of a single sign-on session is one in which an account acts as another (surrogate
     * authentication): its principal is then the impersonated account, whose password the session must not reset or
     * change, since the impersonator never proved it.
     *
     * @param authentication the authentication
     * @return true if the authentication impersonates another account
     */
    public static boolean isImpersonation(final Authentication authentication) {
        val principal = authentication.getPrincipal();
        return authentication.containsAttribute(AuthenticationManager.AUTHENTICATION_IMPERSONATION_ATTRIBUTE)
            || !Objects.equals(principal.getOwner().getId(), principal.getId());
    }

    /**
     * Remove password reset username.
     *
     * @param requestContext the request context
     */
    public static void removePasswordResetUsername(final RequestContext requestContext) {
        requestContext.getFlowScope().remove("username");
    }

    /**
     * Put password reset request.
     *
     * @param requestContext the request context
     * @param request        the request
     */
    public static void putPasswordResetRequest(final RequestContext requestContext, final PasswordResetRequest request) {
        val flowScope = requestContext.getFlowScope();
        flowScope.put(CasWebflowConstants.ATTRIBUTE_PASSWORD_MANAGEMENT_REQUEST, request);
    }

    /**
     * Gets password reset request.
     *
     * @param requestContext the request context
     * @return the password reset request
     */
    public PasswordResetRequest getPasswordResetRequest(final RequestContext requestContext) {
        val flowScope = requestContext.getFlowScope();
        return flowScope.get(CasWebflowConstants.ATTRIBUTE_PASSWORD_MANAGEMENT_REQUEST, PasswordResetRequest.class);
    }
    
    /**
     * Gets password reset username.
     *
     * @param requestContext the request context
     * @return the password reset username
     */
    public static String getPasswordResetUsername(final RequestContext requestContext) {
        val flowScope = requestContext.getFlowScope();
        return flowScope.getString("username");
    }

    /**
     * Gets the username of the account whose password the flow session resets, as kept in its flow scope.
     *
     * @param flowSession the flow session
     * @return the password reset username, or null
     */
    public static @Nullable String getPasswordResetUsername(final FlowSession flowSession) {
        return flowSession.getScope().get("username") instanceof final String username ? username : null;
    }

    /**
     * Gets password reset token.
     *
     * @param requestContext the request context
     * @return the password reset token
     */
    public static String getPasswordResetToken(final RequestContext requestContext) {
        val flowScope = requestContext.getFlowScope();
        return flowScope.getString(PasswordManagementService.PARAMETER_TOKEN);
    }
}
