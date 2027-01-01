package org.apereo.cas.logout;

import module java.base;
import org.apereo.cas.authentication.principal.Service;
import lombok.Builder;

/**
 * This is {@link LogoutRedirectionResponse}.
 *
 * @author Misagh Moayyed
 * @param service the service the logout returns to; none when left out
 * @param logoutRedirectUrl the url to redirect to; none when left out
 * @param logoutPostUrl the url to post to; none when left out
 * @param logoutPostData the data to post; none when left out
 * @since 6.3.0
 */
@Builder
public record LogoutRedirectionResponse(Optional<Service> service, Optional<String> logoutRedirectUrl,
    Optional<String> logoutPostUrl, Map<String, Object> logoutPostData) {
    public LogoutRedirectionResponse {
        service = Objects.requireNonNullElseGet(service, Optional::empty);
        logoutRedirectUrl = Objects.requireNonNullElseGet(logoutRedirectUrl, Optional::empty);
        logoutPostUrl = Objects.requireNonNullElseGet(logoutPostUrl, Optional::empty);
        logoutPostData = Objects.requireNonNullElseGet(logoutPostData, HashMap::new);
    }
}
