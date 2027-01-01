package org.apereo.cas.authentication.principal;

import module java.base;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.EncodingUtils;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.util.gen.DefaultRandomStringGenerator;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.commons.lang3.builder.ToStringBuilder;
import org.jspecify.annotations.Nullable;

/**
 * Generates PersistentIds based on the Shibboleth algorithm.
 * The generated ids are based on a principal attribute is specified, or
 * the authenticated principal id.
 *
 * @author Scott Battaglia
 * @since 3.1
 */
@Slf4j
@Getter
@Setter
@NoArgsConstructor
@EqualsAndHashCode
@SuppressWarnings("NullAway.Init")
public class ShibbolethCompatiblePersistentIdGenerator implements PersistentIdGenerator {

    @Serial
    private static final long serialVersionUID = 6182838799563190289L;

    private static final byte CONST_SEPARATOR = '!';

    private static final int CONST_DEFAULT_SALT_COUNT = 16;

    private static final int CONST_SALT_ABBREV_LENGTH = 4;

    @JsonProperty
    private String salt;

    @JsonProperty
    private String attribute;

    public ShibbolethCompatiblePersistentIdGenerator(final String salt) {
        this.salt = salt;
    }

    protected static MessageDigest prepareMessageDigest(final String principal, @Nullable final String service) {
        return FunctionUtils.doUnchecked(() -> {
            val md = MessageDigest.getInstance("SHA");
            if (StringUtils.isNotBlank(service)) {
                md.update(service.getBytes(StandardCharsets.UTF_8));
                md.update(CONST_SEPARATOR);
            }
            md.update(principal.getBytes(StandardCharsets.UTF_8));
            md.update(CONST_SEPARATOR);
            return md;
        });
    }

    @Override
    public String generate(final String principal, @Nullable final String service) {
        if (StringUtils.isBlank(salt)) {
            this.salt = new DefaultRandomStringGenerator(CONST_DEFAULT_SALT_COUNT).getNewString();
        }
        LOGGER.debug("Using principal [{}] to generate anonymous identifier for service [{}]", principal, service);

        val md = prepareMessageDigest(principal, service);
        val result = digestAndEncodeWithSalt(md);
        LOGGER.debug("Generated persistent id for [{}] is [{}]", service, result);
        return result;
    }

    @Override
    public String generate(final Principal principal, @Nullable final String service) {
        val attributes = principal.getAttributes();
        LOGGER.debug("Found principal attributes [{}] to use when generating persistent identifiers", attributes);
        val principalId = determinePrincipalIdFromAttributes(principal.getId(), attributes);
        return generate(principalId, service);
    }

    /**
     * Determine principal id from attributes string. An attribute that is present without a value is an error:
     * the persistent id would otherwise change once the attribute has a value.
     *
     * @param defaultId  the default id
     * @param attributes the attributes
     * @return the string
     */
    public String determinePrincipalIdFromAttributes(final String defaultId, final Map<String, List<Object>> attributes) {
        if (StringUtils.isNotBlank(this.attribute) && attributes.containsKey(this.attribute)) {
            LOGGER.debug("Using attribute [{}] to establish principal id", this.attribute);
            return CollectionUtils.firstElement(attributes.get(this.attribute))
                .map(Object::toString)
                .orElseThrow(() -> new IllegalArgumentException("No value is found for attribute " + this.attribute));
        }
        LOGGER.debug("Using principal id [{}] to generate persistent identifier", defaultId);
        return defaultId;
    }

    @Override
    public String toString() {
        return new ToStringBuilder(this)
            .append("attribute", attribute)
            .append("salt", StringUtils.abbreviate(salt, CONST_SALT_ABBREV_LENGTH))
            .toString();
    }

    protected String digestAndEncodeWithSalt(final MessageDigest md) {
        val sanitizedSalt = Strings.CI.replace(salt, "\n", " ");
        val digested = md.digest(sanitizedSalt.getBytes(StandardCharsets.UTF_8));
        return EncodingUtils.encodeBase64(digested, false);
    }
}
