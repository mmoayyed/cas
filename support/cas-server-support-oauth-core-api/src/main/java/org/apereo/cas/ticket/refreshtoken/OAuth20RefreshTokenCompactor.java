package org.apereo.cas.ticket.refreshtoken;

import module java.base;
import org.apereo.cas.authentication.principal.PrincipalFactory;
import org.apereo.cas.authentication.principal.ServiceFactory;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.support.oauth.util.OAuth20Utils;
import org.apereo.cas.ticket.Ticket;
import org.apereo.cas.ticket.TicketFactory;
import org.apereo.cas.ticket.expiration.FixedInstantExpirationPolicy;
import org.apereo.cas.ticket.registry.compact.CompactTicketAuthentication;
import org.apereo.cas.ticket.registry.compact.CompactTicketCodec;
import org.apereo.cas.ticket.registry.compact.TicketCompactor;
import org.apereo.cas.util.DateTimeUtils;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.ObjectProvider;

/**
 * This is {@link OAuth20RefreshTokenCompactor}.
 *
 * @author Misagh Moayyed
 * @since 7.1.0
 */
@RequiredArgsConstructor
public class OAuth20RefreshTokenCompactor implements TicketCompactor<OAuth20RefreshToken> {
    private static final int CLIENT_ID_INDEX = 3;

    private static final int SCOPES_INDEX = 4;

    private static final int RESPONSE_TYPE_INDEX = 5;

    private static final int GRANT_TYPE_INDEX = 6;

    private static final int AUTHORIZATION_DETAILS_INDEX = 7;

    private static final int RESOURCES_INDEX = 8;

    private static final int AUTHENTICATION_INDEX = 9;

    private static final int CLAIMS_INDEX = AUTHENTICATION_INDEX + CompactTicketAuthentication.FIELD_COUNT;

    private final ObjectProvider<TicketFactory> ticketFactory;

    private final ServiceFactory serviceFactory;

    private final PrincipalFactory principalFactory;

    private final Collection<String> retainedAuthenticationAttributes;

    @Getter
    private long maximumTicketLength = MAXIMUM_TICKET_LENGTH;

    @Override
    public void compactFields(final List<String> fields, final Ticket ticket) throws Exception {
        val refreshToken = (OAuth20RefreshToken) ticket;
        fields.add(StringUtils.defaultString(refreshToken.getService().getShortenedId()));
        fields.add(StringUtils.defaultString(refreshToken.getClientId()));
        fields.add(CompactTicketCodec.encodeValues(refreshToken.getScopes()));
        fields.add(CompactTicketCodec.encodeEnum(refreshToken.getResponseType(), OAuth20ResponseTypes.CODE));
        fields.add(CompactTicketCodec.encodeEnum(refreshToken.getGrantType(), OAuth20GrantTypes.AUTHORIZATION_CODE));
        fields.add(OAuth20Utils.toCompactAuthorizationDetails(refreshToken.getAuthorizationDetails()));
        fields.add(CompactTicketCodec.encodeValues(refreshToken.getResources()));
        CompactTicketAuthentication.compact(fields, refreshToken.getAuthentication(), retainedAuthenticationAttributes);
        val claims = OAuth20Utils.toCompactClaims(refreshToken.getClaims());
        if (StringUtils.isNotBlank(claims)) {
            fields.add(claims);
        }
    }

    @Override
    public Class<OAuth20RefreshToken> getTicketType() {
        return OAuth20RefreshToken.class;
    }

    @Override
    public Ticket expand(final String compactTicket) throws Throwable {
        val structure = parse(compactTicket, CLAIMS_INDEX, 1);
        val service = Objects.requireNonNull(serviceFactory.createService(structure.get(CompactTicketIndexes.SERVICE)));
        val authentication = CompactTicketAuthentication.expand(principalFactory, structure.ticketElements(), AUTHENTICATION_INDEX);
        val responseType = CompactTicketCodec.decodeEnum(structure.get(RESPONSE_TYPE_INDEX), OAuth20ResponseTypes.CODE);
        val grantType = CompactTicketCodec.decodeEnum(structure.get(GRANT_TYPE_INDEX), OAuth20GrantTypes.AUTHORIZATION_CODE);
        val claims = structure.ticketElements().size() > CLAIMS_INDEX
            ? OAuth20Utils.fromCompactClaims(structure.get(CLAIMS_INDEX))
            : new HashMap<String, Map<String, Object>>();
        val factory = (OAuth20RefreshTokenFactory) ticketFactory.getObject().get(getTicketType());
        val refreshToken = factory.createUncounted(service, authentication,
            CompactTicketCodec.decodeValues(structure.get(SCOPES_INDEX)),
            CompactTicketCodec.decodeValues(structure.get(RESOURCES_INDEX)), structure.get(CLIENT_ID_INDEX),
            null, claims, responseType, grantType);
        refreshToken.setAuthorizationDetails(OAuth20Utils.fromCompactAuthorizationDetails(structure.get(AUTHORIZATION_DETAILS_INDEX)));
        refreshToken.setCreationTime(DateTimeUtils.zonedDateTimeOf(structure.creationTime()));
        refreshToken.setExpirationPolicy(new FixedInstantExpirationPolicy(structure.expirationTime()));
        return refreshToken;
    }
}
