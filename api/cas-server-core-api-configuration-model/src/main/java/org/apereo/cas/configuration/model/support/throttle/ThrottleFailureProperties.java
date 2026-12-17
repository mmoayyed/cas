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
}
