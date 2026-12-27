package org.apereo.cas.qr.authentication;

import module java.base;
import org.apereo.cas.authentication.credential.BasicIdentifiableCredential;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.NonNull;

/**
 * This is {@link QRAuthenticationTokenCredential}.
 * The token is a bearer token: it is kept apart from the credential id, which is the device identifier
 * (and the principal id once the token is verified), so that logs, audit records and the authentication
 * metadata never carry the token.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@ToString(callSuper = true)
@Getter
@Setter
@NoArgsConstructor(force = true)
@EqualsAndHashCode(callSuper = true)
public class QRAuthenticationTokenCredential extends BasicIdentifiableCredential {
    @Serial
    private static final long serialVersionUID = -8234522701132144037L;

    @ToString.Exclude
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private String token;

    private String deviceId;

    public QRAuthenticationTokenCredential(final String token, @NonNull final String deviceId) {
        super(deviceId);
        this.token = token;
        this.deviceId = deviceId;
    }

    @Override
    public void clearSecrets() {
        token = StringUtils.EMPTY;
    }
}
