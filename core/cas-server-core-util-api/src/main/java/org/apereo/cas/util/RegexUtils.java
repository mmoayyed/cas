package org.apereo.cas.util;

import module java.base;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.security.web.util.matcher.IpAddressMatcher;

/**
 * Utility class to assist with regex operations.
 *
 * @author Misagh Moayyed
 * @since 5.0.0
 */
@Slf4j
@UtilityClass
public class RegexUtils {

    /**
     * A pattern match that does not match anything.
     */
    public static final Pattern MATCH_NOTHING_PATTERN = Pattern.compile("a^");

    /**
     * Flag to indicate that the regex should be case sensitive.
     * By default, regex matching is case insensitive.
     */
    public static final int FLAG_CASE_SENSITIVE = 0;

    private static final Pattern IP_ADDRESS_OR_RANGE = Pattern.compile(
        "(\\d{1,3}(\\.\\d{1,3}){3}|\\[?[0-9a-f.]*:[0-9a-f:.]*]?)(/\\d{1,3})?", Pattern.CASE_INSENSITIVE);

    private static final String PROBE_CHARACTERS = "a0./-_ %=";

    private static final List<String> PROBE_PAIRS = List.of("a.", "a/", "a-", "0.", "0/", "0-");

    private static final int SHORT_PROBE_REPEAT = 40;

    private static final int LONG_PROBE_LENGTH = 2048;

    private static final String PROBE_ENDING = "\n!";

    private static final String METACHARACTERS = "\\[]{}()*+?|$^";

    private static final Pattern INLINE_FLAGS = Pattern.compile("^\\(\\?[a-zA-Z]+\\)");

    private static final Cache<String, Pattern> PATTERN_CACHE = Caffeine.newBuilder()
        .expireAfterAccess(15, TimeUnit.MINUTES)
        .maximumSize(10_000)
        .build();
    
    /**
     * Check to see if the specified pattern is a valid regular expression.
     *
     * @param pattern the pattern
     * @return whether this is a valid regex or not
     */
    public static boolean isValidRegex(final String pattern) {
        try {
            if (StringUtils.isNotBlank(pattern)) {
                computePattern(pattern);
                return true;
            }
        } catch (final PatternSyntaxException exception) {
            LOGGER.debug("Pattern [{}] is not a valid regular expression pattern: [{}]", pattern, exception.getDescription());
        }
        return false;
    }

    /**
     * Concatenate all elements in the given collection to form a regex pattern.
     *
     * @param requiredValues  the required values
     * @param caseInsensitive the case insensitive
     * @return the pattern
     */
    public static Pattern concatenate(final Collection<?> requiredValues, final boolean caseInsensitive) {
        val pattern = requiredValues
            .stream()
            .map(Object::toString)
            .collect(Collectors.joining("|", "(", ")"));
        return createPattern(pattern, caseInsensitive ? Pattern.CASE_INSENSITIVE : 0);
    }

    /**
     * Creates the pattern. Matching is by default
     * case insensitive.
     *
     * @param pattern the pattern, may not be null.
     * @return the pattern or {@link RegexUtils#MATCH_NOTHING_PATTERN}
     * if pattern is null or invalid.
     */
    public static Pattern createPattern(@Nullable final String pattern) {
        return createPattern(pattern, Pattern.CASE_INSENSITIVE);
    }

    /**
     * Creates the pattern with the given flags.
     *
     * @param pattern the pattern, may be null.
     * @param flags   the flags
     * @return the compiled pattern or {@link RegexUtils#MATCH_NOTHING_PATTERN} if pattern is null or invalid.
     */
    public static Pattern createPattern(@Nullable final String pattern, final int flags) {
        if (StringUtils.isBlank(pattern)) {
            LOGGER.warn("Pattern cannot be null/blank");
            return MATCH_NOTHING_PATTERN;
        }
        try {
            return computePattern(pattern, flags);
        } catch (final PatternSyntaxException exception) {
            LOGGER.debug("Pattern [{}] is not a valid regex: [{}]", pattern, exception.getDescription());
            return MATCH_NOTHING_PATTERN;
        }
    }

