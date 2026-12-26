package org.apereo.cas.support.oauth.services;

import module java.base;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * This is {@link RegisteredServiceOAuthRefreshTokenExpirationPolicy}.
 *
 * @author Misagh Moayyed
 * @since 6.1.0
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.CLASS)
public interface RegisteredServiceOAuthRefreshTokenExpirationPolicy extends Serializable {
    /**
     * Time to kill for this ticket.
     *
     * @return time to kill.
     */
    String getTimeToKill();

    /**
     * Maximum number of active refresh tokens that an application
     * can receive. If the application requests more that this limit,
     * the request will be denied and the refresh token will not be issued.
     * The limit is shared by all users of the application: the refresh tokens of the application that have not expired are counted, whichever
     * user, single sign-on session (or none) and redirect URI they were issued for.
     * Zero or less means no limit.
     *
     * @return number of tokens
     */
    long getMaxActiveTokens();
}
