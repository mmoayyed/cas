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
     * Answer the throttled request. The message names the client address the throttle keys on, as resolved for
     * the request, and the submitted username with line breaks and other whitespace collapsed, so that a username
     * cannot forge log lines.
     *
     * @param request  the request
     * @param response the response
     * @return false to stop the request
     */
    @Override
    public boolean handle(final HttpServletRequest request, final HttpServletResponse response) {
        return FunctionUtils.doUnchecked(() -> {
            val username = StringUtils.isNotBlank(this.usernameParameter)
                ? StringUtils.defaultIfBlank(StringUtils.normalizeSpace(request.getParameter(this.usernameParameter)), "N/A")
                : "N/A";
            val clientInfo = ClientInfoHolder.getClientInfo();
            val clientAddress = clientInfo != null && StringUtils.isNotBlank(clientInfo.getClientIpAddress())
                ? clientInfo.getClientIpAddress()
                : request.getRemoteAddr();
            val msg = "Access Denied for user ["
                      + StringEscapeUtils.escapeHtml4(username) + "] from IP Address ["
                      + StringEscapeUtils.escapeHtml4(StringUtils.normalizeSpace(clientAddress)) + ']';
            response.sendError(HttpStatus.SC_LOCKED, msg);
            LOGGER.warn(msg);

            return false;
        });
    }
}
