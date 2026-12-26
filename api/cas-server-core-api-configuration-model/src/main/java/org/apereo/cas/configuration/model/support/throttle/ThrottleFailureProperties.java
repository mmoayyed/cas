package org.apereo.cas.configuration.model.support.throttle;

import module java.base;
import org.apereo.cas.configuration.support.DurationCapable;
import org.apereo.cas.configuration.support.RequiresModule;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;

/**
 * Configuration properties class for cas.throttle.
 *
 * @author Misagh Moayyed
 * @since 6.4.0
 */
@RequiresModule(name = "cas-server-support-throttle")
@Getter
@Setter
@Accessors(chain = true)
public class ThrottleFailureProperties implements Serializable {
    @Serial
    private static final long serialVersionUID = 7647772524660134142L;

    /**
     * Number of failed login attempts counted within the range, from the first of them, after which further attempts
     * are throttled until the range has passed. A successful login clears the failures counted for its user.
     */
    private int threshold = -1;

    /**
     * Period of time in seconds in which failed login attempts are counted toward the threshold, starting with the first
     * of them.
     */
    private int rangeSeconds = -1;

    /**
     * Indicate the number of seconds the account should remain
     * in a locked/throttled state before it can be released
     * to continue again. If no value is specified, the failures
     * counted within the range alone decide.
     */
    @DurationCapable
    private String throttleWindowSeconds = "0";

    /**
     * Factor by which the lock window grows each time the same client address and username are locked again while
     * their earlier locks are remembered: the lock window is multiplied by this factor once for every earlier lock, up to
     * the maximum lock window. A factor of one or less keeps every lock at the lock window.
     */
    private double throttleWindowMultiplier = 2;

    /**
     * The longest a lock may last as it grows with repeated locks, which is also how long the locks of a client address
     * and username are remembered after the last of them, or after the last failure, so that a lock soon after them
     * grows further. A maximum no longer than the lock window keeps every lock at the lock window and remembers nothing.
     */
    @DurationCapable
    private String maxThrottleWindowSeconds = "PT1H";

    /**
     * Number of failed login attempts for a username, from every client address together, counted within the account
     * range from the first of them, after which further attempts for the username are throttled from every address until
     * the account range has passed. This applies while failed attempts are throttled at all, and only to requests that
     * name a username. The default, ten failures in fifteen minutes, follows a common directory lockout policy: tight
     * enough to stop guessing spread over many addresses, and short enough that anyone who knows a username and fails on
     * purpose locks the account out for fifteen minutes at most. A value that is not positive turns it off.
     */
    private int accountThreshold = 10;

    /**
     * Period of time in seconds in which failed login attempts for a username, from every client address together, are
     * counted toward the account threshold, starting with the first of them, which is also how long the username stays
     * throttled once the threshold is reached. A value that is not positive turns counting per username off.
     */
    private int accountRangeSeconds = 900;

    /**
     * Factor of the failure threshold that caps the attempts of a client address alone, such as multifactor token
     * submissions that name no username, that may be in progress at once, failed ones in the window included. Since
     * everyone behind the address shares its attempts, they are not held back at the threshold itself, but a burst of
     * attempts sent together cannot exceed this many times the threshold before the first of them fails. A factor below
     * one counts as one.
     */
    private int addressConcurrencyFactor = 5;
}
