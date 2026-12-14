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
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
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

    private static final int DIGEST_LENGTH = 32;

    private static final int SECRET_LENGTH = 64;

    private static final Duration SECRET_REFRESH = Duration.ofMinutes(1);

    private final CasReentrantLock lock = new CasReentrantLock();

    private final AtomicReference<KeyingSecret> secret = new AtomicReference<>();

    private final ObjectProvider<TicketRegistry> ticketRegistry;

    private final ObjectProvider<TicketFactory> ticketFactory;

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
     * The secret that keys the identifiers of counts. It is kept once in the ticket registry, created by the first node that
     * finds none, so that every node uses the same one, and read again once a minute, so that nodes that created one at the
     * same moment, or after the ticket was removed, come to use the same one again. When the ticket registry cannot be used,
     * the node keeps the secret it has, or makes one of its own, and its counts are then its own as well.
     *
     * @return the secret
     */
    private String secret() {
        val now = Instant.now(Clock.systemUTC());
        val current = secret.get();
        if (current != null && now.isBefore(current.readAt().plus(SECRET_REFRESH))) {
            return current.value();
        }
        return lock.execute(() -> {
            val latest = secret.get();
            if (latest != null && now.isBefore(latest.readAt().plus(SECRET_REFRESH))) {
                return latest.value();
            }
            val value = readOrCreateSecret().orElseGet(() -> latest != null ? latest.value() : RandomUtils.randomAlphanumeric(SECRET_LENGTH));
            secret.set(new KeyingSecret(value, now));
            return value;
        });
    }

    private Optional<String> readOrCreateSecret() {
        try {
            val registry = ticketRegistry.getObject();
            val stored = secretOf(registry.getTicket(SECRET_TICKET_ID));
            if (stored.isPresent()) {
                return stored;
            }
            val created = RandomUtils.randomAlphanumeric(SECRET_LENGTH);
            val factory = (TransientSessionTicketFactory) ticketFactory.getObject().get(TransientSessionTicket.class);
            val properties = new HashMap<String, Serializable>();
            properties.put(SECRET, created);
            properties.put(ExpirationPolicy.class.getName(), NeverExpiresExpirationPolicy.INSTANCE);
            registry.addTicket(factory.create(SECRET_TICKET_ID, properties));
            return secretOf(registry.getTicket(SECRET_TICKET_ID)).or(() -> Optional.of(created));
        } catch (final Throwable e) {
            LOGGER.debug("Unable to read the secret of shared counts from the ticket registry: [{}]", e.getMessage());
            return Optional.empty();
        }
    }

    private static Optional<String> secretOf(final @Nullable Ticket ticket) {
        if (ticket instanceof final TransientSessionTicket transientTicket && !transientTicket.isExpired()) {
            return Optional.ofNullable(transientTicket.getPropertyAsString(SECRET)).filter(StringUtils::isNotBlank);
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

    private record KeyingSecret(String value, Instant readAt) {
    }
}
