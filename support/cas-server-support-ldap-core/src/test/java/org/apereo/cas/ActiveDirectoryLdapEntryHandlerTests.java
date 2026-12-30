package org.apereo.cas;

import module java.base;
import org.apereo.cas.persondir.ActiveDirectoryLdapEntryHandler;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junitpioneer.jupiter.DefaultTimeZone;
import org.ldaptive.LdapAttribute;
import org.ldaptive.LdapEntry;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link ActiveDirectoryLdapEntryHandlerTests}.
 *
 * @author Misagh Moayyed
 * @since 7.2.0
 */
@Tag("ActiveDirectory")
class ActiveDirectoryLdapEntryHandlerTests {
    private static final long FILE_TIME_OF_UNIX_EPOCH = 116_444_736_000_000_000L;

    @Test
    void verifyAccountLocked() {
        val handler = new ActiveDirectoryLdapEntryHandler();
        val entry = LdapEntry.builder()
            .attributes(LdapAttribute.builder().name("userAccountControl")
                .values(String.valueOf(ActiveDirectoryLdapEntryHandler.LOCKOUT))
                .build())
            .build();
        assertNull(handler.apply(entry));
    }

    @Test
    void verifyAccountExpired() {
        val handler = new ActiveDirectoryLdapEntryHandler();
        val entry = LdapEntry.builder()
            .attributes(LdapAttribute.builder().name("userAccountControl")
                .values(String.valueOf(ActiveDirectoryLdapEntryHandler.PASSWORD_EXPIRED))
                .build())
            .build();
        assertNull(handler.apply(entry));
    }

    @Test
    @DefaultTimeZone("America/New_York")
    void verifyAccountExpiredByDate() {
        val expiration = Instant.now(Clock.systemUTC()).minus(Duration.ofHours(1));
        assertNull(new ActiveDirectoryLdapEntryHandler().apply(getEntryExpiringAt(toFileTime(expiration))));
    }

    @Test
    @DefaultTimeZone("Asia/Tokyo")
    void verifyAccountNotYetExpiredByDate() {
        val expiration = Instant.now(Clock.systemUTC()).plus(Duration.ofHours(1));
        assertNotNull(new ActiveDirectoryLdapEntryHandler().apply(getEntryExpiringAt(toFileTime(expiration))));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, Long.MAX_VALUE})
    void verifyAccountNeverExpires(final long accountExpires) {
        assertNotNull(new ActiveDirectoryLdapEntryHandler().apply(getEntryExpiringAt(accountExpires)));
    }

    @Test
    void verifyAccountLogonHours() {
        val handler = new ActiveDirectoryLdapEntryHandler();
        val logonHours = new byte[21];
        for (var day = 1; day <= 6; day++) {
            for (var hour = 1; hour < 23; hour++) {
                val bitIndex = day * 24 + hour;
                val byteIndex = bitIndex / 8;
                val bitPosition = 7 - (bitIndex % 8);
                logonHours[byteIndex] |= (byte) (1 << bitPosition);
            }
        }
        
        val entry = LdapEntry.builder()
            .attributes(LdapAttribute.builder().name("logonHours")
                .values(logonHours)
                .build())
            .build();
        assertDoesNotThrow(() -> handler.apply(entry));
    }
    
    @Test
    void verifyAccountDisabled() {
        val handler = new ActiveDirectoryLdapEntryHandler();
        val entry = LdapEntry.builder()
            .attributes(LdapAttribute.builder().name("userAccountControl")
                .values(String.valueOf(ActiveDirectoryLdapEntryHandler.ACCOUNT_DISABLED))
                .build())
            .build();
        assertNull(handler.apply(entry));
    }

    private static long toFileTime(final Instant instant) {
        return FILE_TIME_OF_UNIX_EPOCH + instant.toEpochMilli() * 10_000;
    }

    private static LdapEntry getEntryExpiringAt(final long accountExpires) {
        return LdapEntry.builder()
            .attributes(LdapAttribute.builder().name("accountExpires")
                .values(String.valueOf(accountExpires))
                .build())
            .build();
    }
}
