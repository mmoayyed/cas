package org.apereo.cas.persondir;

import module java.base;
import lombok.EqualsAndHashCode;
import lombok.ToString;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.ldaptive.LdapEntry;
import org.ldaptive.handler.LdapEntryHandler;

/**
 * This is {@link ActiveDirectoryLdapEntryHandler}.
 *
 * @author Misagh Moayyed
 * @since 7.1.0
 */
@Slf4j
@EqualsAndHashCode(callSuper = false)
@ToString
public class ActiveDirectoryLdapEntryHandler implements LdapEntryHandler {
    /**
     * The user account is disabled.
     */
    public static final int ACCOUNT_DISABLED = 0x00000002;

    /**
     * The account is currently locked out.
     */
    public static final int LOCKOUT = 0x00000010;

    /**
     * Password expired flag.
     */
    public static final int PASSWORD_EXPIRED = 0x00800000;

    private static final Instant AD_EPOCH = Instant.parse("1601-01-01T00:00:00Z");
    private static final int DATE_TO_MILLISECONDS = 10000;

    @Override
    @SuppressWarnings("NullAway")
    public @Nullable LdapEntry apply(final LdapEntry ldapEntry) {
        val attr = ldapEntry.getAttribute("userAccountControl");
        if (attr != null) {
            val uac = Integer.parseInt(attr.getStringValue());
            if ((uac & LOCKOUT) == LOCKOUT) {
                LOGGER.warn("Account is locked with UAC [{}] for entry [{}]", uac, ldapEntry.getDn());
                return null;
            }
            if ((uac & ACCOUNT_DISABLED) == ACCOUNT_DISABLED) {
                LOGGER.warn("Account is disabled with UAC [{}] for entry [{}]", uac, ldapEntry.getDn());
                return null;
            }
            if ((uac & PASSWORD_EXPIRED) == PASSWORD_EXPIRED) {
                LOGGER.warn("Account has expired");
                return null;
            }
        }

        val accountExpires = ldapEntry.getAttribute("accountExpires");
        if (accountExpires != null) {
            val adDate = Long.parseLong(accountExpires.getStringValue());
            LOGGER.debug("Current active directory account expiration date [{}]", adDate);
            if (adDate > 0) {
                val accountExpiresDate = AD_EPOCH.plusMillis(adDate / DATE_TO_MILLISECONDS);
                val now = Instant.now(Clock.systemUTC());
                LOGGER.debug("Now: [{}], account expires at [{}]", now, accountExpiresDate);
                if (accountExpiresDate.isBefore(now)) {
                    LOGGER.warn("Account has expired with date [{}]", accountExpiresDate);
                    return null;
                }
            }
        }

        if (!isValidLogonHour(ldapEntry)) {
            LOGGER.warn("Logon Hours are invalid and no attributes will be used");
            return null;
        }
        return ldapEntry;
    }

    /**
     * Is the account allowed to log on at this hour? Active Directory keeps one bit for each hour of the week,
     * from Sunday midnight UTC and starting with the lowest bit of the first byte.
     *
     * @param ldapEntry the ldap entry
     * @return true if the account has no logon hours, or they include the current hour
     */
    protected boolean isValidLogonHour(final LdapEntry ldapEntry) {
        val logonHours = ldapEntry.getAttribute("logonHours");
        if (logonHours == null) {
            return true;
        }
        val now = ZonedDateTime.now(Clock.systemUTC());
        val startOfWeek = now.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY)).truncatedTo(ChronoUnit.DAYS);
        val hourOfWeek = (int) ChronoUnit.HOURS.between(startOfWeek, now);
        LOGGER.debug("Now: [{}], current hour of the week [{}]", now, hourOfWeek);
        return BitSet.valueOf(logonHours.getBinaryValue()).get(hourOfWeek);
    }
}
