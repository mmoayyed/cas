package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.ticket.ExpirationPolicy;
import org.apereo.cas.ticket.TicketFactory;
import org.apereo.cas.ticket.TransientSessionTicket;
import org.apereo.cas.ticket.TransientSessionTicketFactory;
import org.apereo.cas.ticket.expiration.TimeoutExpirationPolicy;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.util.DigestUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.springframework.beans.factory.ObjectProvider;

/**
 * This is {@link CasMcpSharedCounters}, counts that every CAS node sees, kept in the ticket registry: the recent failed
 * authentications of a client address at the MCP endpoint, and the recent calls of a caller to a tool. Each count is a
 * transient session ticket that holds the times of the recent events, no more of them than can matter, and that expires once
 * none of them can matter anymore; its identifier is a digest of what is counted. A ticket registry cannot add to a ticket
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

    private static final int DIGEST_LENGTH = 32;

    private final ObjectProvider<TicketRegistry> ticketRegistry;

    private final ObjectProvider<TicketFactory> ticketFactory;

    /**
     * The identifier of the ticket that holds a count.
     *
     * @param kind what is counted
     * @param key  whose events are counted
     * @return the ticket identifier
     */
    public static String ticketIdOf(final String kind, final String key) {
        return TransientSessionTicket.PREFIX + '-' + kind + '-' + DigestUtils.sha256(key).substring(0, DIGEST_LENGTH);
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
}
