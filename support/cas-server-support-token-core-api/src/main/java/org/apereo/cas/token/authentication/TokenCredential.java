package org.apereo.cas.token.authentication;

import module java.base;
import org.apereo.cas.authentication.Credential;
import org.apereo.cas.authentication.credential.BasicIdentifiableCredential;
import org.apereo.cas.authentication.principal.Service;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;
import org.apache.commons.lang3.StringUtils;

/**
 * This is {@link TokenCredential} that represents the user credentials in form of an encrypted token.
 * The token is a bearer token: it is kept apart from the credential id, which stays {@link Credential#UNKNOWN_ID}
 * until a handler verifies the token and identifies the credential by its principal, so that logs, audit records
 * and the authentication metadata never carry the token.
 *
 * @author Misagh Moayyed
 * @since 4.2.0
 */
@ToString(callSuper = true)
@Getter
@Setter
@EqualsAndHashCode(callSuper = true)
public class TokenCredential extends BasicIdentifiableCredential {

    @Serial
    private static final long serialVersionUID = 2749515041385101770L;

    @ToString.Exclude
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private String token;

    private Service service;

    public TokenCredential(final String token, final Service service) {
        super(Credential.UNKNOWN_ID);
        this.token = token;
        this.service = service;
    }

    @Override
    public void clearSecrets() {
        token = StringUtils.EMPTY;
    }

    /**
     * The token a credential presents: the token of a token credential, or the id of any other identifiable credential.
     *
     * @param credential the credential
     * @return the token
     */
    public static String tokenOf(final BasicIdentifiableCredential credential) {
        return credential instanceof final TokenCredential tokenCredential ? tokenCredential.getToken() : credential.getId();
    }
}
