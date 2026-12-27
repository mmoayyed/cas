package org.apereo.cas.oidc.ticket;

import module java.base;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.ticket.AbstractTicket;
import org.apereo.cas.ticket.ExpirationPolicy;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import lombok.Getter;
import lombok.val;

/**
 * This is {@link OidcDefaultCibaRequest}.
 *
 * @author Misagh Moayyed
 * @since 7.1.0
 */
@Getter
public class OidcDefaultCibaRequest extends AbstractTicket implements OidcCibaRequest {
    @Serial
    private static final long serialVersionUID = 2209847487395823514L;

    @JsonIgnore
    private final String prefix = OidcCibaRequest.PREFIX;

    private final Set<String> scopes;

    private final String clientId;

    private final Authentication authentication;

    private final String encodedId;

    private boolean ready;

    @JsonSetter(nulls = Nulls.AS_EMPTY)
    private Set<String> resources = new LinkedHashSet<>();
    
    public OidcDefaultCibaRequest(final String id,
                                  final Authentication authentication,
                                  final ExpirationPolicy expirationPolicy,
                                  @JsonSetter(nulls = Nulls.AS_EMPTY)
                                  final Set<String> scopes,
                                  final String clientId,
                                  final String encodedId) {
        super(id, expirationPolicy);
        this.scopes = scopes;
        this.clientId = clientId;
        this.authentication = authentication;
        this.encodedId = encodedId;
    }

    /**
     * The id given to the client. A stateless request is given its own id, which is already encrypted;
     * other requests are given their id encoded.
     *
     * @return the encoded id
     */
    @Override
    public String getEncodedId() {
        return isStateless() ? getId() : encodedId;
    }

    /**
     * A copy of this request whose authentication is the one of the approving user. The copy keeps the id, expiration
     * policy, tenant, times and count of uses, properties, stateless and expired state, ready flag, scopes, client id,
     * encoded id and resources; this request, which the ticket registry may hold and other threads read, is left as it is
     * until the copy is stored.
     *
     * @param authentication the authentication of the approving user
     * @return the copy
     */
    @Override
    public OidcCibaRequest approvedBy(final Authentication authentication) {
        val copy = new OidcDefaultCibaRequest(getId(), authentication, getExpirationPolicy(), scopes, clientId, encodedId);
        copy.setTenantId(getTenantId());
        copy.setCreationTime(getCreationTime());
        copy.setLastTimeUsed(getLastTimeUsed());
        copy.setPreviousTimeUsed(getPreviousTimeUsed());
        copy.setCountOfUses(getCountOfUses());
        copy.setProperties(new HashMap<>(getProperties()));
        copy.setResources(resources);
        copy.ready = ready;
        if (isStateless()) {
            copy.markTicketStateless();
        }
        if (isExpiredInternal()) {
            copy.markTicketExpired();
        }
        return copy;
    }

    @Override
    @CanIgnoreReturnValue
    public OidcCibaRequest markTicketReady() {
        this.ready = true;
        return this;
    }

    @Override
    public void setResources(final Collection<String> resources) {
        this.resources = resources == null ? new LinkedHashSet<>() : new LinkedHashSet<>(resources);
    }
}
