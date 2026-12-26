package org.apereo.cas.web.flow;

import module java.base;
import org.apereo.cas.aup.AcceptableUsagePolicyRequest;
import org.apereo.cas.authentication.AuthenticationException;
import org.apereo.cas.web.support.WebUtils;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.springframework.webflow.execution.RequestContext;
import jakarta.servlet.http.HttpServletRequest;

/**
 * This is {@link AcceptableUsagePolicyWebflowUtils}.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@UtilityClass
public class AcceptableUsagePolicyWebflowUtils {
    /**
     * What the acceptable usage policy is asked about during a sign-in: the authenticated user, the service and its
     * application, the locale of the browser, the messages of the flow and what the sign-in remembers, where acceptance
     * that lasts one sign-in is kept.
     *
     * @param requestContext the request context of the sign-in
     * @return the request for the acceptable usage policy repository
     */
    public static AcceptableUsagePolicyRequest toPolicyRequest(final RequestContext requestContext) {
        val authentication = WebUtils.getAuthentication(requestContext);
        if (authentication == null) {
            throw new AuthenticationException("Unable to determine authentication from the request context");
        }
        val locale = Optional.ofNullable(WebUtils.getHttpServletRequestFromExternalWebflowContext(requestContext))
            .map(HttpServletRequest::getLocale)
            .orElseGet(Locale::getDefault);
        return AcceptableUsagePolicyRequest.builder()
            .principal(authentication.getPrincipal())
            .service(WebUtils.getService(requestContext))
            .registeredService(WebUtils.getRegisteredService(requestContext))
            .locale(locale)
            .messageSource(requestContext.getActiveFlow().getApplicationContext())
            .loginAttributes(requestContext.getFlowScope().asMap())
            .build();
    }
}
