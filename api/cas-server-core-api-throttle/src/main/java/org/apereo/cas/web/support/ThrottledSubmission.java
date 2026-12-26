package org.apereo.cas.web.support;

import module java.base;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.SuperBuilder;
import lombok.With;
import lombok.extern.jackson.Jacksonized;
import lombok.val;

/**
 * This is {@link ThrottledSubmission}.
 *
 * @author Misagh Moayyed
 * @since 6.5.0
 */
@Data
@SuperBuilder
@AllArgsConstructor
@With
@Setter
@Jacksonized
@JsonInclude(JsonInclude.Include.NON_DEFAULT)
@NoArgsConstructor(force = true)
public class ThrottledSubmission implements Serializable {
    /**
     * Prefix of the keys that count the failures of a username from every client address.
     */
    public static final String ACCOUNT_KEY_PREFIX = "account;";

    /**
     * Prefix of the keys that count, per client address, the failures of requests that named a username whose username
     * and password were not what failed, such as multifactor token submissions with a username sent along.
     */
    public static final String UNCONFIRMED_KEY_PREFIX = "unconfirmed;";

    @Serial
    private static final long serialVersionUID = -853401483455717926L;

    private final String id;

    private final String key;

    @Builder.Default
    private final ZonedDateTime value = ZonedDateTime.now(Clock.systemUTC());

    private final String username;

    private final String clientIpAddress;

    /**
     * The tenant the attempts were made in, if any.
     */
    private final String tenant;

    /**
     * The username as throttling compares usernames, regardless of case, accents and spacing, which stores index so that
     * a username's records are found without reading every record.
     */
    private final String usernameKey;

    /**
     * The username a failed authentication of a client address alone was attempted for, such as a failed administrative
     * or MCP login, which the record shows. It is never the record's username: stores do not index it, and finding or
     * unlocking a user does not match it, since the record throttles the client address and not the user.
     */
    private final String attemptedUsername;

    /**
     * How many failures were recorded for the key in its window, which opens with the first of them and lasts for the
     * failure range; a failure made after the window has closed opens a new one.
     */
    private final int failures;

    /**
     * When the first of the failures counted for the key was recorded, which opened its window.
     */
    private final ZonedDateTime firstFailure;

    /**
     * How many times failures of the key turned into a throttle since its record was created.
     */
    private final int locks;

    /**
     * How many attempts of the key are in progress: counted when they started, before they could fail, and not yet
     * settled as a failure or given back. They hold back further attempts, but never throttle or lock the key.
     */
    private final int pending;

    /**
     * When the newest of the attempts in progress was counted. Attempts in progress are dropped once no attempt was
     * counted for the key for as long as its failure range, since a request that started that long ago has settled or
     * never will, as one that crashed or whose node was lost.
     */
    private final ZonedDateTime lastReservation;

    /**
     * The endpoint the last failure was submitted to.
     */
    private final String endpoint;

    /**
     * The CAS node that recorded the last failure.
     */
    private final String node;

    private ZonedDateTime expiration;

    /**
     * Compares the current time with the expiration time to determine
     * whether the submission has expired.
     *
     * @return true or false
     */
    public boolean hasExpiredAlready() {
        val now = ZonedDateTime.now(Clock.systemUTC());
        return expiration == null || now.isAfter(expiration) || now.isEqual(expiration);
    }

    /**
     * Determines whether the entry is still locked and in its expiration window.
     *
     * @return true/false
     */
    @JsonIgnore
    public boolean isStillInExpirationWindow() {
        val now = ZonedDateTime.now(Clock.systemUTC());
        return expiration != null && (expiration.isAfter(now) || expiration.isEqual(now));
    }
}
