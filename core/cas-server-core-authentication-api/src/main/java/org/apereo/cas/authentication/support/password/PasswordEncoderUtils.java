package org.apereo.cas.authentication.support.password;

import module java.base;
import org.apereo.cas.configuration.model.core.authentication.PasswordEncoderProperties;
import org.apereo.cas.util.RandomUtils;
import org.apereo.cas.util.crypto.DefaultPasswordEncoder;
import org.apereo.cas.util.crypto.GlibcCryptPasswordEncoder;
import org.apereo.cas.util.nativex.CasRuntimeHintsRegistrar;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.BooleanUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.context.ApplicationContext;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.LdapShaPasswordEncoder;
import org.springframework.security.crypto.password.NoOpPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.security.crypto.password.StandardPasswordEncoder;
import org.springframework.security.crypto.scrypt.SCryptPasswordEncoder;

/**
 * This is {@link PasswordEncoderUtils}.
 *
 * @author Misagh Moayyed
 * @since 5.2.0
 */
@Slf4j
@UtilityClass
public class PasswordEncoderUtils {
    private static final int DEFAULT_CPU_COST = 65536;

    private static final int DEFAULT_MEMORY_COST = 8;

    private static final int DEFAULT_PARALLELISM = 1;

    private static final int DEFAULT_KEY_LENGTH = 32;

    private static final int ARGON2_DEFAULT_MEMORY = 4096;

    private static final int ARGON2_DEFAULT_ITERATIONS = 3;

    /**
     * New password encoder password encoder.
     *
     * A blank type or {@code NONE} disables password encoding. A custom encoder, given as a fully qualified class
     * name or as a Groovy script, must be usable or no encoder is created at all: falling back to a no-op encoder
     * would compare submitted passwords with stored hashes as plain text and store new passwords unencoded.
     *
     * @param properties         the properties
     * @param applicationContext the application context
     * @return the password encoder
     * @throws IllegalArgumentException if the custom encoder class cannot be loaded, is not a {@link PasswordEncoder}
     *                                  or has no public no-argument constructor, or if a Groovy encoder is used in a
     *                                  native image
     */
    public static PasswordEncoder newPasswordEncoder(final PasswordEncoderProperties properties,
                                                     final ApplicationContext applicationContext) {
        val type = properties.getType();
        if (StringUtils.isBlank(type)) {
            LOGGER.trace("No password encoder type is defined, and so none shall be created");
            return NoOpPasswordEncoder.getInstance();
        }

        if (type.endsWith(".groovy")) {
            if (CasRuntimeHintsRegistrar.notInNativeImage()) {
                LOGGER.trace("Creating Groovy-based password encoder at [{}]", type);
                val resource = applicationContext.getResource(type);
                return new GroovyPasswordEncoder(resource, applicationContext);
            }
            throw new IllegalArgumentException("Groovy password encoder " + type + " cannot be used in a native image");
        }

        if (type.contains(".")) {
            try {
                LOGGER.debug("Configuration indicates use of a custom password encoder [{}]", type);
                val clazz = Class.forName(type).asSubclass(PasswordEncoder.class);
                return clazz.getDeclaredConstructor().newInstance();
            } catch (final Exception e) {
                throw new IllegalArgumentException("Unable to create the custom password encoder " + type
                    + "; it must be a password encoder on the classpath with a public no-argument constructor", e);
            }
        }

        val encoderType = PasswordEncoderProperties.PasswordEncoderTypes.valueOf(type);
        return switch (encoderType) {
            case DEFAULT -> {
                LOGGER.debug("Creating default password encoder with encoding alg [{}] and character encoding [{}]",
                    properties.getEncodingAlgorithm(), properties.getCharacterEncoding());
                yield new DefaultPasswordEncoder(properties.getEncodingAlgorithm(), properties.getCharacterEncoding());
            }
            case STANDARD -> {
                LOGGER.debug("Creating standard password encoder with the secret defined in the configuration");
                yield new StandardPasswordEncoder(properties.getSecret());
            }
            case ARGON2 -> new Argon2PasswordEncoder(properties.getStrength(), properties.getHashLength(),
                1, ARGON2_DEFAULT_MEMORY, ARGON2_DEFAULT_ITERATIONS);
            case BCRYPT -> {
                LOGGER.debug("Creating BCRYPT password encoder given the strength [{}] and secret in the configuration",
                    properties.getStrength());
                if (StringUtils.isBlank(properties.getSecret())) {
                    LOGGER.debug("Creating BCRYPT encoder without secret");
                    yield new BCryptPasswordEncoder(properties.getStrength());
                }
                LOGGER.debug("Creating BCRYPT encoder with secret");
                yield new BCryptPasswordEncoder(properties.getStrength(), RandomUtils.getNativeInstance());
            }
            case SCRYPT -> {
                LOGGER.debug("Creating SCRYPT encoder");
                yield new SCryptPasswordEncoder(DEFAULT_CPU_COST, DEFAULT_MEMORY_COST, DEFAULT_PARALLELISM,
                    DEFAULT_KEY_LENGTH, properties.getStrength());
            }
            case SSHA -> {
                LOGGER.warn("Creating SSHA encoder; digest based password encoding is not considered secure. "
                    + "This strategy is here to support legacy implementations and using it is considered insecure.");
                yield new LdapShaPasswordEncoder();
            }
            case PBKDF2 -> {
                val encodingAlgorithm = StringUtils.defaultIfBlank(properties.getEncodingAlgorithm(),
                    Pbkdf2PasswordEncoder.SecretKeyFactoryAlgorithm.PBKDF2WithHmacSHA256.name());
                yield new Pbkdf2PasswordEncoder(properties.getSecret(),
                    properties.getStrength(), properties.getIterations(),
                    Pbkdf2PasswordEncoder.SecretKeyFactoryAlgorithm.valueOf(encodingAlgorithm));
            }
            case GLIBC_CRYPT -> {
                val hasSecret = StringUtils.isNotBlank(properties.getSecret());
                val msg = String.format("Creating glibc CRYPT encoder with encoding alg [%s], strength [%s] and %ssecret",
                    properties.getEncodingAlgorithm(), properties.getStrength(),
                    BooleanUtils.toString(hasSecret, StringUtils.EMPTY, "without "));
                LOGGER.debug(msg);
                yield new GlibcCryptPasswordEncoder(properties.getEncodingAlgorithm(), properties.getStrength(), properties.getSecret());
            }
            default -> {
                LOGGER.trace("No password encoder shall be created given the requested encoder type [{}]", type);
                yield NoOpPasswordEncoder.getInstance();
            }
        };
    }
}
