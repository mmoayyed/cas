package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.authentication.Credential;
import org.apereo.cas.authentication.credential.UsernamePasswordCredential;
import org.apereo.cas.support.events.authentication.CasAuthenticationTransactionCompletedEvent;
import org.apereo.cas.support.events.authentication.CasAuthenticationTransactionFailureEvent;
import org.apereo.cas.util.http.HttpRequestUtils;
import org.apereo.cas.util.spring.CasEventListener;
import org.apereo.cas.web.support.ThrottledSubmissionHandlerInterceptor;
import lombok.val;
import org.springframework.context.event.EventListener;

/**
 * This is {@link AuthenticationThrottlingSuccessListener}, which marks the request in progress as authenticated once
 * an authentication transaction completes successfully, with the ids of the credentials and of the principal it
 * established, so that throttling can clear the failures counted for the request when it completes. When a transaction
 * fails, it marks the request with the username of the username and password credential that failed, if that is what
 * failed, so that throttling counts the failure under the request's username only when the username was the one that
 * failed. It runs as the event is published, on the request's own thread, since the request must still be in progress.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
public class AuthenticationThrottlingSuccessListener implements CasEventListener {

    /**
     * Mark the request in progress, if any, as authenticated by the ids of the authentication's credentials and
     * principal.
     *
     * @param event the event
     */
    @EventListener
    public void handleAuthenticationTransactionCompletedEvent(final CasAuthenticationTransactionCompletedEvent event) {
        val authentication = event.getAuthentication();
        val usernames = Stream.concat(authentication.getCredentials().stream().map(Credential::getId),
                Stream.of(authentication.getPrincipal().getId()))
            .toList();
        Optional.ofNullable(HttpRequestUtils.getHttpServletRequestFromRequestAttributes())
            .ifPresent(request -> ThrottledSubmissionHandlerInterceptor.markAuthenticationSuccess(request, usernames));
    }

    /**
     * Mark the request in progress, if any, with the username of the transaction's credential when that credential is
     * a username and password that failed to authenticate. Any other credential, such as a multifactor token, marks
     * nothing, so its failure does not count under a username the request sends along: it counts for the principal of
     * the sign-in that the login flow continues, when the request is such a later step, and for the client address alone
     * otherwise.
     *
     * @param event the event
     */
    @EventListener
    public void handleAuthenticationTransactionFailureEvent(final CasAuthenticationTransactionFailureEvent event) {
        Optional.of(event.getCredential())
            .filter(UsernamePasswordCredential.class::isInstance)
            .map(Credential::getId)
            .ifPresent(username -> Optional.ofNullable(HttpRequestUtils.getHttpServletRequestFromRequestAttributes())
                .ifPresent(request -> ThrottledSubmissionHandlerInterceptor.markFailedUsernames(request, List.of(username))));
    }
}
