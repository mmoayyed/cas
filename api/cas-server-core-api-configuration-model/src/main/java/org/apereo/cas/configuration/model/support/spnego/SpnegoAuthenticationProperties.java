package org.apereo.cas.configuration.model.support.spnego;

import module java.base;
import org.apereo.cas.configuration.support.DurationCapable;
import org.apereo.cas.configuration.support.RequiredProperty;
import org.apereo.cas.configuration.support.RequiresModule;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;

/**
 * This is {@link SpnegoAuthenticationProperties}.
 *
 * @author Misagh Moayyed
 * @since 6.0.0
 */
@RequiresModule(name = "cas-server-support-spnego")
@Getter
@Setter
@Accessors(chain = true)
public class SpnegoAuthenticationProperties implements Serializable {
    @Serial
    private static final long serialVersionUID = 4513529663377430783L;

    /**
     * Jcifs Netbios cache policy.
     */
    private long cachePolicy = 600;

    /**
     * The Jcifs domain controller.
     */
    private String jcifsDomainController;

    /**
     * The Jcifs domain.
     */
    private String jcifsDomain;

    /**
     * The Jcifs password.
     */
    private String jcifsPassword;

    /**
     * The Jcifs service password, used to log the service principal in
     * when {@code cas.authn.spnego.system.use-subject-creds-only} is {@code true}.
     */
    private String jcifsServicePassword;

    /**
     * The Jcifs service principal, such as {@code HTTP/cas.example.org@EXAMPLE.ORG}. Its realm counts as a local realm,
     * which is removed from authenticated names.
     */
    @RequiredProperty
    private String jcifsServicePrincipal;

    /**
     * Spnego JCIFS timeout.
     */
    @DurationCapable
    private String timeout = "PT5M";

    /**
     * The Jcifs netbios wins.
     */
    private String jcifsNetbiosWins;

    /**
     * The Jcifs username.
     */
    private String jcifsUsername;
}