    /**
     * Matches the entire region for the string.
     *
     * @param pattern the pattern
     * @param value   the string
     * @return true/false
     * @see Matcher#matches()
     */
    public static boolean matches(final Pattern pattern, final String value) {
        return pattern.matcher(value).matches();
    }

    /**
     * Matches boolean.
     *
     * @param pattern       the pattern
     * @param value         the value
     * @param completeMatch the complete match
     * @return true/false
     */
    public static boolean matches(final Pattern pattern, final String value, final boolean completeMatch) {
        val matcher = pattern.matcher(value);
        LOGGER.debug("Matching value [{}] against pattern [{}]", value, pattern.pattern());
        if (completeMatch) {
            return matcher.matches();
        }
        return matcher.find();
    }

    /**
     * Attempts to find the next sub-sequence of the input sequence that matches the pattern.
     *
     * @param pattern the pattern
     * @param value   the string
     * @return true/false
     * @see Matcher#find()
     */
    public static boolean find(final Pattern pattern, final String value) {
        return pattern.matcher(value).find();
    }

    /**
     * Attempts to find the next sub-sequence of the input sequence that matches the pattern.
     *
     * @param pattern the pattern
     * @param value   the string
     * @return true/false
     */
    public static boolean find(@Nullable final String pattern, @Nullable final String value) {
        return find(pattern, value, Pattern.CASE_INSENSITIVE);
    }

    /**
     * Find match.
     *
     * @param pattern the pattern
     * @param value   the value
     * @param flags   the flags
     * @return true/false
     */
    public static boolean find(@Nullable final String pattern, @Nullable final String value, final int flags) {
        return StringUtils.isNotBlank(value) && createPattern(pattern, flags).matcher(value).find();
    }

    /**
     * Find first in the list of items provided.
     *
     * @param pattern  the regex pattern
     * @param elements the elements
     * @return the optional
     */
    public static Optional<String> findFirst(@Nullable final String pattern, final Collection elements) {
        val compiledPattern = createPattern(pattern);
        return elements
            .stream()
            .filter(entry -> find(compiledPattern, entry.toString()))
            .findFirst();
    }

    /**
     * Find first matching pattern in the given collection of elements.
     *
     * @param patterns the patterns
     * @param elements the elements
     * @return the optional
     */
    public static Optional<String> findFirst(final Collection<String> patterns, final Collection elements) {
        return patterns
            .stream()
            .map(RegexUtils::createPattern)
            .flatMap(compiledPattern -> elements.stream().filter(r -> find(compiledPattern, r.toString())))
            .findFirst();
    }

    /**
     * Whether a pattern finds, or with a complete match matches, the value, giving up once the timeout has passed.
     * Java regular expressions do not stop when their thread is interrupted, so a pattern prone to catastrophic
     * backtracking would otherwise run for as long as its input allows. The value is read through a character sequence
     * that fails once the deadline has passed, which ends the evaluation. A pattern that recurses too deeply for the
     * value, as a repeated alternation does over a long value, cannot be evaluated either.
     *
     * @param pattern       the pattern
     * @param value         the value
     * @param completeMatch whether the pattern must match the whole value, or find a part of it
     * @param timeout       how long the evaluation may take
     * @return whether the pattern matches, or empty when the evaluation ran out of time or stack
     */
    public static Optional<Boolean> matchesWithin(final Pattern pattern, final CharSequence value,
                                                  final boolean completeMatch, final Duration timeout) {
        val matcher = pattern.matcher(new TimeLimitedCharSequence(value, System.nanoTime() + timeout.toNanos()));
        try {
            return Optional.of(completeMatch ? matcher.matches() : matcher.find());
        } catch (RegexTimeoutException _) {
            LOGGER.debug("Pattern [{}] took longer than [{}] to evaluate", pattern.pattern(), timeout);
            return Optional.empty();
        } catch (StackOverflowError _) {
            LOGGER.debug("Pattern [{}] recursed too deeply to evaluate", pattern.pattern());
            return Optional.empty();
        }
    }

