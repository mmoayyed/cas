package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.ticket.ExpirationPolicy;
import org.apereo.cas.ticket.TicketFactory;
import org.apereo.cas.ticket.TransientSessionTicket;
import org.apereo.cas.ticket.TransientSessionTicketFactory;
import org.apereo.cas.ticket.expiration.NeverExpiresExpirationPolicy;
import org.apereo.cas.ticket.expiration.TimeoutExpirationPolicy;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.ticket.registry.TicketRegistryQueryCriteria;
import org.apereo.cas.util.DigestUtils;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;

/**
 * This is {@link CasMcpSessionRegistry}, the MCP sessions of all CAS nodes, each bound to the user who started it, and to
 * the OAuth client when the user presented an access token. A session is kept in the ticket registry as a transient session
 * ticket that expires as an idle session does, so every node can tell who a session belongs to, list it and end it; the
 * requests of a session still have to reach the node that started it, which holds the session itself. When it is used, a
 * session is marked as used at most once a minute, or twice per idle timeout when that is shorter, so a session may be
 * forgotten that much earlier than the node ends it. Session identifiers never leave the registry: a session is listed and
 * ended by its reference, a digest of its identifier, and its ticket is named after that reference. When the ticket registry
 * refuses a session, this node keeps it in its own memory instead, where only this node sees it.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
public class CasMcpSessionRegistry {
    /**
     * The prefix of an MCP session reference.
     */
    public static final String REFERENCE_PREFIX = "mcp:";

    /**
     * The prefix of the identifier of the ticket that keeps an MCP session.
     */
    public static final String TICKET_ID_PREFIX = TransientSessionTicket.PREFIX + "-mcpsession-";

    static final String SESSION = "session";

    static final String USER = "user";

    static final String CLIENT = "client";

    static final String STARTED = "started";

    static final String LAST_USED = "lastUsed";

    private static final int REFERENCE_LENGTH = 16;

    private static final Duration LAST_USE_PRECISION = Duration.ofMinutes(1);

    private final ObjectProvider<TicketRegistry> ticketRegistry;

    private final ObjectProvider<TicketFactory> ticketFactory;

    private final Duration idleTimeout;

    private final Cache<String, McpSession> unshared;

    public CasMcpSessionRegistry(final ObjectProvider<TicketRegistry> ticketRegistry, final ObjectProvider<TicketFactory> ticketFactory,
                                 final Duration idleTimeout, final long maxSessions) {
        this.ticketRegistry = ticketRegistry;
        this.ticketFactory = ticketFactory;
        this.idleTimeout = idleTimeout;
        val builder = Caffeine.newBuilder().maximumSize(Math.max(1L, maxSessions) * 2);
        this.unshared = (idleTimeout.isPositive() ? builder.expireAfterAccess(idleTimeout) : builder).build();
    }

    /**
     * The reference of an MCP session, which names the session without granting the use of it.
     *
     * @param sessionId the session identifier
     * @return the reference
     */
    public static String referenceOf(final String sessionId) {
        return REFERENCE_PREFIX + DigestUtils.sha256(sessionId).substring(0, REFERENCE_LENGTH);
    }

    /**
     * The identifier of the ticket that keeps the session with a reference.
     *
     * @param reference the reference of the session
     * @return the ticket identifier
     */
    public static String ticketIdOf(final String reference) {
        return TICKET_ID_PREFIX + Strings.CS.removeStart(reference, REFERENCE_PREFIX);
    }

    /**
     * Remember a session that a user started, for all nodes.
     *
     * @param sessionId the session identifier
     * @param user      the user who started it
     * @param client    the OAuth client the user presented an access token of, if any
     */
    public void register(final String sessionId, final String user, final @Nullable String client) {
        val now = Instant.now(Clock.systemUTC());
        val reference = referenceOf(sessionId);
        try {
            val properties = new HashMap<String, Serializable>();
            properties.put(SESSION, DigestUtils.sha256(sessionId));
            properties.put(USER, user);
            Optional.ofNullable(client).ifPresent(value -> properties.put(CLIENT, value));
            properties.put(STARTED, now.toEpochMilli());
            properties.put(LAST_USED, now.toEpochMilli());
            properties.put(ExpirationPolicy.class.getName(), idleTimeout.isPositive()
                ? new TimeoutExpirationPolicy(Math.max(1L, idleTimeout.toSeconds()))
                : NeverExpiresExpirationPolicy.INSTANCE);
            val factory = (TransientSessionTicketFactory) ticketFactory.getObject().get(TransientSessionTicket.class);
            ticketRegistry.getObject().addTicket(factory.create(ticketIdOf(reference), properties));
        } catch (final Throwable e) {
            LOGGER.warn("MCP session [{}] cannot be kept in the ticket registry, so only this node knows it: [{}]", reference, e.getMessage());
            unshared.put(sessionId, new McpSession(reference, user, client, now, now, expiry(now)));
        }
    }

    /**
     * Whether a session was started by a user, with the same OAuth client; when it was, the session is marked as used now.
     * A request of anyone else does not keep the session from ending.
     *
     * @param sessionId the session identifier
     * @param user      the user
     * @param client    the OAuth client the user presented an access token of, if any
     * @return true or false
     */
    public boolean use(final String sessionId, final String user, final @Nullable String client) {
        val now = Instant.now(Clock.systemUTC());
        val local = unshared.policy().getIfPresentQuietly(sessionId);
        if (local != null) {
            return local.isOwnedBy(user, client)
                && unshared.asMap().computeIfPresent(sessionId, (_, current) -> current.usedAt(now, expiry(now))) != null;
        }
        val found = find(ticketIdOf(referenceOf(sessionId)))
            .filter(ticket -> DigestUtils.sha256(sessionId).equals(ticket.getPropertyAsString(SESSION)));
        if (found.isEmpty() || !toSession(found.get()).isOwnedBy(user, client)) {
            return false;
        }
        markUsed(found.get(), now);
        return true;
    }

    /**
     * The sessions of all nodes, along with those only this node knows, the most recently used first.
     *
     * @return the sessions
     */
    public List<McpSession> sessions() {
        unshared.cleanUp();
        val shared = sharedTickets().map(this::toSession);
        return Stream.concat(shared, unshared.asMap().values().stream())
            .sorted(Comparator.comparing(McpSession::lastUsed).reversed())
            .toList();
    }

    /**
     * End a session: it is forgotten, so the next request that names it is answered, on any node, as for a session that
     * does not exist, and its client starts a new one.
     *
     * @param reference the reference of the session
     * @return the ended session, if one has that reference
     */
    public Optional<McpSession> end(final String reference) {
        for (val entry : unshared.asMap().entrySet()) {
            if (entry.getValue().reference().equals(reference) && unshared.asMap().remove(entry.getKey(), entry.getValue())) {
                return Optional.of(entry.getValue());
            }
        }
        val found = find(ticketIdOf(reference));
        found.ifPresent(ticket -> delete(ticket.getId()));
        return found.map(this::toSession);
    }

    /**
     * Forget a session that its client ended.
     *
     * @param sessionId the session identifier
     */
    public void forget(final String sessionId) {
        unshared.invalidate(sessionId);
        delete(ticketIdOf(referenceOf(sessionId)));
    }

    private void markUsed(final TransientSessionTicket ticket, final Instant now) {
        val precision = idleTimeout.isPositive() && idleTimeout.dividedBy(2).compareTo(LAST_USE_PRECISION) < 0
            ? idleTimeout.dividedBy(2)
            : LAST_USE_PRECISION;
        val lastUsed = toSession(ticket).lastUsed();
        if (Duration.between(lastUsed, now).compareTo(precision) >= 0) {
            try {
                ticket.putProperty(LAST_USED, now.toEpochMilli());
                ticket.update();
                ticketRegistry.getObject().updateTicket(ticket);
            } catch (final Throwable e) {
                LOGGER.debug("Unable to mark MCP session [{}] as used: [{}]", ticket.getId(), e.getMessage());
            }
        }
    }

    private Optional<TransientSessionTicket> find(final String ticketId) {
        try {
            return Optional.ofNullable(ticketRegistry.getObject().getTicket(ticketId, TransientSessionTicket.class))
                .filter(ticket -> !ticket.isExpired());
        } catch (final Throwable e) {
            LOGGER.debug("Unable to read MCP session [{}] from the ticket registry: [{}]", ticketId, e.getMessage());
            return Optional.empty();
        }
    }

    private Stream<TransientSessionTicket> sharedTickets() {
        try {
            val criteria = TicketRegistryQueryCriteria.builder().type(TransientSessionTicket.PREFIX).decode(true).build();
            return ticketRegistry.getObject().query(criteria).stream()
                .filter(TransientSessionTicket.class::isInstance)
                .map(TransientSessionTicket.class::cast)
                .filter(ticket -> Strings.CS.startsWith(ticket.getId(), TICKET_ID_PREFIX) && !ticket.isExpired());
        } catch (final Throwable e) {
            LOGGER.debug("Unable to list MCP sessions from the ticket registry: [{}]", e.getMessage());
            return Stream.empty();
        }
    }

    private void delete(final String ticketId) {
        try {
            ticketRegistry.getObject().deleteTicket(ticketId);
        } catch (final Throwable e) {
            LOGGER.debug("Unable to remove MCP session [{}] from the ticket registry: [{}]", ticketId, e.getMessage());
        }
    }

    private McpSession toSession(final TransientSessionTicket ticket) {
        val lastUsed = instantOf(ticket, LAST_USED);
        return new McpSession(REFERENCE_PREFIX + Strings.CS.removeStart(ticket.getId(), TICKET_ID_PREFIX),
            StringUtils.defaultString(ticket.getPropertyAsString(USER)), ticket.getPropertyAsString(CLIENT),
            instantOf(ticket, STARTED), lastUsed, expiry(lastUsed));
    }

    private static Instant instantOf(final TransientSessionTicket ticket, final String name) {
        return ticket.getProperties().get(name) instanceof final Number millis
            ? Instant.ofEpochMilli(millis.longValue())
            : Instant.EPOCH;
    }

    private @Nullable Instant expiry(final Instant lastUsed) {
        return idleTimeout.isPositive() ? lastUsed.plus(idleTimeout) : null;
    }

    /**
     * An MCP session, as administrators see it.
     *
     * @param reference the reference of the session
     * @param user      the user who started it
     * @param client    the OAuth client the user presented an access token of, if any
     * @param started   when it started
     * @param lastUsed  when it was last used
     * @param expires   when it ends unless used again, or nothing when sessions do not end on their own
     */
    public record McpSession(String reference, String user, @Nullable String client, Instant started, Instant lastUsed,
                             @Nullable Instant expires) {
        boolean isOwnedBy(final String user, final @Nullable String client) {
            return this.user.equals(user) && Objects.equals(this.client, client);
        }

        McpSession usedAt(final Instant now, final @Nullable Instant expires) {
            return new McpSession(reference, user, client, started, now, expires);
        }
    }
}
