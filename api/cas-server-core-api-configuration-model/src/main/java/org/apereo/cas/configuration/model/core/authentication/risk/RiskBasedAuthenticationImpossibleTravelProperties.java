package org.apereo.cas.configuration.model.core.authentication.risk;

import module java.base;
import org.apereo.cas.configuration.support.RequiresModule;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;

/**
 * This is {@link RiskBasedAuthenticationImpossibleTravelProperties}.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Getter
@Setter
@Accessors(chain = true)
@RequiresModule(name = "cas-server-support-electrofence")
public class RiskBasedAuthenticationImpossibleTravelProperties implements Serializable {
    @Serial
    private static final long serialVersionUID = -2318840522950212318L;

    /**
     * Enable impossible travel checking, which compares the location of an authentication attempt with the
     * location of the most recent earlier authentication event of the same user, and considers the attempt
     * risky when getting from one to the other would take traveling faster than the maximum speed.
     */
    private boolean enabled;

    /**
     * The fastest speed, in kilometers per hour, at which a user may travel between two authentication
     * attempts. Faster travel is considered impossible and the attempt risky. The default is a little faster
     * than a commercial airliner.
     */
    private double maximumSpeed = 1000;

    /**
     * The shortest distance, in kilometers, between two locations for impossible travel to be considered.
     * Locations derived from IP addresses can be off by tens or hundreds of kilometers, so shorter moves
     * are ignored as noise, however fast they appear.
     */
    private double minimumDistance = 300;

    /**
     * Whether impossible travel alone decides that the authentication attempt is risky, regardless of the
     * scores of the other risk calculators. When turned off, the score of impossible travel is averaged with
     * the scores of the other calculators instead.
     */
    private boolean decisive = true;

    /**
     * How much this calculator counts towards the overall risk score, which is the weighted average of the scores
     * of all risk calculators. A weight of zero still reports the score of this calculator when the risk of an
     * authentication attempt is explained, but keeps it out of the overall score and its verdict.
     */
    private double weight = 1;
}
