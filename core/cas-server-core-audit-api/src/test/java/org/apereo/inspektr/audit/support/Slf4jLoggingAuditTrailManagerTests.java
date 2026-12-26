package org.apereo.inspektr.audit.support;

import module java.base;
import org.apereo.inspektr.audit.AuditActionContext;
import org.apereo.inspektr.audit.AuditTrailManager;
import org.apereo.inspektr.common.web.ClientInfo;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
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

    /**
     * A value that holds the entry separator cannot add fields to a single-line entry: the separator, and the backslash
     * that escapes it, are escaped, so the entry splits into as many fields as one for a plain username, and a typed
     * backslash followed by {@code n} is told apart from an escaped line break.
     */
    @Test
    void verifySeparatorCannotForgeFields() {
        val manager = new Slf4jLoggingAuditTrailManager();
        manager.setUseSingleLine(true);
        val clientInfo = new ClientInfo("1.2.3.4", "5.6.7.8", "agent", "London");
        val when = LocalDateTime.now(Clock.systemUTC());
        val plain = manager.toString(new AuditActionContext("casuser", "TEST", "AUTHENTICATION_FAILED", "CAS", when, clientInfo));
        val forged = manager.toString(new AuditActionContext("a,AUTHENTICATION_SUCCESS", "TEST", "AUTHENTICATION_FAILED", "CAS", when, clientInfo));
        val plainFields = splitEntry(plain, ",");
        val forgedFields = splitEntry(forged, ",");
        assertEquals(plainFields.size(), forgedFields.size());
        assertEquals("a,AUTHENTICATION_SUCCESS", forgedFields.get(1));
        assertEquals("AUTHENTICATION_FAILED", forgedFields.get(3));

        val typed = manager.toString(new AuditActionContext("casuser\\nWHO: admin\\", "TEST", "AUTHENTICATION_FAILED", "CAS", when, clientInfo));
        val broken = manager.toString(new AuditActionContext("casuser\nWHO: admin", "TEST", "AUTHENTICATION_FAILED", "CAS", when, clientInfo));
        assertTrue(typed.contains("casuser\\\\nWHO: admin\\\\,"));
        assertTrue(broken.contains("casuser\\nWHO: admin,"));
        assertEquals("casuser\\nWHO: admin\\", splitEntry(typed, ",").get(1));
        assertEquals("casuser\nWHO: admin", splitEntry(broken, ",").get(1));

        manager.setEntrySeparator(" | ");
        val piped = manager.toString(new AuditActionContext("a | AUTHENTICATION_SUCCESS", "TEST", "AUTHENTICATION_FAILED", "CAS", when, clientInfo));
        assertTrue(piped.contains("a\\ \\|\\ AUTHENTICATION_SUCCESS | TEST | "));
        assertEquals("a | AUTHENTICATION_SUCCESS", splitEntry(piped, " | ").get(1));
    }

    /**
     * Every character of a separator of several characters is escaped wherever it occurs in a value, so a value that
     * ends with the start of the separator, or holds part of it, never merges with the separator that follows it; the
     * letters that follow a backslash in other escapes are escaped by their code, so they still read back as written.
     * A separator that holds a backslash, which starts every escape, is refused.
     */
    @Test
    void verifySeparatorOfSeveralCharactersCannotMerge() {
        val manager = new Slf4jLoggingAuditTrailManager();
        manager.setUseSingleLine(true);
        val clientInfo = new ClientInfo("1.2.3.4", "5.6.7.8", "agent|", "London");
        val when = LocalDateTime.now(Clock.systemUTC());
        manager.setEntrySeparator("||");
        val plain = splitEntry(manager.toString(new AuditActionContext("casuser", "TEST", "AUTHENTICATION_FAILED", "CAS", when, clientInfo)), "||");
        val entry = manager.toString(new AuditActionContext("admin|", "|TEST", "AUTHENTICATION_FAILED", "CAS", when, clientInfo));
        assertTrue(entry.contains("admin\\|||\\|TEST||"), entry);
        val fields = splitEntry(entry, "||");
        assertEquals(plain.size(), fields.size());
        assertEquals("admin|", fields.get(1));
        assertEquals("|TEST", fields.get(2));
        assertEquals("AUTHENTICATION_FAILED", fields.get(3));
        assertEquals("agent|", fields.get(5));

        manager.setEntrySeparator("n");
        val lettered = manager.toString(new AuditActionContext("ann\nn\n", "TEST", "AUTHENTICATION_FAILED", "CAS", when, clientInfo));
        assertEquals("ann\nn\n", splitEntry(lettered, "n").get(1));
        assertEquals("AUTHENTICATION_FAILED", splitEntry(lettered, "n").get(3));

        assertThrows(IllegalArgumentException.class, () -> manager.setEntrySeparator("\\|"));
        assertEquals("n", manager.getEntrySeparator());
    }

    /**
     * In the JSON format, a principal that is itself JSON stays a string under {@code who}, while a resource CAS
     * writes as JSON is still written as an object.
     *
     * @param singleLine whether entries are written on a single line
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void verifyJsonPrincipalIsText(final boolean singleLine) {
        val manager = new Slf4jLoggingAuditTrailManager();
        manager.setUseSingleLine(singleLine);
        manager.setAuditFormat(AuditTrailManager.AuditFormats.JSON);
        val clientInfo = new ClientInfo("1.2.3.4", "5.6.7.8", "{\"agent\":\"forged\"}", "London");
        val context = new AuditActionContext("{\"id\":\"admin\"}", "{\"service\":\"https://app.example.org\"}",
            "AUTHENTICATION_FAILED", "CAS", LocalDateTime.now(Clock.systemUTC()), clientInfo);
        val entry = AuditTrailManager.MAPPER.readValue(manager.toString(context), Map.class);
        assertEquals("{\"id\":\"admin\"}", entry.get("who"));
        assertEquals("{\"agent\":\"forged\"}", entry.get("userAgent"));
        assertEquals(Map.of("service", "https://app.example.org"), entry.get("what"));
    }

    /**
     * The fields of a single-line entry, split at each separator that no escape covers, with their escapes undone: a
     * backslash followed by {@code u} and four hexadecimal digits, or by one other character.
     *
     * @param entry     the entry
     * @param separator the separator
     * @return the fields
     */
    private static List<String> splitEntry(final String entry, final String separator) {
        val fields = new ArrayList<String>();
        val field = new StringBuilder();
        var index = 0;
        while (index < entry.length()) {
            val character = entry.charAt(index);
            if (character == '\\' && index + 1 < entry.length()) {
                val next = entry.charAt(index + 1);
                if (next == 'u' && index + 6 <= entry.length()) {
                    field.append((char) Integer.parseInt(entry.substring(index + 2, index + 6), 16));
                    index += 6;
                } else {
                    field.append(switch (next) {
                        case 'n' -> '\n';
                        case 'r' -> '\r';
                        default -> next;
                    });
                    index += 2;
                }
            } else if (entry.startsWith(separator, index)) {
                fields.add(field.toString());
                field.setLength(0);
                index += separator.length();
            } else {
                field.append(character);
                index++;
            }
        }
        return fields;
    }
}
