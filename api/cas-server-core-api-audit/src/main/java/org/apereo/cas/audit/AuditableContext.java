package org.apereo.cas.audit;

import module java.base;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.authentication.AuthenticationResult;
import org.apereo.cas.authentication.principal.Principal;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.services.RegisteredService;
import org.apereo.cas.ticket.ServiceTicket;
import org.apereo.cas.ticket.TicketGrantingTicket;
import lombok.Builder;
import lombok.Getter;
import lombok.SuperBuilder;
import org.jspecify.annotations.Nullable;

/**
 * This is {@link AuditableContext}.
 *
 * @author Misagh Moayyed
 * @author Dmitriy Kopylenko
 * @since 5.3.0
 */
@SuperBuilder
public class AuditableContext {

    private final @Nullable Service service;

    private final @Nullable RegisteredService registeredService;

    private final @Nullable Principal principal;

    private final @Nullable Authentication authentication;

    private final @Nullable ServiceTicket serviceTicket;

    private final @Nullable AuthenticationResult authenticationResult;

    private final @Nullable TicketGrantingTicket ticketGrantingTicket;

    private final @Nullable Object httpRequest;

    private final @Nullable Object httpResponse;

    @Builder.Default
    @Getter
    private Map<String, Object> properties = new LinkedHashMap<>();

    public Optional<Service> getService() {
        return Optional.ofNullable(service);
    }

    public Optional<RegisteredService> getRegisteredService() {
        return Optional.ofNullable(registeredService);
    }

    public Optional<Authentication> getAuthentication() {
        return Optional.ofNullable(authentication);
    }

    public Optional<Principal> getPrincipal() {
        return Optional.ofNullable(this.principal);
    }

    public Optional<ServiceTicket> getServiceTicket() {
        return Optional.ofNullable(serviceTicket);
    }

    public Optional<Object> getRequest() {
        return Optional.ofNullable(httpRequest);
    }

    public Optional<Object> getResponse() {
        return Optional.ofNullable(httpResponse);
    }

    public Optional<AuthenticationResult> getAuthenticationResult() {
        return Optional.ofNullable(authenticationResult);
    }

    public Optional<TicketGrantingTicket> getTicketGrantingTicket() {
        return Optional.ofNullable(ticketGrantingTicket);
    }
}
