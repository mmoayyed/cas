package org.apereo.cas.util.crypto;

import module java.base;
import org.apereo.cas.util.RandomUtils;
import org.apereo.cas.util.RegexUtils;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.codec.digest.Crypt;
import org.apache.commons.lang3.BooleanUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * This is {@link GlibcCryptPasswordEncoder}.
 *
 * @author Martin Böhmer
 * @since 5.3.10
 */
@Slf4j
@AllArgsConstructor
public class GlibcCryptPasswordEncoder implements PasswordEncoder {
    private static final Pattern CRYPT_SALT_PATTERN = RegexUtils.createPattern("[./0-9A-Za-z]+");

    private static final int MD5_SALT_LENGTH = 8;

    private static final int SHA_SALT_LENGTH = 16;

    private final String encodingAlgorithm;

    private final int strength;

    private final String secret;

    @Override
    public String encode(final CharSequence password) {
        if (password == null) {
            return null;
        }

        if (StringUtils.isBlank(this.encodingAlgorithm)) {
            LOGGER.warn("No encoding algorithm is defined. Password cannot be encoded;");
            return null;
        }

        return Crypt.crypt(password.toString(), generateCryptSalt());
    }

    /**
     * Special note on DES UnixCrypt:
     * In DES UnixCrypt, so first two characters of the encoded password are the salt.
     * <p>
     * When you change your password, the {@code /bin/passwd} program selects a salt based on the time of day.
     * The salt is converted into a two-character string and is stored in the {@code /etc/passwd} file along with the
     * encrypted {@code "password."[10]} In this manner, when you type your password at login time, the same salt is used again.
     * UNIX stores the salt as the first two characters of the encrypted password.
     * <p>
     * Upper and lower case letters stand for different values in an encoded password, so the comparison is exact.
     *
     * @param rawPassword     the raw password as it was provided
     * @param encodedPassword the encoded password.
     * @return true/false
     */
    @Override
    public boolean matches(final CharSequence rawPassword, final String encodedPassword) {
        if (StringUtils.isBlank(encodedPassword)) {
            LOGGER.warn("The encoded password provided for matching is null. Returning false");
            return false;
        }
        var providedSalt = StringUtils.EMPTY;
        val lastDollarIndex = encodedPassword.lastIndexOf('$');
        if (lastDollarIndex == -1) {
            providedSalt = encodedPassword.substring(0, 2);
            LOGGER.debug("Assuming DES UnixCrypt as no delimiter could be found in the encoded password provided");
        } else {
            providedSalt = encodedPassword.substring(0, lastDollarIndex);
            LOGGER.debug("Encoded password uses algorithm [{}]", providedSalt.charAt(1));
        }
        val encodedRawPassword = Crypt.crypt(rawPassword.toString(), providedSalt);
        val matched = MessageDigest.isEqual(encodedRawPassword.getBytes(StandardCharsets.UTF_8), encodedPassword.getBytes(StandardCharsets.UTF_8));
        val msg = String.format("Provided password does %smatch the encoded password",
            BooleanUtils.toString(matched, StringUtils.EMPTY, "not "));
        LOGGER.debug(msg);
        return matched;
    }

    private String generateCryptSalt() {
        val cryptSalt = new StringBuilder();
        var saltLength = MD5_SALT_LENGTH;
        switch (this.encodingAlgorithm.toUpperCase(Locale.ENGLISH)) {
            case "1", "MD5" -> {
                cryptSalt.append("$1$");
                LOGGER.debug("Encoding with MD5 algorithm");
            }
            case "5", "SHA-256" -> {
                cryptSalt.append("$5$rounds=").append(this.strength).append('$');
                saltLength = SHA_SALT_LENGTH;
                LOGGER.debug("Encoding with SHA-256 algorithm and [{}] rounds", this.strength);
            }
            case "6", "SHA-512" -> {
                cryptSalt.append("$6$rounds=").append(this.strength).append('$');
                saltLength = SHA_SALT_LENGTH;
                LOGGER.debug("Encoding with SHA-512 algorithm and [{}] rounds", this.strength);
            }
            default -> {
                cryptSalt.append(this.encodingAlgorithm);
                LOGGER.debug("Encoding with DES UnixCrypt algorithm as no indicator for another algorithm was found.");
            }
        }
        return cryptSalt.append(resolveSaltValue(saltLength)).toString();
    }

    private String resolveSaltValue(final int saltLength) {
        if (StringUtils.isNotBlank(this.secret) && CRYPT_SALT_PATTERN.matcher(this.secret).matches()) {
            LOGGER.trace("The provided secret is used as a salt");
            return this.secret;
        }
        if (StringUtils.isNotBlank(this.secret)) {
            LOGGER.debug("The provided secret contains characters outside [./0-9A-Za-z] and cannot be used as a crypt salt; generating a random salt");
        }
        return RandomUtils.randomAlphanumeric(saltLength);
    }

}
