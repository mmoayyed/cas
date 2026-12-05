package org.apereo.cas.ticket.registry.key;

import module java.base;
import org.apereo.cas.ticket.Ticket;
import org.apereo.cas.ticket.TicketCatalog;
import org.apereo.cas.util.DigestUtils;
import org.apereo.cas.util.EncodingUtils;
import com.google.common.base.Splitter;
import lombok.Getter;
import lombok.SuperBuilder;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.springframework.util.Assert;

/**
 * This is {@link RedisKeyGenerator}.
 *
 * @author Misagh Moayyed
 * @since 7.0.0
 */
public interface RedisKeyGenerator {
    /**
     * The namespace for all CAS tickets.
     */
    String REDIS_NAMESPACE_TICKETS = "CAS_TICKET";
    /**
     * The namespace for all CAS principals.
     */
    String REDIS_NAMESPACE_PRINCIPALS = "CAS_PRINCIPAL";
    /**
     * The namespace for the per-principal index of the keys of every ticket issued to the principal, which also lists
     * the principal's single sign-on sessions; those are kept on their own as well, under the principals namespace.
     */
    String REDIS_NAMESPACE_PRINCIPAL_TICKETS = "CAS_PRINCIPAL_TICKETS";

    /**
     * Redis message topic key used to sync memory cache across nodes.
     */
    String REDIS_TICKET_REGISTRY_MESSAGE_TOPIC = "redisTicketRegistryMessageTopic";
    
    /**
     * Gets type.
     *
     * @return the type
     */
    String getPrefix();

    /**
     * For entry string.
     *
     * @param entry the entry
     * @return the string
     */
    String forId(String entry);

    /**
     * For entry string.
     *
     * @param type  the type
     * @param entry the entry
     * @return the string
     */
    String forPrefixAndId(String type, String entry);
    
    /**
     * Raw key string.
     *
     * @param type the type
     * @return the string
     */
    String rawKey(String type);

    /**
     * Gets namespace.
     *
     * @return the namespace
     */
    String getNamespace();

    /**
     * Gets ticket catalog.
     *
     * @return the ticket catalog
     */
    TicketCatalog getTicketCatalog();

    /**
     * Gets keyspace.
     *
     * @return the keyspace
     */
    String getKeyspace();

    /**
     * Is ticket key generator?.
     *
     * @return true or false
     */
    boolean isTicketKeyGenerator();

    /**
     * If no time out value is specified, expire the ticket immediately. The time to live is asked for this ticket,
     * so that policies that delegate by ticket, such as remember-me, answer with the policy that applies to it.
     *
     * @param ticket the ticket
     * @return timeout
     */
    static Long getTicketExpirationInSeconds(final Ticket ticket) {
        val ttl = ticket.getExpirationPolicy().getTimeToLive(ticket);
        if (ttl > Integer.MAX_VALUE) {
            return (long) Integer.MAX_VALUE;
        }
        return ttl <= 0 ? 1L : ttl;
    }

    /**
     * Digest a value as it is kept in Redis: the URL-safe Base64 of its SHA-256 digest, 43 characters whatever the length
     * of the value. Ticket ids are always kept this way, so that a ticket key, at most 61 bytes for the ticket prefixes
     * CAS defines, stays within the 64 bytes up to which Redis keeps the sorted sets that list the keys of a principal's
     * tickets and sessions in their compact encoding, and so that ticket ids do not appear in Redis.
     *
     * @param value the value
     * @return the digest
     */
    static String digest(final String value) {
        return EncodingUtils.encodeUrlSafeBase64(DigestUtils.rawDigestSha256(value));
    }

    /**
     * Key of the sorted set that indexes the keys of all tickets issued to a principal.
     * It lives in its own namespace so that no principal id can produce the key of a principal's sessions.
     *
     * @param principal the digested principal id
     * @return the redis key
     */
    static String forPrincipalTickets(final String principal) {
        return RedisCompositeKey.builder()
            .namespace(REDIS_NAMESPACE_PRINCIPAL_TICKETS)
            .id(principal)
            .build()
            .toString();
    }

    /**
     * Parse key into redis composite key.
     *
     * @param key the redis key pattern
     * @return the redis composite key
     */
    static RedisCompositeKey parse(final String key) {
        val patternBits = Splitter.on(':').splitToList(key);
        if (patternBits.size() == 2) {
            Assert.isTrue(patternBits.getFirst().equals(REDIS_NAMESPACE_PRINCIPALS), "Unknown principal key pattern %s".formatted(key));
            return RedisCompositeKey.builder()
                .namespace(patternBits.getFirst())
                .id(patternBits.getLast())
                .build();
        }
        if (patternBits.size() == 3) {
            Assert.isTrue(patternBits.getFirst().equals(REDIS_NAMESPACE_TICKETS), "Unknown ticket key pattern %s".formatted(key));
            return RedisCompositeKey.builder()
                .namespace(patternBits.getFirst())
                .prefix(patternBits.get(1))
                .id(patternBits.getLast())
                .build();
        }
        throw new IllegalArgumentException("Unable to parse pattern " + key);
    }

    /**
     * For all entries and types.
     *
     * @return the string
     */
    default String forEverything() {
        return forPrefixAndId("*", "*");
    }
    
    @SuperBuilder
    @Getter
    class RedisCompositeKey {
        private final String namespace;

        private final String prefix;

        private final String id;

        @Override
        public String toString() {
            var pattern = StringUtils.EMPTY;
            if (StringUtils.isNotBlank(namespace)) {
                pattern += namespace;
            }
            if (StringUtils.isNotBlank(prefix)) {
                pattern += ':' + prefix;
            }
            if (StringUtils.isNotBlank(id)) {
                pattern += ':' + id;
            }
            return pattern;
        }
    }
}
