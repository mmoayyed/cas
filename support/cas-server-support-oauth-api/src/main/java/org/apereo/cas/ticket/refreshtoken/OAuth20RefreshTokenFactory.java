package org.apereo.cas.ticket.refreshtoken;

import module java.base;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.ticket.Ticket;
import org.apereo.cas.ticket.TicketFactory;
import org.apache.commons.lang3.StringUtils;

/**
 * Factory to create OAuth refresh tokens.
 *
 * @author Jerome Leleu
 * @since 5.0.0
 */
public interface OAuth20RefreshTokenFactory extends TicketFactory {

    /**
     * Create a refresh token.
     *
     * @param service              the service
     * @param authentication       the authentication
     * @param ticketGrantingTicket the ticket granting ticket
     * @param scopes               the scopes
     * @param resources            the resource indicators of the grant
     * @param clientId             the client id
     * @param accessToken          the access token created with this refresh token
     * @param requestClaims        the request claims
     * @param responseType         the response type
     * @param grantType            the grant type
     * @return the refresh token
     * @throws Throwable the throwable
     */
    OAuth20RefreshToken create(Service service, Authentication authentication,
                               Ticket ticketGrantingTicket,
                               Collection<String> scopes,
                               Collection<String> resources,
                               String clientId,
                               String accessToken,
                               Map<String, Map<String, Object>> requestClaims,
                               OAuth20ResponseTypes responseType,
                               OAuth20GrantTypes grantType)
            throws Throwable;

    /**
     * Create a refresh token that is granted for no particular resource.
     *
     * @param service              the service
     * @param authentication       the authentication
     * @param ticketGrantingTicket the ticket granting ticket
     * @param scopes               the scopes
     * @param clientId             the client id
     * @param accessToken          the access token created with this refresh token
     * @param requestClaims        the request claims
     * @param responseType         the response type
     * @param grantType            the grant type
     * @return the refresh token
     * @throws Throwable the throwable
     */
    default OAuth20RefreshToken create(final Service service, final Authentication authentication,
                                       final Ticket ticketGrantingTicket,
                                       final Collection<String> scopes,
                                       final String clientId,
                                       final String accessToken,
                                       final Map<String, Map<String, Object>> requestClaims,
                                       final OAuth20ResponseTypes responseType,
                                       final OAuth20GrantTypes grantType)
            throws Throwable {
        return create(service, authentication, ticketGrantingTicket, scopes, Set.of(),
            clientId, accessToken, requestClaims, responseType, grantType);
    }

    /**
     * Create refresh token without authentication.
     *
     * @param service              the service
     * @param ticketGrantingTicket the ticket granting ticket
     * @param clientId             the client id
     * @param responseType         the response type
     * @param grantType            the grant type
     * @return the oauth refresh token
     * @throws Throwable the throwable
     */
    default OAuth20RefreshToken create(final Service service,
                                       final Ticket ticketGrantingTicket,
                                       final String clientId,
                                       final OAuth20ResponseTypes responseType,
                                       final OAuth20GrantTypes grantType)
            throws Throwable {
        return create(service, null,
            ticketGrantingTicket, new ArrayList<>(),
            clientId, StringUtils.EMPTY, new HashMap<>(),
            OAuth20ResponseTypes.CODE, OAuth20GrantTypes.AUTHORIZATION_CODE);
    }

    /**
     * Create a refresh token that is not issued as a new token, such as a stateless token expanded from its compact form,
     * which was counted when it was issued: it is neither counted toward, nor refused by, the maximum number of active
     * refresh tokens of the client, nor tracked under a single sign-on session. This default delegates to
     * {@link #create(Service, Authentication, Ticket, Collection, Collection, String, String, Map, OAuth20ResponseTypes, OAuth20GrantTypes)},
     * so a factory that enforces the maximum number of active refresh tokens there must override it.
     *
     * @param service        the service
     * @param authentication the authentication
     * @param scopes         the scopes
     * @param resources      the resources
     * @param clientId       the client id
     * @param accessToken    the access token
     * @param requestClaims  the claims requested with the {@code claims} parameter
     * @param responseType   the response type
     * @param grantType      the grant type
     * @return the refresh token
     * @throws Throwable the throwable
     */
    default OAuth20RefreshToken createUncounted(final Service service,
                                                final Authentication authentication,
                                                final Collection<String> scopes,
                                                final Collection<String> resources,
                                                final String clientId,
                                                final String accessToken,
                                                final Map<String, Map<String, Object>> requestClaims,
                                                final OAuth20ResponseTypes responseType,
                                                final OAuth20GrantTypes grantType)
            throws Throwable {
        return create(service, authentication, null, scopes, resources, clientId, accessToken, requestClaims, responseType, grantType);
    }
}
