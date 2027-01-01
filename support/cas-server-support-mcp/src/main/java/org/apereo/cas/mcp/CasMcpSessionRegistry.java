package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.configuration.support.Beans;
import org.apereo.cas.ticket.ExpirationPolicy;
import org.apereo.cas.ticket.TicketFactory;
import org.apereo.cas.ticket.TransientSessionTicket;
import org.apereo.cas.ticket.TransientSessionTicketFactory;
import org.apereo.cas.ticket.expiration.HardTimeoutExpirationPolicy;
import org.apereo.cas.ticket.expiration.NeverExpiresExpirationPolicy;
import org.apereo.cas.ticket.expiration.TimeoutExpirationPolicy;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.ticket.registry.TicketRegistryQueryCriteria;
import org.apereo.cas.util.DigestUtils;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.DisposableBean;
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
 * <p>
 * Each node also remembers the sessions it started, which its MCP transport holds and counts against the largest number of
 * sessions it keeps. Once such a session is no longer kept, because an administrator ended it on this node or another one,
 * or it was not used for longer than the idle timeout, the node hands it over to be closed in the transport too
 * ({@link #unboundSessions()}, {@link #release(String)}), so that it no longer takes the place of a new session; one the
 * transport could not close is handed over again by a later sweep ({@link #retain(String)}). When the node stops, the
 * sessions it started end with it, and their tickets are removed. Without an idle timeout, the ticket of a session whose
 * node stopped without that chance stays until an administrator ends it: no node can tell a node that stopped from one
 * that is alive but idle, since nodes keep no shared record of being alive and may share a host name.
 * <p>
 * The sessions of all nodes are listed from one query of the transient session tickets of the registry, which also hold
 * web sessions, delegated authentication requests and shared counts. So that a page that keeps asking for the list does not
 * read them all every time, a node reuses the list it read for a few seconds, unless it started, ended or forgot a session
 * since: sessions started or ended on other nodes may show up that much later.
 * <p>
 * Ending a session leaves a short-lived mark in the registry, so that a request of its client that was marking the
 * session as used at that moment, on any node, does not write the ended session back.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
public class CasMcpSessionRegistry implements DisposableBean {
    /**
     * The prefix of an MCP session reference.
     */
    public static final String REFERENCE_PREFIX = "mcp:";

    /**
     * The prefix of the identifier of the ticket that keeps an MCP session.
     */
    public static final String TICKET_ID_PREFIX = TransientSessionTicket.PREFIX + "-mcpsession-";

    /**
     * The prefix of the identifier of the ticket that marks an MCP session as ended for a short while.
     */
    public static final String ENDED_TICKET_ID_PREFIX = TransientSessionTicket.PREFIX + "-mcpended-";

    static final String SESSION = "session";

    static final String USER = "user";

    static final String CLIENT = "client";

    static final String TENANT = "tenant";

    static final String STARTED = "started";

    static final String LAST_USED = "lastUsed";

    private static final int REFERENCE_LENGTH = 16;

    private static final Duration LAST_USE_PRECISION = Duration.ofMinutes(1);

    private static final Duration ENDED_MARK_LIFETIME = LAST_USE_PRECISION.multipliedBy(2);

    private static final Duration LISTING_LIFETIME = Duration.ofSeconds(15);

    private final ObjectProvider<TicketRegistry> ticketRegistry;

    private final ObjectProvider<TicketFactory> ticketFactory;

    private final Duration idleTimeout;

    private final Cache<String, McpSession> unshared;

    private final Map<String, String> started = new ConcurrentHashMap<>();

    private final Set<String> ended = ConcurrentHashMap.newKeySet();

    private final AtomicLong nextSweep = new AtomicLong();

    private final AtomicLong listingGeneration = new AtomicLong();

    private final AtomicReference<SharedListing> sharedListing = new AtomicReference<>(new SharedListing(-1L, Instant.EPOCH, List.of()));

    @Setter
    private Clock clock = Clock.systemUTC();

    public CasMcpSessionRegistry(final ObjectProvider<TicketRegistry> ticketRegistry, final ObjectProvider<TicketFactory> ticketFactory,
                                 final Duration idleTimeout, final long maxSessions) {
        this.ticketRegistry = ticketRegistry;
        this.ticketFactory = ticketFactory;
        this.idleTimeout = idleTimeout;
        val builder = Caffeine.newBuilder().maximumSize(Math.max(1L, maxSessions) * 2);
        this.unshared = (idleTimeout.isPositive() ? builder.expireAfterAccess(idleTimeout) : builder).build();
    }

    /**
     * The idle timeout of MCP sessions that a setting names. Sessions that never end on their own, named by zero,
     * {@code NEVER}, {@code -1} or {@code INFINITE}, have no idle timeout, which is zero.
     *
     * @param value the setting
     * @return the idle timeout, or zero when sessions do not end on their own
     */
    public static Duration idleTimeoutOf(final String value) {
        return Beans.isInfinitelyDurable(value) ? Duration.ZERO : Beans.newDuration(value);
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
     * Remember a session that a user started, for all nodes. A ticket registry that keeps no tickets, such as the stateless
     * one, which hands back a ticket that stands in for the one it was given, cannot keep it: this node keeps it instead.
     *
     * @param sessionId the session identifier
     * @param user      the user who started it
     * @param client    the OAuth client the user presented an access token of, if any
     * @param tenant    the tenant the session was started in, if any
     */
    public void register(final String sessionId, final String user, final @Nullable String client, final @Nullable String tenant) {
        val now = Instant.now(clock);
        val reference = referenceOf(sessionId);
        try {
            val properties = new HashMap<String, Serializable>();
            properties.put(SESSION, DigestUtils.sha256(sessionId));
            properties.put(USER, user);
            Optional.ofNullable(client).ifPresent(value -> properties.put(CLIENT, value));
            Optional.ofNullable(tenant).ifPresent(value -> properties.put(TENANT, value));
            properties.put(STARTED, now.toEpochMilli());
            properties.put(LAST_USED, now.toEpochMilli());
            properties.put(ExpirationPolicy.class.getName(), idleTimeout.isPositive()
                ? new TimeoutExpirationPolicy(Math.max(1L, idleTimeout.toSeconds()))
                : NeverExpiresExpirationPolicy.INSTANCE);
            val factory = (TransientSessionTicketFactory) ticketFactory.getObject().get(TransientSessionTicket.class);
            val kept = ticketRegistry.getObject().addTicket(factory.create(ticketIdOf(reference), properties));
            if (kept != null && kept.isStateless()) {
                throw new IllegalStateException("The ticket registry keeps no tickets that could be read back by their identifier");
            }
        } catch (final Throwable e) {
            LOGGER.warn("MCP session [{}] cannot be kept in the ticket registry, so only this node knows it: [{}]", reference, e.getMessage());
            unshared.put(sessionId, new McpSession(reference, user, client, tenant, now, now, expiry(now)));
        }
        started.put(sessionId, reference);
        listingGeneration.incrementAndGet();
    }

    /**
     * Whether a session was started by a user, with the same OAuth client and in the same tenant; when it was, the session
     * is marked as used now. A request of anyone else, or in another tenant, does not keep the session from ending.
     *
     * @param sessionId the session identifier
     * @param user      the user
     * @param client    the OAuth client the user presented an access token of, if any
     * @param tenant    the tenant of the request, if any
     * @return true or false
     */
    public boolean use(final String sessionId, final String user, final @Nullable String client, final @Nullable String tenant) {
        val now = Instant.now(clock);
        val local = unshared.policy().getIfPresentQuietly(sessionId);
        if (local != null) {
            return local.isOwnedBy(user, client, tenant)
                && unshared.asMap().computeIfPresent(sessionId, (_, current) -> current.usedAt(now, expiry(now))) != null;
        }
        val found = find(ticketIdOf(referenceOf(sessionId)))
            .filter(ticket -> DigestUtils.sha256(sessionId).equals(ticket.getPropertyAsString(SESSION)));
        if (found.isEmpty() || !toSession(found.get()).isOwnedBy(user, client, tenant)) {
            return false;
        }
        markUsed(found.get(), now);
        return true;
    }

    /**
     * The sessions of all nodes, along with those only this node knows, the most recently used first. The sessions of all
     * nodes are found with one query of the transient session tickets of the registry, read and decoded, since registries
     * that encrypt tickets, and Redis in any case, keep only digests of ticket identifiers, so an MCP session cannot be
     * told apart from other transient session tickets before it is read. The sessions found are reused for a few seconds,
     * never longer than the precision of when a session was last used, until this node starts, ends or forgets a session;
     * a query the registry fails is not reused.
     *
     * @return the sessions
     */
    public List<McpSession> sessions() {
        unshared.cleanUp();
        return Stream.concat(sharedSessions().stream(), unshared.asMap().values().stream())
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
        started.forEach((sessionId, startedReference) -> {
            if (startedReference.equals(reference)) {
                ended.add(sessionId);
            }
        });
        for (val entry : unshared.asMap().entrySet()) {
            if (entry.getValue().reference().equals(reference) && unshared.asMap().remove(entry.getKey(), entry.getValue())) {
                return Optional.of(entry.getValue());
            }
        }
        val found = find(ticketIdOf(reference));
        found.ifPresent(ticket -> {
            markEnded(reference);
            delete(ticket.getId());
        });
        listingGeneration.incrementAndGet();
        return found.map(this::toSession);
    }

    /**
     * Forget a session that its client ended.
     *
     * @param sessionId the session identifier
     */
    public void forget(final String sessionId) {
        started.remove(sessionId);
        ended.remove(sessionId);
        unshared.invalidate(sessionId);
        val reference = referenceOf(sessionId);
        markEnded(reference);
        delete(ticketIdOf(reference));
        listingGeneration.incrementAndGet();
    }

    /**
     * The sessions this node started that are no longer kept, for this node to close in its transport: those ended on this
     * node, and, at most once a minute (or twice per idle timeout when that is shorter), those that are no longer kept
     * because they were ended on another node or not used for longer than the idle timeout. The sweep reads the ticket of
     * each session this node started by its identifier, and never lists the transient session tickets of the registry, which
     * hold much more than MCP sessions; it stops at the first ticket the registry cannot read. Once handed over, a session
     * is no longer remembered as started here.
     *
     * @return the identifiers of the sessions to close
     */
    public Set<String> unboundSessions() {
        val unbound = new LinkedHashSet<String>();
        for (val sessionId : List.copyOf(ended)) {
            if (ended.remove(sessionId)) {
                started.remove(sessionId);
                unbound.add(sessionId);
            }
        }
        val now = Instant.now(clock).toEpochMilli();
        val due = nextSweep.get();
        if (!started.isEmpty() && now >= due && nextSweep.compareAndSet(due, now + lastUsePrecision().toMillis())) {
            for (val sessionId : List.copyOf(started.keySet())) {
                if (unshared.policy().getIfPresentQuietly(sessionId) != null) {
                    continue;
                }
                val kept = isKept(sessionId);
                if (kept.isEmpty()) {
                    break;
                }
                if (!kept.orElseThrow() && started.remove(sessionId) != null) {
                    ended.remove(sessionId);
                    unbound.add(sessionId);
                }
            }
        }
        return unbound;
    }

    /**
     * Remember again a session this node started whose transport could not close it when it was handed over, so that a
     * later sweep hands it over once more.
     *
     * @param sessionId the session identifier
     */
    public void retain(final String sessionId) {
        started.putIfAbsent(sessionId, referenceOf(sessionId));
    }

    /**
     * Remove the tickets of the sessions this node started, which end when the node stops.
     */
    @Override
    public void destroy() {
        started.keySet().forEach(sessionId -> delete(ticketIdOf(referenceOf(sessionId))));
        started.clear();
        ended.clear();
    }

    /**
     * Hand over a session this node started that is no longer kept, for this node to close in its transport.
     *
     * @param sessionId the session identifier
     * @return true when this node started the session and it is no longer kept; it is then no longer remembered as started here
     */
    public boolean release(final String sessionId) {
        if (started.containsKey(sessionId) && isUnbound(sessionId)) {
            ended.remove(sessionId);
            return started.remove(sessionId) != null;
        }
        return false;
    }

    private boolean isUnbound(final String sessionId) {
        return unshared.policy().getIfPresentQuietly(sessionId) == null && !isKept(sessionId).orElse(Boolean.TRUE);
    }

    private Optional<Boolean> isKept(final String sessionId) {
        try {
            val ticket = ticketRegistry.getObject().getTicket(ticketIdOf(referenceOf(sessionId)));
            return Optional.of(ticket instanceof final TransientSessionTicket session && !session.isExpired()
                && DigestUtils.sha256(sessionId).equals(session.getPropertyAsString(SESSION)));
        } catch (final Throwable e) {
            LOGGER.debug("Unable to tell whether MCP session [{}] is still kept: [{}]", referenceOf(sessionId), e.getMessage());
            return Optional.empty();
        }
    }

    private Duration lastUsePrecision() {
        return idleTimeout.isPositive() && idleTimeout.dividedBy(2).compareTo(LAST_USE_PRECISION) < 0
            ? idleTimeout.dividedBy(2)
            : LAST_USE_PRECISION;
    }

    /**
     * Mark a session as used, at most once per {@link #lastUsePrecision()}. Ticket registries write an updated ticket whether
     * or not it is still there, so the ticket is read again right before it is written, and once it is written, it is
     * removed again when the session was ended meanwhile, on any node: ending a session marks it as ended before removing
     * its ticket, so either this write comes before that removal, or the mark is found after it.
     *
     * @param ticket the ticket of the session, as the request read it
     * @param now    the time of the request
     */
    private void markUsed(final TransientSessionTicket ticket, final Instant now) {
        val precision = lastUsePrecision();
        val session = toSession(ticket);
        if (Duration.between(session.lastUsed(), now).compareTo(precision) >= 0) {
            val digest = ticket.getPropertyAsString(SESSION);
            val current = find(ticket.getId()).filter(found -> Objects.equals(digest, found.getPropertyAsString(SESSION)));
            if (current.isEmpty()) {
                LOGGER.debug("MCP session [{}] ended while it was used", session.reference());
                return;
            }
            try {
                val used = current.orElseThrow();
                used.putProperty(LAST_USED, now.toEpochMilli());
                used.update();
                ticketRegistry.getObject().updateTicket(used);
                if (find(endedTicketIdOf(session.reference())).isPresent()) {
                    LOGGER.debug("MCP session [{}] was ended while it was marked as used", session.reference());
                    delete(used.getId());
                }
            } catch (final Throwable e) {
                LOGGER.debug("Unable to mark MCP session [{}] as used: [{}]", ticket.getId(), e.getMessage());
            }
        }
    }

    private void markEnded(final String reference) {
        try {
            val properties = new HashMap<String, Serializable>();
            properties.put(ExpirationPolicy.class.getName(), new HardTimeoutExpirationPolicy(ENDED_MARK_LIFETIME.toSeconds()));
            val factory = (TransientSessionTicketFactory) ticketFactory.getObject().get(TransientSessionTicket.class);
            ticketRegistry.getObject().addTicket(factory.create(endedTicketIdOf(reference), properties));
        } catch (final Throwable e) {
            LOGGER.warn("Unable to mark MCP session [{}] as ended in the ticket registry; a request that uses the session while "
                + "it is removed may keep it: [{}]", reference, e.getMessage());
        }
    }

    private static String endedTicketIdOf(final String reference) {
        return ENDED_TICKET_ID_PREFIX + Strings.CS.removeStart(reference, REFERENCE_PREFIX);
    }

    private Optional<TransientSessionTicket> find(final String ticketId) {
        try {
            return Optional.ofNullable(ticketRegistry.getObject().getTicket(ticketId, TransientSessionTicket.class))
                .filter(Predicate.not(TransientSessionTicket::isExpired));
        } catch (final Throwable e) {
            LOGGER.debug("Unable to read MCP session [{}] from the ticket registry: [{}]", ticketId, e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * The sessions kept in the ticket registry, read at most once per listing lifetime. A kept session whose idle time has
     * run out since is read again by its id, since it may have been used meanwhile, on this node or another, and is left
     * out only when it has indeed expired.
     *
     * @return the sessions
     */
    private List<McpSession> sharedSessions() {
        val now = Instant.now(clock);
        val generation = listingGeneration.get();
        val listing = sharedListing.get();
        if (listing.generation() == generation && now.isBefore(listing.until())) {
            return listing.sessions()
                .stream()
                .map(session -> isLive(session, now) ? Optional.of(session) : find(ticketIdOf(session.reference()))
                    .map(this::toSession)
                    .filter(found -> isLive(found, now)))
                .flatMap(Optional::stream)
                .toList();
        }
        val sessions = readSharedSessions();
        val lifetime = LISTING_LIFETIME.compareTo(lastUsePrecision()) < 0 ? LISTING_LIFETIME : lastUsePrecision();
        sessions.ifPresent(found -> sharedListing.set(new SharedListing(generation, now.plus(lifetime), found)));
        return sessions.orElseGet(List::of);
    }

    private static boolean isLive(final McpSession session, final Instant now) {
        return session.expires() == null || now.isBefore(session.expires());
    }

    private Optional<List<McpSession>> readSharedSessions() {
        try {
            val criteria = TicketRegistryQueryCriteria.builder().type(TransientSessionTicket.PREFIX).decode(true).build();
            return Optional.of(ticketRegistry.getObject().query(criteria).stream()
                .filter(TransientSessionTicket.class::isInstance)
                .map(TransientSessionTicket.class::cast)
                .filter(ticket -> Strings.CS.startsWith(ticket.getId(), TICKET_ID_PREFIX) && !ticket.isExpired())
                .map(this::toSession)
                .toList());
        } catch (final Throwable e) {
            LOGGER.debug("Unable to list MCP sessions from the ticket registry: [{}]", e.getMessage());
            return Optional.empty();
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
            ticket.getPropertyAsString(TENANT), instantOf(ticket, STARTED), lastUsed, expiry(lastUsed));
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
     * @param tenant    the tenant it was started in, if any
     * @param started   when it started
     * @param lastUsed  when it was last used
     * @param expires   when it ends unless used again, or nothing when sessions do not end on their own
     */
    public record McpSession(String reference, String user, @Nullable String client, @Nullable String tenant, Instant started,
                             Instant lastUsed, @Nullable Instant expires) {
        boolean isOwnedBy(final String user, final @Nullable String client, final @Nullable String tenant) {
            return this.user.equals(user) && Objects.equals(this.client, client)
                && Strings.CI.equals(StringUtils.trimToNull(this.tenant), StringUtils.trimToNull(tenant));
        }

        McpSession usedAt(final Instant now, final @Nullable Instant expires) {
            return new McpSession(reference, user, client, tenant, started, now, expires);
        }
    }

    private record SharedListing(long generation, Instant until, List<McpSession> sessions) {
    }
}
