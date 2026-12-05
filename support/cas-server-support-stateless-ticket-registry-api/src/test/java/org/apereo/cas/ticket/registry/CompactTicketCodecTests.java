package org.apereo.cas.ticket.registry;

import module java.base;
import org.apereo.cas.ticket.registry.compact.CompactTicketCodec;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link CompactTicketCodecTests}.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@Tag("Tickets")
class CompactTicketCodecTests {

    @Test
    void verifyFieldsRoundTripWithoutEscaping() {
        val nested = CompactTicketCodec.encodeValues(List.of("h1", StringUtils.EMPTY, "h,2:3#4"));
        val fields = new ArrayList<>(List.of("1727000000", StringUtils.EMPTY, "https://app.example.org/app,1,x:y#z|w;v=u",
            "CN=Jane Doe,OU=Staff:Faculty,O=Example", "ümlaut €uro 😀", nested));
        fields.add(null);
        val encoded = CompactTicketCodec.encode(fields);
        assertTrue(encoded.startsWith(CompactTicketCodec.VERSION + ";"));
        val decoded = CompactTicketCodec.decode(encoded);
        assertEquals(fields.size(), decoded.size());
        assertEquals(fields.subList(0, 6), decoded.subList(0, 6));
        assertEquals(StringUtils.EMPTY, decoded.get(6));
        assertEquals(List.of("h1", StringUtils.EMPTY, "h,2:3#4"), CompactTicketCodec.decodeValues(decoded.get(5)));
        assertTrue(CompactTicketCodec.decode(CompactTicketCodec.encode(List.of())).isEmpty());
        assertTrue(CompactTicketCodec.decodeValues(StringUtils.EMPTY).isEmpty());
    }

    @Test
    void verifyDefaultEnumValuesAreLeftEmpty() {
        assertEquals(StringUtils.EMPTY, CompactTicketCodec.encodeEnum(TimeUnit.SECONDS, TimeUnit.SECONDS));
        assertEquals(StringUtils.EMPTY, CompactTicketCodec.encodeEnum(null, TimeUnit.SECONDS));
        assertEquals(TimeUnit.MINUTES.name(), CompactTicketCodec.encodeEnum(TimeUnit.MINUTES, TimeUnit.SECONDS));
        assertEquals(TimeUnit.SECONDS, CompactTicketCodec.decodeEnum(StringUtils.EMPTY, TimeUnit.SECONDS));
        assertEquals(TimeUnit.MINUTES, CompactTicketCodec.decodeEnum(TimeUnit.MINUTES.name(), TimeUnit.SECONDS));
        assertEquals(TimeUnit.SECONDS, CompactTicketCodec.decodeEnum(TimeUnit.SECONDS.name(), TimeUnit.MINUTES));
        assertThrows(IllegalArgumentException.class, () -> CompactTicketCodec.decodeEnum("UNKNOWN", TimeUnit.SECONDS));
    }

    @ParameterizedTest
    @ValueSource(strings = {StringUtils.EMPTY, "2", "1;1:a", "3;1:a", "2;5:ab", "2;x:a", "2;:a", "2;1a", "2;-1:a", "2;9999999999:a", "2;+1:a"})
    void verifyMalformedValuesAreRejected(final String value) {
        assertThrows(IllegalArgumentException.class, () -> CompactTicketCodec.decode(value));
    }
}
