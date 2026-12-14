package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.CasProtocolConstants;
import org.apereo.cas.web.flow.CasWebflowConstants;
import lombok.val;
import org.apache.commons.lang3.RegExUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link ThrottledRequestFilter}.
 *
 * @author Misagh Moayyed
 * @since 6.4.0
 */
@FunctionalInterface
public interface ThrottledRequestFilter extends Ordered {
    /**
     * Filer that only supports POST requests.
     *
     * @return the throttled request filter
     */
    static ThrottledRequestFilter httpPost() {
        return (request, response) -> HttpMethod.POST.name().equals(request.getMethod());
    }

    /**
     * Filter that supports requests starting the login flow that carry HTTP Basic credentials, whatever their method.
     * Basic authentication checks such credentials when the login flow starts, which a browser does with {@code GET}.
     * The credentials are recognized the way Spring Security's {@code BasicAuthenticationConverter} recognizes them.
     *
     * @return the throttled request filter
     */
    static ThrottledRequestFilter httpBasicLogin() {
        return (request, response) -> isLoginFlowStart(request)
            && Strings.CI.startsWith(StringUtils.trim(request.getHeader(HttpHeaders.AUTHORIZATION)), "Basic");
    }

    /**
     * The username of the HTTP Basic credentials of a request starting the login flow,
     * decoded the way Spring Security's {@code BasicAuthenticationConverter} decodes it.
     *
     * @param request the request
     * @return the username, or null if the request does not start the login flow or carries no valid Basic credentials
     */
    static @Nullable String getBasicLoginUsername(final HttpServletRequest request) {
        val header = StringUtils.trim(request.getHeader(HttpHeaders.AUTHORIZATION));
        if (!isLoginFlowStart(request) || !Strings.CI.startsWith(header, "Basic") || header.length() <= "Basic".length()) {
            return null;
        }
        try {
            val token = header.substring("Basic ".length()).getBytes(StandardCharsets.UTF_8);
            val decoded = new String(Base64.getDecoder().decode(token), StandardCharsets.UTF_8);
            val delimiter = decoded.indexOf(':');
            return delimiter == -1 ? null : decoded.substring(0, delimiter);
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    /**
     * Whether the request starts the login flow: it resumes no flow execution, and the flow id it resolves to,
     * the way the login flow URL handler resolves it (without any extension or fragment, after any tenant prefix,
     * trimmed), is the login flow.
     *
     * @param request the request
     * @return true/false
     */
    private static boolean isLoginFlowStart(final HttpServletRequest request) {
        val flowPath = Objects.requireNonNullElseGet(request.getPathInfo(), () -> {
            val servletPath = StringUtils.defaultString(request.getServletPath());
            return servletPath.contains(".") ? StringUtils.substringBeforeLast(servletPath, ".") : servletPath;
        });
        val flowId = StringUtils.substringAfterLast('/' + RegExUtils.removePattern((CharSequence) flowPath, "#.*"), "/").trim();
        return StringUtils.removeStart(CasProtocolConstants.ENDPOINT_LOGIN, "/").equals(flowId)
            && StringUtils.isBlank(request.getParameter(CasWebflowConstants.PARAMETER_FLOW_EXECUTION_KEY));
    }

    /**
     * Determine if this request should be supported.
     *
     * @param request  the request
     * @param response the response
     * @return true/false
     */
    boolean supports(HttpServletRequest request, HttpServletResponse response);

    @Override
    default int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
