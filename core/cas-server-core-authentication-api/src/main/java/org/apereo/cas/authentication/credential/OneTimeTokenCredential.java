package org.apereo.cas.authentication.credential;

import module java.base;
import org.apereo.cas.authentication.MutableCredential;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;

/**
 * This is {@link OneTimeTokenCredential}. The token is a secret (a one-time code, a WebAuthn session token):
 * it is kept apart from the credential id, left out of {@link #toString()} and never written out as JSON, so that
 * logs, audit records and the authentication kept in the ticket-granting ticket never carry it. The id is
 * {@link #UNKNOWN_ID} while a token is present, until the authentication handler sets it to the principal id,
 * and blank when no token is given, so a credential without a token is still not valid. The token is cleared
 * ({@link #clearSecrets()}) when the ticket-granting ticket that keeps the credential is built.
 *
 * @author Misagh Moayyed
 * @since 5.0.0
 */
@ToString
@Setter
@Getter
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
@SuppressWarnings("NullAway.Init")
public class OneTimeTokenCredential extends AbstractCredential implements MutableCredential {

    @Serial
    private static final long serialVersionUID = -7570600701132111037L;

    @ToString.Exclude
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private String token;

    private @Nullable String id;

    public OneTimeTokenCredential(final String token) {
        this.token = token;
    }

    @Override
    public void clearSecrets() {
        id = getId();
        token = StringUtils.EMPTY;
    }

    @Override
    public String getId() {
        if (StringUtils.isNotBlank(id)) {
            return id;
        }
        return StringUtils.isBlank(token) ? StringUtils.EMPTY : UNKNOWN_ID;
    }
}
