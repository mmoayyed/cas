package org.apereo.cas.oidc.util;

import module java.base;
import org.apereo.cas.oidc.OidcConstants;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.profile.OAuth20UserProfile;
import org.apereo.cas.util.DigestUtils;
import org.apereo.cas.web.CasSessionStore;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Records, in the session, the fresh login that the request object of an authorization request, or the pushed
 * authorization request it refers to, asks for with {@code prompt=login} or {@code max_age=0}. Unlike the same values on
 * the authorize URL, these cannot be removed from the request once the end-user logged in again, so the request keeps
 * asking; the record tells the login it asked for apart from an earlier one. A record is kept under a digest of the client
 * and of the {@code request_uri}, else of the request object, so the login handshake and the consent view that resume
 * the same request find it. It is pending until the callback of a new login marks it as met, or until a login at or after
 * the instant it was made is seen. A record older than {@link #RECORD_LIFETIME} counts as absent, so an abandoned request
 * does not exempt the same request sent again later; the authorization endpoints remove it once they answer the request
 * (see {@link org.apereo.cas.support.oauth.OAuth20Constants#REQUEST_ATTRIBUTE_ANSWERED_SESSION_ATTRIBUTES}).
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@UtilityClass
@Slf4j
public class OidcEmbeddedFreshLogin {
    /**
     * How long a record is kept.
     */
    public static final Duration RECORD_LIFETIME = Duration.ofMinutes(10);

    private static final String KEY_PREFIX = "OidcEmbeddedFreshLogin-";

    private static final String PENDING = "pending";

    private static final String MET = "met";

    /**
     * The session key of the record for the authorization request: a digest of the client and of the {@code request_uri},
     * else of the request object.
     *
     * @param request the request
     * @return the key, when the request has a request object or a {@code request_uri}
     */
    public static Optional<String> getKey(final HttpServletRequest request) {
        val clientId = Objects.toString(request.getParameter(OAuth20Constants.CLIENT_ID), StringUtils.EMPTY);
        return Optional.ofNullable(request.getParameter(OidcConstants.REQUEST_URI))
            .filter(StringUtils::isNotBlank)
            .or(() -> Optional.ofNullable(request.getParameter(OAuth20Constants.REQUEST)).filter(StringUtils::isNotBlank))
            .map(source -> KEY_PREFIX + DigestUtils.sha256(clientId + '|' + source));
    }

    /**
     * Record that the authorization request asks for a fresh login, unless a current record exists.
     *
     * @param request      the request
     * @param response     the response
     * @param sessionStore the session store
     */
    public static void recordRequested(final HttpServletRequest request, final HttpServletResponse response,
                                       final CasSessionStore sessionStore) {
        getKey(request)
            .filter(key -> findRecord(request, sessionStore, key).isEmpty())
            .ifPresent(key -> {
                LOGGER.debug("Recording the fresh login asked for by the request object or pushed request as [{}]", key);
                sessionStore.set(request, response, key, PENDING + ':' + Instant.now(Clock.systemUTC()).getEpochSecond());
            });
    }

    /**
     * Mark the authorization request as met by the new login that the callback just validated, for
     * {@link #RECORD_LIFETIME} from now, however long the login took.
     *
     * @param request      the request
     * @param response     the response
     * @param sessionStore the session store
     */
    public static void recordMet(final HttpServletRequest request, final HttpServletResponse response,
                                 final CasSessionStore sessionStore) {
        getKey(request).ifPresent(key -> {
            LOGGER.debug("The fresh login recorded as [{}] has happened", key);
            sessionStore.set(request, response, key, MET + ':' + Instant.now(Clock.systemUTC()).getEpochSecond());
        });
    }

    /**
     * Whether the fresh login the authorization request asks for has happened: its current record was marked as met, or
     * the authentication behind the profile happened at or after the record was made.
     *
     * @param request      the request
     * @param sessionStore the session store
     * @param profile      the profile
     * @return true or false
     */
    public static boolean isMet(final HttpServletRequest request, final CasSessionStore sessionStore, final OAuth20UserProfile profile) {
        return getKey(request)
            .filter(key -> isRecordMet(request, sessionStore, key)
                || findRecord(request, sessionStore, key).filter(recordedAt -> OidcRequestSupport.isAuthenticatedSince(profile, recordedAt)).isPresent())
            .isPresent();
    }

    private static boolean isRecordMet(final HttpServletRequest request, final CasSessionStore sessionStore, final String key) {
        return findRecord(request, sessionStore, key).isPresent()
            && sessionStore.get(request, key).map(Object::toString).filter(value -> value.startsWith(MET + ':')).isPresent();
    }

    private static Optional<Instant> findRecord(final HttpServletRequest request, final CasSessionStore sessionStore, final String key) {
        val now = Instant.now(Clock.systemUTC());
        return sessionStore.get(request, key)
            .map(Object::toString)
            .map(value -> NumberUtils.toLong(StringUtils.substringAfter(value, ':'), -1))
            .filter(epochSecond -> epochSecond >= 0)
            .map(Instant::ofEpochSecond)
            .filter(recordedAt -> !recordedAt.plus(RECORD_LIFETIME).isBefore(now));
    }
}
