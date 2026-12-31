package org.apereo.cas.authentication.principal;

import module java.base;
import org.apereo.cas.CasProtocolConstants;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.web.UrlValidator;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;
import lombok.val;
import org.springframework.util.StringUtils;

/**
 * Default response builder that passes back the ticket
 * id to the original url of the service based on the response type.
 *
 * @author Misagh Moayyed
 * @since 4.2
 */
@EqualsAndHashCode(callSuper = true)
@Getter
@Setter
public class WebApplicationServiceResponseBuilder extends AbstractWebApplicationServiceResponseBuilder {

    @Serial
    private static final long serialVersionUID = -851233878780818494L;

    private int order = Integer.MAX_VALUE;

    public WebApplicationServiceResponseBuilder(final ServicesManager servicesManager,
                                                final UrlValidator urlValidator) {
        super(servicesManager, urlValidator);
    }

    @Override
    public Response build(final WebApplicationService service, final String serviceTicketId,
                          final Authentication authentication) {
        val parameters = new HashMap<String, String>();
        if (StringUtils.hasText(serviceTicketId)) {
            parameters.put(CasProtocolConstants.PARAMETER_TICKET, serviceTicketId);
        }

        val finalService = buildInternal(service, parameters);
        return switch (getWebApplicationServiceResponseType(finalService)) {
            case POST -> buildPost(finalService, parameters);
            case REDIRECT -> buildRedirect(finalService, parameters);
            case HEADER -> buildHeader(finalService, parameters);
        };
    }

    protected WebApplicationService buildInternal(final WebApplicationService service,
                                                  final Map<String, String> parameters) {
        return service;
    }
}
