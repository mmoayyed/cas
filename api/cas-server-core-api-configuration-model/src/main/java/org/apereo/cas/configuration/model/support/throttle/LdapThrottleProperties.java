package org.apereo.cas.configuration.model.support.throttle;

import module java.base;
import org.apereo.cas.configuration.model.support.ldap.AbstractLdapSearchProperties;
import org.apereo.cas.configuration.support.RequiredProperty;
import org.apereo.cas.configuration.support.RequiresModule;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;

/**
 * This is {@link LdapThrottleProperties}.
 *
 * @author Misagh Moayyed
 * @since 6.6.0
 */
@RequiresModule(name = "cas-server-support-throttle-ldap")
@Getter
@Setter
@Accessors(chain = true)
public class LdapThrottleProperties extends AbstractLdapSearchProperties {
    @Serial
    private static final long serialVersionUID = 7519847618333749780L;

    /**
     * Name of LDAP attribute that represents the account locked status.
     * It is set to the account-locked value once failed authentication attempts
     * for the account are throttled. The default is the attribute of the LDAP
     * password policy (ppolicy) that records when an account was locked.
     */
    @RequiredProperty
    private String accountLockedAttribute = "pwdAccountLockedTime";

    /**
     * Value written into the account-locked attribute when the account is locked.
     * When left undefined, the time of the lock is written as a generalized time, which is what the password
     * policy expects: the directory then unlocks the account once its lockout duration has passed. Use a value
     * that matches the attribute's syntax otherwise, such as {@code true} for a boolean attribute, or
     * {@code 000001010000Z} for a password-policy lock that stays until an administrator resets it.
     */
    private String accountLockedValue;
}
