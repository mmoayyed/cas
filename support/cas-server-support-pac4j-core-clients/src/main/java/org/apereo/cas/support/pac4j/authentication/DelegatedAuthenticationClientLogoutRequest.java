package org.apereo.cas.support.pac4j.authentication;

import module java.base;
import lombok.Builder;
import lombok.Getter;
import lombok.SuperBuilder;
import lombok.ToString;

/**
 * This is {@link DelegatedAuthenticationClientLogoutRequest}.
 *
 * @author Misagh Moayyed
 * @since 7.0.0
 */
@SuperBuilder(toBuilder = true)
@Getter
@ToString
public class DelegatedAuthenticationClientLogoutRequest implements Serializable {
    @Serial
    private static final long serialVersionUID = 4280830773566610694L;

    private final int status;

    private final String message;

    private final String location;

    private final String target;

    private final String clientName;

    /**
     * Fields of the form the browser posts to the identity provider when the logout request is sent with the POST
     * binding, such as the SAML request; empty when the browser is redirected instead.
     */
    @Builder.Default
    private final Map<String, String> data = new LinkedHashMap<>();
}
