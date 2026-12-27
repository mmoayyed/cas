package org.apereo.cas.authentication.credential;

import module java.base;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import org.apache.commons.lang3.StringUtils;

/**
 * Describes a one-time-password credential that contains an optional unique identifier and required password.
 * The primary difference between this component and {@link UsernamePasswordCredential} is that the username/ID is optional
 * in the former and requisite in the latter.
 * <p>
 * The id is safe to record; the one-time password is left out of {@link #toString()} and never written out as JSON, so
 * it reaches neither logs nor the authentication kept in the ticket-granting ticket, even though it is consumed by then.
 *
 * @author Marvin S. Addison
 * @since 4.0.0
 */
@Getter
@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = true, exclude = "password")
public class OneTimePasswordCredential extends BasicIdentifiableCredential {

    @Serial
    private static final long serialVersionUID = 1892587671827699709L;

    /**
     * One-time password.
     */
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private String password;

    @JsonCreator
    public OneTimePasswordCredential(@JsonProperty("id") final String id,
                                     @JsonProperty("password") final String password) {
        super(id);
        this.password = password;
    }

    @Override
    public void clearSecrets() {
        password = StringUtils.EMPTY;
    }
}
