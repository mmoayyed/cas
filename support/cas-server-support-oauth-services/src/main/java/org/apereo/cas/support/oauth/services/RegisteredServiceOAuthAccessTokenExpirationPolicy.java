package org.apereo.cas.support.oauth.services;

import module java.base;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * This is {@link RegisteredServiceOAuthAccessTokenExpirationPolicy}.
 *
 * @author Misagh Moayyed
 * @since 6.1.0
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.CLASS)
public interface RegisteredServiceOAuthAccessTokenExpirationPolicy extends Serializable {

    /**
     * Maximum time this token is valid.
     *
     * @return max time to kill.
     */
    String getMaxTimeToLive();

    /**
     * Get the TTL of this ticket, in seconds.
     *
     * @return the time to live
     */
    String getTimeToKill();

    /**
     * Maximum number of active access tokens that an application
     * can receive. If the application requests more that this limit,
     * the request will be denied and the access token will not be issued.
     * The limit is shared by all users of the application: the access tokens of the application that have not expired are counted, whichever
     * user, single sign-on session (or none) and redirect URI they were issued for.
     * Zero or less means no limit.
     *
     * @return number of tokens
     */
    long getMaxActiveTokens();
}