    /**
     * Whether a pattern is prone to catastrophic backtracking, where evaluating it against some inputs takes time that
     * grows with a high power of their length, as with several {@code .*} in a row or a counted repetition of a group that
     * ends in one, or to recursing too deeply on long inputs. Java remembers where a repeated group has failed, which
     * defuses the classic nested repetitions such as {@code (a+)+}, but not those. The pattern, compiled as
     * {@link #createPattern(String)} compiles it, is tried with crafted inputs that such patterns choke on: its literal
     * prefix, followed by a character, or a character and a separator, repeated a few dozen and a few thousand times, and
     * an ending that fails the match. The pattern is prone when any try, as a complete match or a find, takes longer than
     * the timeout or runs out of stack. This is a probe, not a proof: a pattern that passes is not guaranteed to be safe for
     * every input.
     *
     * @param pattern the pattern
     * @param timeout how long one try may take
     * @return true when a try ran out of time or stack; false for patterns that are fast on every try, or invalid
     */
    public static boolean isCatastrophicRegex(final String pattern, final Duration timeout) {
        if (!isValidRegex(pattern)) {
            return false;
        }
        val compiled = createPattern(pattern);
        return catastrophicBacktrackingProbes(pattern)
            .stream()
            .anyMatch(probe -> matchesWithin(compiled, probe, true, timeout).isEmpty()
                || matchesWithin(compiled, probe, false, timeout).isEmpty());
    }

    /**
     * Matches ip address.
     * <p>
     * The pattern is a full IP address or a netmask; otherwise, it is a regular expression
     * that must match the entire address, so that {@code 127.+} does not match {@code 10.127.0.1}.
     * Shortened IPv4 forms such as {@code 10.1} are regular expressions, not the address {@code 10.0.0.1}.
     * A list of addresses, as a forwarded header can carry, never matches.
     *
     * @param pattern    the pattern
     * @param remoteAddr the remote addr
     * @return true or false
     */
    public static boolean matchesIpAddress(final String pattern, final String remoteAddr) {
        if (IP_ADDRESS_OR_RANGE.matcher(pattern).matches()) {
            try {
                val ipAddressMatcher = new IpAddressMatcher(pattern);
                LOGGER.trace("Attempting to match [{}] against [{}] as a IP or netmask", remoteAddr, pattern);
                return ipAddressMatcher.matches(remoteAddr);
            } catch (final Exception e) {
                LOGGER.trace("Falling back to regex match. Couldn't match [{}] against [{}] as an IP address or netmask: [{}]",
                    remoteAddr, pattern, e.getMessage());
            }
        }
        return StringUtils.isNotBlank(remoteAddr) && !StringUtils.contains(remoteAddr, ',')
            && matches(createPattern(pattern), remoteAddr);
    }

    /**
     * The inputs that {@link #isCatastrophicRegex(String, Duration)} tries: the literal prefix of the pattern, then a
     * repeated unit, then an ending that fails the match. Units are the probe characters, the letters and digits the
     * pattern names, and a letter or a digit followed by a separator.
     *
     * @param pattern the pattern
     * @return the inputs
     */
    private static List<String> catastrophicBacktrackingProbes(final String pattern) {
        val units = new LinkedHashSet<String>();
        PROBE_CHARACTERS.chars().forEach(character -> units.add(Character.toString(character)));
        pattern.toLowerCase(Locale.ROOT).chars()
            .filter(Character::isLetterOrDigit)
            .forEach(character -> units.add(Character.toString(character)));
        units.addAll(PROBE_PAIRS);
        val prefix = literalPrefix(pattern);
        return units.stream()
            .flatMap(unit -> Stream.of(prefix + unit.repeat(SHORT_PROBE_REPEAT) + PROBE_ENDING,
                prefix + unit.repeat(LONG_PROBE_LENGTH / unit.length()) + PROBE_ENDING))
            .toList();
    }

