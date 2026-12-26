package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.util.function.FunctionUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.text.StringEscapeUtils;
import org.apache.hc.core5.http.HttpStatus;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link DefaultThrottledRequestResponseHandler}.
 *
 * @author Misagh Moayyed
 * @since 6.0.0
 */
@RequiredArgsConstructor
@Slf4j
public class DefaultThrottledRequestResponseHandler implements ThrottledRequestResponseHandler {
    private final String usernameParameter;

    /**
     * Answer the throttled request with the status {@code 429}, keeping the {@code Retry-After} header the throttle
     * set to tell the client how long to wait. The message names the client address the throttle keys on, as resolved for
     * the request, and the username it keys on (the HTTP Basic username of a request starting the login flow, or the
     * submitted username), normalized as the throttle normalizes it, so that a username cannot forge log lines. It is
     * logged at debug level only: every refused request is answered here, and the throttle itself logs a warning once
     * per client address and username, so that a client that keeps trying cannot flood the logs.
     *
     * @param request  the request
     * @param response the response
     * @return false to stop the request
     */
    @Override
    public boolean handle(final HttpServletRequest request, final HttpServletResponse response) {
        return FunctionUtils.doUnchecked(() -> {
            val basicUsername = ThrottledRequestFilter.getBasicLoginUsername(request);
            val submittedUsername = basicUsername != null || StringUtils.isBlank(this.usernameParameter)
                ? basicUsername
                : request.getParameter(this.usernameParameter);
            val username = StringUtils.defaultIfBlank(ThrottledRequestFilter.normalizeUsername(submittedUsername), "N/A");
            val clientInfo = ClientInfoHolder.getClientInfo();
            val clientAddress = clientInfo != null && StringUtils.isNotBlank(clientInfo.getClientIpAddress())
                ? clientInfo.getClientIpAddress()
                : request.getRemoteAddr();
            val msg = "Access Denied for user ["
                      + StringEscapeUtils.escapeHtml4(username) + "] from IP Address ["
                      + StringEscapeUtils.escapeHtml4(StringUtils.normalizeSpace(clientAddress)) + ']';
            response.sendError(HttpStatus.SC_TOO_MANY_REQUESTS, msg);
            LOGGER.debug(msg);

            return false;
        });
    }
}
