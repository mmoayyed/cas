package org.apereo.cas.adaptors.duo.authn;

import module java.base;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.authentication.MultifactorAuthenticationCredential;
import org.apereo.cas.authentication.credential.AbstractCredential;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;

/**
 * This is {@link DuoSecurityUniversalPromptCredential}.
 * The first-factor authentication is only needed while the Duo Security response is verified,
 * to find the principal; it is not serialized, so it is not kept a second time inside the ticket-granting ticket.
 *
 * @author Misagh Moayyed
 * @since 5.0.0
 */
@ToString
@Setter
@Getter
@EqualsAndHashCode(of = "token", callSuper = true)
public class DuoSecurityUniversalPromptCredential extends AbstractCredential implements MultifactorAuthenticationCredential {
    @Serial
    private static final long serialVersionUID = -7571699733132111037L;

    @ToString.Exclude
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private String token;

    @JsonIgnore
    @ToString.Exclude
    private final transient @Nullable Authentication authentication;

    private String providerId;

    public DuoSecurityUniversalPromptCredential(final String token, final @Nullable Authentication authentication) {
        this.token = token;
        this.authentication = authentication;
    }

    @JsonCreator
    public DuoSecurityUniversalPromptCredential(@JsonProperty("token") final String token) {
        this(token, null);
    }

    @Override
    public void clearSecrets() {
        token = StringUtils.EMPTY;
    }

    /**
     * The id of the user the first-factor authentication names, never the Duo Security code: the code is exchanged for
     * the result of the second factor, so it is kept out of logs, audit records and the ticket-granting ticket.
     *
     * @return the principal id, {@link #UNKNOWN_ID} without a first-factor authentication, or blank without a code
     */
    @Override
    public String getId() {
        if (authentication != null) {
            return authentication.getPrincipal().getId();
        }
        return StringUtils.isBlank(token) ? StringUtils.EMPTY : UNKNOWN_ID;
    }
}
