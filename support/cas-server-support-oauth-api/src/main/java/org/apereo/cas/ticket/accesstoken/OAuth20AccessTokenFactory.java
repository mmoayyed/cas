package org.apereo.cas.ticket.accesstoken;

import module java.base;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.ticket.Ticket;
import org.apereo.cas.ticket.TicketFactory;
import org.jspecify.annotations.Nullable;

/**
 * Factory to create OAuth access tokens.
 *
 * @author Jerome Leleu
 * @since 5.0.0
 */
public interface OAuth20AccessTokenFactory extends TicketFactory {

    /**
     * Create an access token.
     *
     * @param service              the service
     * @param authentication       the authentication
     * @param ticketGrantingTicket the ticket granting ticket
     * @param scopes               the scopes
     * @param resources            the resource indicators the token is issued for
     * @param token                the token
     * @param clientId             the client id
     * @param requestClaims        the request claims
     * @param responseType         the response type
     * @param grantType            the grant type
     * @return the access token
     * @throws Throwable the throwable
     */
    OAuth20AccessToken create(Service service,
                              Authentication authentication,
                              @Nullable Ticket ticketGrantingTicket,
                              Collection<String> scopes,
                              Collection<String> resources,
                              @Nullable Ticket token,
                              String clientId,
                              Map<String, Map<String, Object>> requestClaims,
                              OAuth20ResponseTypes responseType,
                              OAuth20GrantTypes grantType)
            throws Throwable;

    /**
     * Create an access token that is issued for no particular resource.
     *
     * @param service              the service
     * @param authentication       the authentication
     * @param ticketGrantingTicket the ticket granting ticket
     * @param scopes               the scopes
     * @param token                the token
     * @param clientId             the client id
     * @param requestClaims        the request claims
     * @param responseType         the response type
     * @param grantType            the grant type
     * @return the access token
     * @throws Throwable the throwable
     */
    default OAuth20AccessToken create(final Service service,
                                      final Authentication authentication,
                                      @Nullable final Ticket ticketGrantingTicket,
                                      final Collection<String> scopes,
                                      @Nullable final Ticket token,
                                      final String clientId,
                                      final Map<String, Map<String, Object>> requestClaims,
                                      final OAuth20ResponseTypes responseType,
                                      final OAuth20GrantTypes grantType)
            throws Throwable {
        return create(service, authentication, ticketGrantingTicket, scopes, Set.of(), token,
            clientId, requestClaims, responseType, grantType);
    }

    /**
     * Create access token.
     *
     * @param service        the service
     * @param authentication the authentication
     * @param scopes         the scopes
     * @param clientId       the client id
     * @param responseType   the response type
     * @param grantType      the grant type
     * @return the access token
     * @throws Throwable the throwable
     */
    default OAuth20AccessToken create(final Service service,
                                      final Authentication authentication,
                                      final Collection<String> scopes,
                                      final String clientId,
                                      final OAuth20ResponseTypes responseType,
                                      final OAuth20GrantTypes grantType)
            throws Throwable {
        return create(service, authentication, null, scopes, null, clientId,
            new HashMap<>(), responseType, grantType);
    }

    /**
     * Create an access token that is not issued as a new token, and so is neither counted toward, nor refused by, the
     * maximum number of active access tokens of the client, nor tracked under a single sign-on session: a token that
     * stands for another one (see {@link #createSubjectTokenRepresentation}), or a stateless token expanded from its
     * compact form, which was counted when it was issued. This default delegates to
     * {@link #create(Service, Authentication, Ticket, Collection, Collection, Ticket, String, Map, OAuth20ResponseTypes, OAuth20GrantTypes)},
     * so a factory that enforces the maximum number of active access tokens there must override it.
     *
     * @param service        the service
     * @param authentication the authentication
     * @param scopes         the scopes
     * @param resources      the resources
     * @param clientId       the client id
     * @param requestClaims  the claims requested with the {@code claims} parameter
     * @param responseType   the response type
     * @param grantType      the grant type
     * @return the access token
     * @throws Throwable the throwable
     */
    default OAuth20AccessToken createUncounted(final Service service,
                                               final Authentication authentication,
                                               final Collection<String> scopes,
                                               final Collection<String> resources,
                                               final String clientId,
                                               final Map<String, Map<String, Object>> requestClaims,
                                               final OAuth20ResponseTypes responseType,
                                               final OAuth20GrantTypes grantType)
            throws Throwable {
        return create(service, authentication, null, scopes, resources, null, clientId, requestClaims, responseType, grantType);
    }

    /**
     * Create the access token that stands for the subject token of a token exchange (RFC 8693) when that subject token is
     * not an access token of CAS, such as an ID token or a token of a trusted issuer outside CAS. It only carries what the
     * exchange needs and is never issued or stored, so it is created with {@link #createUncounted}.
     *
     * @param service        the service
     * @param authentication the authentication
     * @param scopes         the scopes
     * @param clientId       the client id
     * @return the access token
     * @throws Throwable the throwable
     */
    default OAuth20AccessToken createSubjectTokenRepresentation(final Service service,
                                                                final Authentication authentication,
                                                                final Collection<String> scopes,
                                                                final String clientId)
            throws Throwable {
        return createUncounted(service, authentication, scopes, Set.of(), clientId, new HashMap<>(),
            OAuth20ResponseTypes.NONE, OAuth20GrantTypes.TOKEN_EXCHANGE);
    }
}
