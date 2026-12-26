package org.apereo.cas.ticket.accesstoken;

import module java.base;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.support.oauth.services.OAuthRegisteredService;
import org.apereo.cas.support.oauth.services.RegisteredServiceOAuthAccessTokenExpirationPolicy;
import org.apereo.cas.support.oauth.util.OAuth20Utils;
import org.apereo.cas.ticket.ExpirationPolicy;
import org.apereo.cas.ticket.ExpirationPolicyBuilder;
import org.apereo.cas.ticket.Ticket;
import org.apereo.cas.ticket.UniqueTicketIdGenerator;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.ticket.tracking.TicketTrackingPolicy;
import org.apereo.cas.token.JwtBuilder;
import org.apereo.cas.util.HostNameBasedUniqueTicketIdGenerator;
import org.apereo.cas.util.function.FunctionUtils;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.val;

/**
 * Default OAuth access token factory.
 *
 * @author Jerome Leleu
 * @since 5.0.0
 */
@RequiredArgsConstructor
@Getter
public class OAuth20DefaultAccessTokenFactory implements OAuth20AccessTokenFactory {

    protected final UniqueTicketIdGenerator accessTokenIdGenerator;

    protected final TicketRegistry ticketRegistry;

    protected final ExpirationPolicyBuilder<OAuth20AccessToken> expirationPolicyBuilder;

    protected final JwtBuilder jwtBuilder;

    protected final ServicesManager servicesManager;

    protected final TicketTrackingPolicy descendantTicketsTrackingPolicy;

    public OAuth20DefaultAccessTokenFactory(
        final TicketRegistry ticketRegistry,
        final ExpirationPolicyBuilder<OAuth20AccessToken> expirationPolicyBuilder,
        final JwtBuilder jwtBuilder,
        final ServicesManager servicesManager,
        final TicketTrackingPolicy descendantTicketsTrackingPolicy) {
        this(new HostNameBasedUniqueTicketIdGenerator(), ticketRegistry, expirationPolicyBuilder,
            jwtBuilder, servicesManager, descendantTicketsTrackingPolicy);
    }

    /**
     * {@inheritDoc}
     * <p>
     * An access token created for the response type {@code id_token} only carries what an ID token is built from: it is
     * never issued or stored, so it is neither tracked under the single sign-on session nor counted toward, or refused
     * by, the maximum number of active access tokens. It keeps the single sign-on session, which the ID token is tied to.
     * The maximum number of active access tokens applies to the client: its access tokens that have not expired are
     * counted, whether or not they were issued with a single sign-on session and whatever their redirect URI. The
     * registration access token of OpenID Connect dynamic client registration, with the
     * {@link OAuth20Constants#CLIENT_CONFIGURATION_SCOPE} scope, is neither refused nor counted, so a client registered
     * with a limit of one can still be issued a token ({@link OAuth20Utils#isActiveTokenLimitReached}).
     */
    @Override
    public OAuth20AccessToken create(final Service service,
                                     final Authentication authentication,
                                     final Ticket ticketGrantingTicket,
                                     final Collection<String> scopes,
                                     final Collection<String> resources,
                                     final Ticket token,
                                     final String clientId,
                                     final Map<String, Map<String, Object>> requestClaims,
                                     final OAuth20ResponseTypes responseType,
                                     final OAuth20GrantTypes grantType)
            throws Throwable {
        val registeredService = OAuth20Utils.getRegisteredOAuthServiceByClientId(jwtBuilder.getServicesManager(), clientId);
        val issued = responseType != OAuth20ResponseTypes.ID_TOKEN;
        if (issued && !scopes.contains(OAuth20Constants.CLIENT_CONFIGURATION_SCOPE)) {
            val limitReached = OAuth20Utils.isActiveTokenLimitReached(ticketRegistry, OAuth20AccessToken.PREFIX,
                clientId, getMaxNumberOfAccessTokensAllowed(registeredService));
            FunctionUtils.throwIf(limitReached, () -> new IllegalArgumentException("Access token limit for %s is reached".formatted(clientId)));
        }
        return createAccessToken(registeredService, service, authentication, ticketGrantingTicket, scopes, resources, token,
            clientId, requestClaims, responseType, grantType, issued);
    }

    @Override
    public OAuth20AccessToken createUncounted(final Service service,
                                              final Authentication authentication,
                                              final Collection<String> scopes,
                                              final Collection<String> resources,
                                              final String clientId,
                                              final Map<String, Map<String, Object>> requestClaims,
                                              final OAuth20ResponseTypes responseType,
                                              final OAuth20GrantTypes grantType)
            throws Throwable {
        val registeredService = OAuth20Utils.getRegisteredOAuthServiceByClientId(jwtBuilder.getServicesManager(), clientId);
        return createAccessToken(registeredService, service, authentication, null, scopes, resources, null,
            clientId, requestClaims, responseType, grantType, false);
    }

    private OAuth20AccessToken createAccessToken(final OAuthRegisteredService registeredService,
                                                 final Service service,
                                                 final Authentication authentication,
                                                 final Ticket ticketGrantingTicket,
                                                 final Collection<String> scopes,
                                                 final Collection<String> resources,
                                                 final Ticket token,
                                                 final String clientId,
                                                 final Map<String, Map<String, Object>> requestClaims,
                                                 final OAuth20ResponseTypes responseType,
                                                 final OAuth20GrantTypes grantType,
                                                 final boolean tracked)
            throws Throwable {
        val expirationPolicyToUse = determineExpirationPolicyForService(registeredService);
        val accessTokenId = generateAccessTokenId(service, authentication);
        val exchangedToken = Optional.ofNullable(token).map(Ticket::getId).orElse(null);

        val authorizationDetails = OAuth20Utils.getAuthorizationDetails(token);

        val accessToken = new OAuth20DefaultAccessToken(accessTokenId, service, authentication,
            expirationPolicyToUse, ticketGrantingTicket, exchangedToken, scopes,
            clientId, requestClaims, responseType, grantType, authorizationDetails);
        accessToken.setResources(resources);
        
        FunctionUtils.doIfNotNull(service, _ -> accessToken.setTenantId(service.getTenant()));
        if (tracked) {
            descendantTicketsTrackingPolicy.trackTicket(ticketGrantingTicket, accessToken);
        }
        return accessToken;
    }

    private long getMaxNumberOfAccessTokensAllowed(final OAuthRegisteredService registeredService) {
        return Optional.ofNullable(registeredService)
            .map(OAuthRegisteredService::getAccessTokenExpirationPolicy)
            .map(RegisteredServiceOAuthAccessTokenExpirationPolicy::getMaxActiveTokens)
            .orElseGet(() -> jwtBuilder.getCasProperties().getAuthn().getOauth().getAccessToken().getMaxActiveTokensAllowed());
    }

    protected String generateAccessTokenId(final Service service, final Authentication authentication) throws Throwable {
        return accessTokenIdGenerator.getNewTicketId(OAuth20AccessToken.PREFIX);
    }

    @Override
    public Class<? extends Ticket> getTicketType() {
        return OAuth20AccessToken.class;
    }

    protected ExpirationPolicy determineExpirationPolicyForService(final OAuthRegisteredService registeredService) {
        return expirationPolicyBuilder.buildTicketExpirationPolicyFor(registeredService);
    }
}
