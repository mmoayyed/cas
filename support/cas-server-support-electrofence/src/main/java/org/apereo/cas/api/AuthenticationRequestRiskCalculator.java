package org.apereo.cas.api;

import module java.base;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.services.RegisteredService;
import org.apereo.inspektr.common.web.ClientInfo;

/**
 * This is {@link AuthenticationRequestRiskCalculator}.
 *
 * @author Misagh Moayyed
 * @since 5.1.0
 */
@FunctionalInterface
public interface AuthenticationRequestRiskCalculator {
    /**
     * Calculate authentication risk score.
     *
     * @param authentication the authentication
     * @param service        the service
     * @param clientInfo     the client info
     * @return the authentication risk score
     */
    AuthenticationRiskScore calculate(Authentication authentication,
                                      RegisteredService service,
                                      ClientInfo clientInfo);

    /**
     * The name of this calculator, which identifies its score when the risk of an authentication attempt is explained.
     *
     * @return the name
     */
    default String getName() {
        return getClass().getSimpleName();
    }

    /**
     * How much this calculator counts towards the overall risk score, which is the weighted average of the scores of
     * all calculators. A weight of zero keeps this calculator out of the overall score and its verdict, while its score
     * is still reported when the risk is explained.
     *
     * @return the weight
     */
    default double getWeight() {
        return 1;
    }
}
