package org.apereo.cas.support.events.authentication.adaptive;

import module java.base;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.services.RegisteredService;
import org.apereo.cas.support.events.AbstractCasEvent;
import lombok.Getter;
import lombok.ToString;
import org.apereo.inspektr.common.web.ClientInfo;

/**
 * This is {@link CasRiskyAuthenticationDetectedEvent}.
 *
 * @author Misagh Moayyed
 * @since 5.1.0
 */
@ToString(callSuper = true)
@Getter
public class CasRiskyAuthenticationDetectedEvent extends AbstractCasEvent {

    @Serial
    private static final long serialVersionUID = 291168297497263298L;

    private final Authentication authentication;

    private final RegisteredService service;

    private final Object score;

    /**
     * What explains the risk score, such as the score of each risk calculator, recorded with the event.
     */
    private final Map<String, String> details;

    public CasRiskyAuthenticationDetectedEvent(final Object source,
                                               final Authentication authentication,
                                               final RegisteredService service,
                                               final Object riskScore,
                                               final ClientInfo clientInfo) {
        this(source, authentication, service, riskScore, clientInfo, Map.of());
    }

    public CasRiskyAuthenticationDetectedEvent(final Object source,
                                               final Authentication authentication,
                                               final RegisteredService service,
                                               final Object riskScore,
                                               final ClientInfo clientInfo,
                                               final Map<String, String> details) {
        super(source, clientInfo);
        this.authentication = authentication;
        this.service = service;
        this.score = riskScore;
        this.details = Map.copyOf(details);
    }
}
