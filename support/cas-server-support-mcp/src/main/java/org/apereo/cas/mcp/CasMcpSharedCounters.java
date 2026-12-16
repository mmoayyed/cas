package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.ticket.ExpirationPolicy;
import org.apereo.cas.ticket.Ticket;
import org.apereo.cas.ticket.TicketFactory;
import org.apereo.cas.ticket.TransientSessionTicket;
import org.apereo.cas.ticket.TransientSessionTicketFactory;
import org.apereo.cas.ticket.expiration.NeverExpiresExpirationPolicy;
import org.apereo.cas.ticket.expiration.TimeoutExpirationPolicy;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.util.DigestUtils;
import org.apereo.cas.util.RandomUtils;
import org.apereo.cas.util.concurrent.CasReentrantLock;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;

/**
 * This is {@link CasMcpSharedCounters}, counts that every CAS node sees, kept in the ticket registry: the recent failed
 * authentications of a client address at the MCP endpoint, and the recent calls of a caller to a tool. Each count is a
 * transient session ticket that holds the times of the recent events, no more of them than can matter, and that expires once
 * none of them can matter anymore. Its identifier is a digest of what is counted keyed with a secret that every node reads
 * from the ticket registry, so that nobody can tell the identifier of a count from what is counted, such as a client address,
 * and remove or replace that count through another feature that handles tickets by identifier. A ticket registry cannot add to a ticket
 * atomically, so two nodes that record an event for the same key at the same instant may keep only one of them, which is
 * why each node checks its own exact count as well. When the ticket registry cannot be used, a count is empty, and only the
 * count of each node applies.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
@RequiredArgsConstructor
public class CasMcpSharedCounters {
    /**
     * The kind of count of failed authentications, by client address.
     */
    public static final String FAILED_AUTHENTICATIONS = "mcpfailures";

    /**
     * The kind of count of tool calls, by caller and tool.
     */
    public static final String TOOL_CALLS = "mcpcalls";

    /**
     * The property of a count ticket that holds the times of its events, in milliseconds since the epoch, oldest first.
     */
    static final String EVENTS = "events";

    /**
     * The identifier of the ticket that holds the secret that keys the identifiers of counts.
     */
    static final String SECRET_TICKET_ID = TransientSessionTicket.PREFIX + "-mcpcounters";

    /**
     * The property of the secret ticket that holds the secret.
     */
    static final String SECRET = "secret";

    /**
     * The property of the secret ticket that holds when the secret was created, in milliseconds since the epoch, as text.
     */
    static final String CREATED = "created";

    private static final int DIGEST_LENGTH = 32;

    private static final int SECRET_LENGTH = 64;

    private static final Duration SECRET_REFRESH = Duration.ofMinutes(1);

    private final CasReentrantLock lock = new CasReentrantLock();

    private final AtomicReference<KeyingSecret> secret = new AtomicReference<>();

    private final ObjectProvider<TicketRegistry> ticketRegistry;

    private final ObjectProvider<TicketFactory> ticketFactory;

    @Setter
    private Clock clock = Clock.systemUTC();

    /**
     * The identifier of the ticket that holds a count: a digest of the key, keyed with the secret of the counts.
     *
     * @param kind what is counted
     * @param key  whose events are counted
     * @return the ticket identifier
     */
    public String ticketIdOf(final String kind, final String key) {
        return TransientSessionTicket.PREFIX + '-' + kind + '-' + DigestUtils.sha512Hmac(secret(), key).substring(0, DIGEST_LENGTH);
    }

    /**
     * The recent events of a key, as all nodes recorded them.
     *
     * @param kind what is counted
     * @param key  whose events are counted
     * @param keep how long an event counts
     * @return the times of the events that still count, oldest first
     */
    public List<Instant> recent(final String kind, final String key, final Duration keep) {
        val since = Instant.now(Clock.systemUTC()).minus(keep);
        return find(ticketIdOf(kind, key)).map(ticket -> eventsOf(ticket, since)).orElseGet(List::of);
    }

    /**
     * Record an event of a key for all nodes. Only the events that still count are kept, and no more of them than the cap,
     * the most recent ones; the count expires once its last event no longer counts.
     *
     * @param kind what is counted
     * @param key  whose events are counted
     * @param now  when the event happened
     * @param keep how long an event counts
     * @param cap  how many events may matter at most
     * @return the times of the events that count, this one included, oldest first
     */
    public List<Instant> record(final String kind, final String key, final Instant now, final Duration keep, final int cap) {
        val id = ticketIdOf(kind, key);
        val existing = find(id);
        val events = new ArrayList<>(existing.map(ticket -> eventsOf(ticket, now.minus(keep))).orElseGet(List::of));
        events.add(now);
        while (events.size() > Math.max(1, cap)) {
            events.removeFirst();
        }
        val stored = events.stream().map(Instant::toEpochMilli).collect(Collectors.toCollection(ArrayList::new));
        try {
            val registry = ticketRegistry.getObject();
            if (existing.isPresent()) {
                val ticket = existing.get();
                ticket.putProperty(EVENTS, stored);
                ticket.update();
                registry.updateTicket(ticket);
            } else {
                val factory = (TransientSessionTicketFactory) ticketFactory.getObject().get(TransientSessionTicket.class);
                val properties = new HashMap<String, Serializable>();
                properties.put(EVENTS, stored);
                properties.put(ExpirationPolicy.class.getName(), new TimeoutExpirationPolicy(Math.max(1L, keep.toSeconds())));
                registry.addTicket(factory.create(id, properties));
            }
        } catch (final Throwable e) {
            LOGGER.debug("Unable to record [{}] in the ticket registry: [{}]", kind, e.getMessage());
        }
        return events;
    }

    /**
     * The secret that keys the identifiers of counts. It is kept once in the ticket registry with when it was created, so that
     * every node uses the same one, and compared with the one there once a minute (see {@link #agreeOnSecret}).
     *
     * @return the secret
     */
    private String secret() {
        val now = Instant.now(clock);
        val current = secret.get();
        if (current != null && now.isBefore(current.readAt().plus(SECRET_REFRESH))) {
            return current.value();
        }
        return lock.execute(() -> {
            val latest = secret.get();
            if (latest != null && now.isBefore(latest.readAt().plus(SECRET_REFRESH))) {
                return latest.value();
            }
            val agreed = agreeOnSecret(latest, now);
            secret.set(agreed);
            return agreed.value();
        });
    }

    /**
     * The secret a node uses from now on. A node that holds none takes the one in the ticket registry, or creates one and
     * stores it when there is none there. A node that holds one never replaces it with a new one: when the ticket registry
     * holds none, as when the ticket was removed, the node stores the one it holds again, so the identifiers of counts, and
     * the counts, stay as they were. When the ticket registry holds another one, every node keeps the earlier created of the
     * two, ties going to the lesser secret, and the node that holds that one stores it again. Nodes therefore come to the same
     * secret even with a ticket registry that keeps a copy of every ticket on each node and applies the tickets other nodes
     * add as they arrive, such as one backed by a message queue, where two nodes that created a secret at the same moment
     * may each keep the other's. When the ticket registry cannot be used, the node keeps the secret it holds, or makes one of
     * its own, and its counts are then its own as well.
     *
     * @param held the secret the node holds, if any
     * @param now  the current time
     * @return the secret to use
     */
    private KeyingSecret agreeOnSecret(final @Nullable KeyingSecret held, final Instant now) {
        val own = held != null
            ? new KeyingSecret(held.value(), held.createdAt(), now)
            : new KeyingSecret(RandomUtils.randomAlphanumeric(SECRET_LENGTH), now, now);
        try {
            val registry = ticketRegistry.getObject();
            val ticket = registry.getTicket(SECRET_TICKET_ID);
            val stored = secretOf(ticket, now);
            if (stored.isPresent() && (held == null || stored.get().precedes(own))) {
                return stored.get();
            }
            val factory = (TransientSessionTicketFactory) ticketFactory.getObject().get(TransientSessionTicket.class);
            val properties = new HashMap<String, Serializable>();
            properties.put(SECRET, own.value());
            properties.put(CREATED, String.valueOf(own.createdAt().toEpochMilli()));
            properties.put(ExpirationPolicy.class.getName(), NeverExpiresExpirationPolicy.INSTANCE);
            val secretTicket = factory.create(SECRET_TICKET_ID, properties);
            if (ticket != null) {
                registry.updateTicket(secretTicket);
            } else {
                registry.addTicket(secretTicket);
            }
            return secretOf(registry.getTicket(SECRET_TICKET_ID), now).filter(found -> found.precedes(own)).orElse(own);
        } catch (final Throwable e) {
            LOGGER.debug("Unable to read or store the secret of shared counts in the ticket registry: [{}]", e.getMessage());
            return own;
        }
    }

    private static Optional<KeyingSecret> secretOf(final @Nullable Ticket ticket, final Instant readAt) {
        if (ticket instanceof final TransientSessionTicket transientTicket && !transientTicket.isExpired()) {
            val created = NumberUtils.toLong(Objects.toString(transientTicket.getProperties().get(CREATED), null), -1L);
            return Optional.ofNullable(transientTicket.getProperties().get(SECRET))
                .map(Object::toString)
                .filter(StringUtils::isNotBlank)
                .filter(_ -> created >= 0)
                .map(value -> new KeyingSecret(value, Instant.ofEpochMilli(created), readAt));
        }
        return Optional.empty();
    }

    private Optional<TransientSessionTicket> find(final String id) {
        try {
            return Optional.ofNullable(ticketRegistry.getObject().getTicket(id, TransientSessionTicket.class))
                .filter(ticket -> !ticket.isExpired());
        } catch (final Throwable e) {
            LOGGER.debug("Unable to read [{}] from the ticket registry: [{}]", id, e.getMessage());
            return Optional.empty();
        }
    }

    private static List<Instant> eventsOf(final TransientSessionTicket ticket, final Instant since) {
        val events = ticket.getProperties().get(EVENTS);
        if (!(events instanceof final Collection<?> values)) {
            return List.of();
        }
        return values.stream()
            .filter(Number.class::isInstance)
            .map(value -> Instant.ofEpochMilli(((Number) value).longValue()))
            .filter(event -> event.isAfter(since))
            .sorted()
            .toList();
    }

    private record KeyingSecret(String value, Instant createdAt, Instant readAt) {
        boolean precedes(final KeyingSecret other) {
            val order = createdAt.compareTo(other.createdAt());
            return order < 0 || (order == 0 && value.compareTo(other.value()) <= 0);
        }
    }
}
