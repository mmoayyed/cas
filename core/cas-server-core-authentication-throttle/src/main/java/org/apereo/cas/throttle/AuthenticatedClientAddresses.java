package org.apereo.cas.throttle;

import module java.base;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

/**
 * This is {@link AuthenticatedClientAddresses}, which remembers on this node the keys of client addresses alone whose
 * attempts authenticated successfully not long ago, so that throttling holds back the attempts in progress of such an
 * address at a multiple of the failure threshold, the address concurrency factor, rather than at the threshold itself
 * (see {@link AbstractThrottledSubmissionsStore#getAddressConcurrencyCap}). An address earns the factor only by showing
 * valid credentials, and loses it with the next failure that its owner counts for the address alone: every failure of
 * the administrative and MCP throttles, whose keys are the address alone, and failures of the authentication throttle
 * that count on a key naming no username, while failures counted under a username, which that key holds back at the
 * threshold anyway, leave it. At most a bounded number of addresses are remembered, each for
 * an hour after its last successful authentication; an address that is not remembered is held back at the threshold,
 * which errs on the safe side. Nothing is shared with other nodes.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
public class AuthenticatedClientAddresses {
    private static final int MAX_AUTHENTICATED_ADDRESSES = 10_000;

    private static final Duration AUTHENTICATED_ADDRESS_LIFETIME = Duration.ofHours(1);

    private final Cache<String, Boolean> addresses = Caffeine.newBuilder()
        .maximumSize(MAX_AUTHENTICATED_ADDRESSES)
        .expireAfterWrite(AUTHENTICATED_ADDRESS_LIFETIME)
        .build();

    /**
     * Remember that an attempt of the address authenticated successfully.
     *
     * @param key the key of the client address alone
     */
    public void authenticated(final String key) {
        addresses.put(key, Boolean.TRUE);
    }

    /**
     * Forget that the address authenticated, since one of its attempts failed.
     *
     * @param key the key of the client address alone
     */
    public void failed(final String key) {
        addresses.invalidate(key);
    }

    /**
     * Whether an attempt of the address authenticated successfully on this node not long ago, and no failure of the
     * address alone was counted since.
     *
     * @param key the key of the client address alone
     * @return true or false
     */
    public boolean isAuthenticated(final String key) {
        return addresses.getIfPresent(key) != null;
    }
}
