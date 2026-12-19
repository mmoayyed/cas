package org.apereo.inspektr.audit.support;

import module java.base;
import org.apereo.inspektr.audit.AuditActionContext;
import org.apereo.inspektr.common.web.ClientInfo;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link Slf4jLoggingAuditTrailManagerTests}.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Tag("Audits")
class Slf4jLoggingAuditTrailManagerTests {

    /**
     * Values a client supplies, such as a username or a user agent, cannot end their line and forge audit entries:
     * line breaks and other control characters are escaped in single-line and multi-line entries alike.
     *
     * @param singleLine whether entries are written on a single line
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void verifyValuesCannotForgeEntries(final boolean singleLine) {
        val manager = new Slf4jLoggingAuditTrailManager();
        manager.setUseSingleLine(singleLine);
        val separator = Character.toString(0x2028);
        val clientInfo = new ClientInfo("1.2.3.4", "5.6.7.8", "agent\r\nWHO: admin", "London");
        val context = new AuditActionContext("casuser\nWHO: admin" + separator + Character.toString(0),
            "TEST", "AUTHENTICATION_FAILED", "CAS", LocalDateTime.now(Clock.systemUTC()), clientInfo);
        val entry = manager.toString(context);
        assertFalse(entry.contains("\r"));
        assertFalse(entry.contains(separator));
        assertEquals(singleLine ? 0 : 1, entry.lines().filter(line -> line.startsWith("WHO:")).count());
        assertTrue(entry.contains("casuser\\nWHO: admin\\" + "u2028\\" + "u0000"));
        assertTrue(entry.contains("agent\\r\\nWHO: admin"));
        if (singleLine) {
            assertFalse(entry.contains("\n"));
        }
    }
}
