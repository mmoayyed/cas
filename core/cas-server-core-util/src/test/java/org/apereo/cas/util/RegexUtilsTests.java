package org.apereo.cas.util;

import module java.base;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.time.StopWatch;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for {@link RegexUtils}
 *
 * @author David Rodriguez
 * @since 5.1.0
 */
@Tag("Utility")
class RegexUtilsTests {

    @Test
    void verifyNotValidRegex() {
        val notValidRegex = "***";
        assertFalse(RegexUtils.isValidRegex(notValidRegex));
    }

    @Test
    void verifyBlankValidRegex() {
        var pattern = RegexUtils.createPattern(StringUtils.EMPTY);
        assertNotNull(pattern);
        assertSame(RegexUtils.MATCH_NOTHING_PATTERN, pattern);
        pattern = RegexUtils.createPattern("********");
        assertNotNull(pattern);
        assertSame(RegexUtils.MATCH_NOTHING_PATTERN, pattern);
    }

    @Test
    void verifyNullRegex() {
        assertFalse(RegexUtils.isValidRegex(null));
    }

    @Test
    void verifyIpAddressPatternMatchesEntireAddress() {
        assertTrue(RegexUtils.matchesIpAddress("127.+", "127.0.0.1"));
        assertTrue(RegexUtils.matchesIpAddress("10\\.0\\.0\\..+", "10.0.0.9"));
        assertTrue(RegexUtils.matchesIpAddress("10.0.0.0/24", "10.0.0.9"));
        assertTrue(RegexUtils.matchesIpAddress("FE80:.+", "fe80:0:0:0:0:0:0:1"));
        assertFalse(RegexUtils.matchesIpAddress("127.+", "10.127.0.1"));
        assertFalse(RegexUtils.matchesIpAddress("127.+", "203.0.127.5"));
        assertFalse(RegexUtils.matchesIpAddress("10\\.0\\.0", "10.0.0.9"));
        assertFalse(RegexUtils.matchesIpAddress("127.+", "127.0.0.1, 203.0.113.9"));
        assertFalse(RegexUtils.matchesIpAddress("127.0.0.1", "203.0.113.9, 127.0.0.1"));
        assertFalse(RegexUtils.matchesIpAddress(".+", StringUtils.EMPTY));
        assertFalse(RegexUtils.matchesIpAddress("10.1", "10.0.0.1"));
        assertFalse(RegexUtils.matchesIpAddress("86.151", "86.0.0.151"));
        assertTrue(RegexUtils.matchesIpAddress("0:0:0:0:0:0:0:1", "::1"));
        assertTrue(RegexUtils.matchesIpAddress("fe80::/10", "fe80:0:0:0:0:0:0:1"));
        assertTrue(RegexUtils.matchesIpAddress("[::1]", "0:0:0:0:0:0:0:1"));
    }

    @Test
    void verifyPatternCollection() {
        val patterns = List.of("^abc", "^\\d{3}\\w+");
        val result = RegexUtils.findFirst(patterns, List.of("hello", "world", "911/", "911Z")).orElseThrow();
        assertEquals("911Z", result);
    }

    @Test
    void verifyMatchesWithin() {
        val timeout = Duration.ofMillis(100);
        assertEquals(Optional.of(Boolean.TRUE), RegexUtils.matchesWithin(RegexUtils.createPattern("^https://.+"), "https://example.org", true, timeout));
        assertEquals(Optional.of(Boolean.TRUE), RegexUtils.matchesWithin(RegexUtils.createPattern("example"), "https://example.org", false, timeout));
        assertEquals(Optional.of(Boolean.FALSE), RegexUtils.matchesWithin(RegexUtils.createPattern("example"), "https://example.org", true, timeout));
        val catastrophic = RegexUtils.createPattern("^(.*a){12}$");
        val stopWatch = StopWatch.createStarted();
        assertTrue(RegexUtils.matchesWithin(catastrophic, "a".repeat(64) + '!', true, timeout).isEmpty());
        assertTrue(stopWatch.getTime() < 5000, () -> "Evaluation took " + stopWatch.getTime() + " [ms]");
    }

    @Test
    void verifyCatastrophicRegex() {
        val timeout = Duration.ofMillis(100);
        List.of("^https://.*.*.*.*.*\\.example\\.org$", "^(.*a){12}$", ".*.*.*.*.*.*x", "^https://slow.example.org/(.*a){12}$",
                "(?i)^(https|imaps)://app[.]example[.]org/(.*x){10}$")
            .forEach(pattern -> assertTrue(RegexUtils.isCatastrophicRegex(pattern, timeout), pattern));
        List.of("^https://app\\.example\\.org/.*", "^(https|imaps)://.*", ".*", "^https://(www\\.)?example\\.org(:\\d+)?/.*",
                "^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}$", "(unclosed", StringUtils.EMPTY)
            .forEach(pattern -> assertFalse(RegexUtils.isCatastrophicRegex(pattern, timeout), pattern));
    }

    @Test
    void verifyPatternPerformance() {
        val pattern = "^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}$";
        val stopWatch = new StopWatch();
        stopWatch.start();
        for (var i = 0; i < 1000; i++) {
            assertTrue(RegexUtils.isValidRegex(pattern));
            assertTrue(RegexUtils.createPattern(pattern).matcher("something@example.org").find());
        }
        stopWatch.stop();
        assertTrue(stopWatch.getTime() <= 2000,
            () -> "Pattern performance test time is " + stopWatch.getTime() + " [ms]");
    }
}
