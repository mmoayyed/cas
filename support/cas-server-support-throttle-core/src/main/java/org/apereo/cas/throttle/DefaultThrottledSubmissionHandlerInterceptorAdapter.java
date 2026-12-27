package org.apereo.cas.throttle;

import module java.base;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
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
        return constructKey(request, getUsernameParameterFromRequest(request));
    }

    /**
     * The key of the client address, the username, folded as throttling compares usernames, when there is one, and the
     * value of the configured header, when there is one.
     *
     * @param request  the request
     * @param username the username, or null for the key of the client address alone
     * @return the key
     */
    private String constructKey(final HttpServletRequest request, final @Nullable String username) {
        val throttle = getConfigurationContext().getCasProperties().getAuthn().getThrottle().getCore();
        var throttledKey = getClientIpAddress(request);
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
    protected String constructAddressKey(final HttpServletRequest request) {
        return constructKey(request, null);
    }

    @Override
    protected String constructUsernameKey(final HttpServletRequest request, final String username) {
        return constructKey(request, username);
    }

    @Override
    public String getName() {
        return "defaultThrottle";
    }
}
