package org.apereo.cas.throttle;

import module java.base;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Attempts to throttle by both IP Address, username or header. Protects against instances where there is a NAT, such as
 * a local campus wireless network.
 *
 * @author Misagh Moayyed
 * @since 7.1.0
 */
public class DefaultThrottledSubmissionHandlerInterceptorAdapter extends AbstractInMemoryThrottledSubmissionHandlerInterceptorAdapter {

    public DefaultThrottledSubmissionHandlerInterceptorAdapter(
        final ThrottledSubmissionHandlerConfigurationContext configurationContext) {
        super(configurationContext);
    }

    @Override
    public String constructKey(final HttpServletRequest request) {
        val throttle = getConfigurationContext().getCasProperties().getAuthn().getThrottle().getCore();
        var throttledKey = getClientIpAddress(request);
        val username = getUsernameParameterFromRequest(request);
        if (StringUtils.isNotBlank(username)) {
            throttledKey += ';' + ThrottledRequestFilter.foldUsername(username);
        }
        if (StringUtils.isNotBlank(throttle.getHeaderName())) {
            val headerValue = request.getHeader(throttle.getHeaderName());
            if (StringUtils.isNotBlank(headerValue)) {
                throttledKey += ';' + toKeyComponent(headerValue).toLowerCase(Locale.ROOT);
            }
        }
        return throttledKey;
    }

    @Override
    public String getName() {
        return "defaultThrottle";
    }
}
