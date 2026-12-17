package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.support.events.authentication.CasAuthenticationTransactionCompletedEvent;
import org.apereo.cas.util.http.HttpRequestUtils;
import org.apereo.cas.util.spring.CasEventListener;
import org.apereo.cas.web.support.ThrottledSubmissionHandlerInterceptor;
import org.springframework.context.event.EventListener;

/**
 * This is {@link AuthenticationThrottlingSuccessListener}, which marks the request in progress as authenticated once
 * an authentication transaction completes successfully, so that throttling clears the failures counted for the request
 * when it completes. It runs as the event is published, on the request's own thread, since the request must still be
 * in progress.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
public class AuthenticationThrottlingSuccessListener implements CasEventListener {

    /**
     * Mark the request in progress, if any, as authenticated.
     *
     * @param event the event
     */
    @EventListener
    public void handleAuthenticationTransactionCompletedEvent(final CasAuthenticationTransactionCompletedEvent event) {
        Optional.ofNullable(HttpRequestUtils.getHttpServletRequestFromRequestAttributes())
            .ifPresent(ThrottledSubmissionHandlerInterceptor::markAuthenticationSuccess);
    }
}