    /**
     * The text every match of the pattern starts with, as far as it can be read without evaluating the pattern: after an
     * anchor and inline flags, literal and escaped characters, single-character classes and the first alternative of a
     * plain group, skipping those made optional and stopping at the first repeated or other construct.
     *
     * @param pattern the pattern
     * @return the prefix, possibly empty
     */
    private static String literalPrefix(final String pattern) {
        val prefix = new StringBuilder();
        var index = 0;
        for (var attempt = 0; attempt < 2; attempt++) {
            if (pattern.startsWith("^", index)) {
                index++;
            }
            val flags = INLINE_FLAGS.matcher(pattern.substring(index));
            if (flags.find()) {
                index += flags.end();
            }
        }
        while (index < pattern.length()) {
            val token = literalAt(pattern, index);
            if (token == null) {
                break;
            }
            val next = token.getValue();
            val quantifier = next < pattern.length() ? pattern.charAt(next) : ' ';
            if (quantifier == '?' || quantifier == '*') {
                index = next + 1;
                continue;
            }
            prefix.append(token.getKey());
            if (quantifier == '+' || quantifier == '{') {
                break;
            }
            index = next;
        }
        return prefix.toString();
    }

    /**
     * The literal text at a position of the pattern and the position after it: an escaped symbol, a single-character
     * class, the first alternative of a plain group, or a character that is not a metacharacter. An unescaped dot is
     * kept as a dot, which it matches.
     *
     * @param pattern the pattern
     * @param index   the position
     * @return the literal and the position after it, or null when the pattern has some other construct there
     */
    private static Map.@Nullable Entry<String, Integer> literalAt(final String pattern, final int index) {
        val current = pattern.charAt(index);
        if (current == '\\') {
            return index + 1 < pattern.length() && !Character.isLetterOrDigit(pattern.charAt(index + 1))
                ? Map.entry(String.valueOf(pattern.charAt(index + 1)), index + 2)
                : null;
        }
        if (current == '[') {
            return index + 2 < pattern.length() && pattern.charAt(index + 2) == ']' && "^\\".indexOf(pattern.charAt(index + 1)) < 0
                ? Map.entry(String.valueOf(pattern.charAt(index + 1)), index + 3)
                : null;
        }
        if (current == '(') {
            val closing = pattern.indexOf(')', index);
            if (closing < 0) {
                return null;
            }
            val alternative = StringUtils.substringBefore(StringUtils.removeStart(pattern.substring(index + 1, closing), "?:"), "|");
            return StringUtils.containsAny(alternative, METACHARACTERS) ? null : Map.entry(alternative, closing + 1);
        }
        return METACHARACTERS.indexOf(current) >= 0 ? null : Map.entry(String.valueOf(current), index + 1);
    }

    private static Pattern computePattern(final String pattern) {
        return computePattern(pattern, 0);
    }

    private static Pattern computePattern(final String pattern, final int flags) {
        return PATTERN_CACHE.get(pattern + '|' + flags, p -> Pattern.compile(pattern, flags));
    }

    /**
     * A character sequence that fails once a deadline has passed, so that a regular expression reading it stops.
     *
     * @param value    the characters
     * @param deadline the deadline, in {@link System#nanoTime()} terms
     */
    private record TimeLimitedCharSequence(CharSequence value, long deadline) implements CharSequence {
        @Override
        public int length() {
            return value.length();
        }

        @Override
        public char charAt(final int index) {
            if (System.nanoTime() - deadline > 0) {
                throw new RegexTimeoutException();
            }
            return value.charAt(index);
        }

        @Override
        public CharSequence subSequence(final int start, final int end) {
            return new TimeLimitedCharSequence(value.subSequence(start, end), deadline);
        }

        @Override
        public String toString() {
            return value.toString();
        }
    }

    private static final class RegexTimeoutException extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 5287386163734419537L;
    }
}
