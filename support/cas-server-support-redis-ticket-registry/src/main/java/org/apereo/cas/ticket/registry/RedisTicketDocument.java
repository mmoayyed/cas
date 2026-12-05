package org.apereo.cas.ticket.registry;

import module java.base;
import lombok.Builder;
import lombok.Value;
import lombok.val;
import org.jspecify.annotations.Nullable;

/**
 * This is {@link RedisTicketDocument}, the hash that holds a ticket in Redis.
 * The body is the ticket itself: the deflated JSON of the ticket, or, when tickets are encrypted, the signed
 * ciphertext of the compressed ticket as the ticket registry cipher produces it, stored as bytes either way.
 * The type names the ticket class to read a JSON body as, and is absent for an encrypted body. The prefix, the
 * service and the attributes are only written when the search index is available, which is all they are for.
 *
 * @author Misagh Moayyed
 * @since 5.1.0
 */
@Value
@Builder
public class RedisTicketDocument implements Serializable {

    /**
     * Field name to hold the ticket body.
     */
    public static final String FIELD_NAME_BODY = "body";

    /**
     * Field name to hold the ticket type of a JSON body.
     */
    public static final String FIELD_NAME_TYPE = "type";

    /**
     * Field name to hold ticket prefix.
     */
    public static final String FIELD_NAME_PREFIX = "prefix";

    /**
     * Field name to hold the service/application URL, if any.
     */
    public static final String FIELD_NAME_SERVICE = "service";

    /**
     * Field name to hold, as tags of the form {@code name=value}, the attributes of a single sign-on session that delegated
     * single logout finds the session by.
     */
    public static final String FIELD_NAME_ATTRIBUTES = "attributes";

    /**
     * Every field a ticket hash may hold.
     */
    public static final List<String> FIELD_NAMES = List.of(FIELD_NAME_BODY, FIELD_NAME_TYPE,
        FIELD_NAME_PREFIX, FIELD_NAME_SERVICE, FIELD_NAME_ATTRIBUTES);

    @Serial
    private static final long serialVersionUID = -5043447728617071226L;

    byte[] body;

    @Nullable
    String type;

    @Nullable
    String prefix;

    @Nullable
    String service;

    @Nullable
    String attributes;

    /**
     * The fields of the hash to write, leaving out those without a value. The map is keyed by identity, since byte
     * arrays have no value equality; it is only ever iterated, to send the fields to Redis.
     *
     * @return the field names and values as bytes
     */
    public Map<byte[], byte[]> toHash() {
        val hash = new IdentityHashMap<byte[], byte[]>();
        hash.put(toBytes(FIELD_NAME_BODY), body);
        putIfPresent(hash, FIELD_NAME_TYPE, type);
        putIfPresent(hash, FIELD_NAME_PREFIX, prefix);
        putIfPresent(hash, FIELD_NAME_SERVICE, service);
        putIfPresent(hash, FIELD_NAME_ATTRIBUTES, attributes);
        return hash;
    }

    /**
     * The names of the optional fields this document has no value for, which a previous version of the ticket
     * may have left in the hash.
     *
     * @return the field names
     */
    public List<String> getAbsentFieldNames() {
        val absent = new ArrayList<String>();
        addIfAbsent(absent, FIELD_NAME_TYPE, type);
        addIfAbsent(absent, FIELD_NAME_PREFIX, prefix);
        addIfAbsent(absent, FIELD_NAME_SERVICE, service);
        addIfAbsent(absent, FIELD_NAME_ATTRIBUTES, attributes);
        return absent;
    }

    private static void addIfAbsent(final List<String> absent, final String name, final @Nullable String value) {
        if (value == null) {
            absent.add(name);
        }
    }

    private static void putIfPresent(final Map<byte[], byte[]> hash, final String name, final @Nullable String value) {
        if (value != null) {
            hash.put(toBytes(name), toBytes(value));
        }
    }

    private static byte[] toBytes(final String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
