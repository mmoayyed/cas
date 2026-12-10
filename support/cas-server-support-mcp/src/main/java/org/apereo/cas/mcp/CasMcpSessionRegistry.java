package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.util.DigestUtils;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.val;
import org.jspecify.annotations.Nullable;

/**
 * This is {@link CasMcpSessionRegistry}, the MCP sessions this CAS node started, each bound to the user who started it,
 * and to the OAuth client when the user presented an access token. A session is remembered as long as an idle session
 * lasts, and no more sessions are remembered than twice the number of sessions allowed. Session identifiers never leave
 * the registry: a session is listed and ended by its reference, a digest of its identifier.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
public class CasMcpSessionRegistry {
    /**
     * The prefix of an MCP session reference.
     */
    public static final String REFERENCE_PREFIX = "mcp:";

    private static final int REFERENCE_LENGTH = 16;

    private final Cache<String, McpSession> sessions;

    private final Duration idleTimeout;

    public CasMcpSessionRegistry(final Duration idleTimeout, final long maxSessions) {
        this.idleTimeout = idleTimeout;
        val builder = Caffeine.newBuilder().maximumSize(Math.max(1L, maxSessions) * 2);
        this.sessions = (idleTimeout.isPositive() ? builder.expireAfterAccess(idleTimeout) : builder).build();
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
     * Remember a session that a user started.
     *
     * @param sessionId the session identifier
     * @param user      the user who started it
     * @param client    the OAuth client the user presented an access token of, if any
     */
    public void register(final String sessionId, final String user, final @Nullable String client) {
        val now = Instant.now(Clock.systemUTC());
        sessions.put(sessionId, new McpSession(referenceOf(sessionId), user, client, now, now, expiry(now)));
    }

    /**
     * Whether a session was started by a user, with the same OAuth client, on this node; when it was, the session is
     * marked as used now. A request of anyone else does not keep the session from ending.
     *
     * @param sessionId the session identifier
     * @param user      the user
     * @param client    the OAuth client the user presented an access token of, if any
     * @return true or false
     */
    public boolean use(final String sessionId, final String user, final @Nullable String client) {
        val session = sessions.policy().getIfPresentQuietly(sessionId);
        if (session == null || !session.isOwnedBy(user, client)) {
            return false;
        }
        val now = Instant.now(Clock.systemUTC());
        return sessions.asMap().computeIfPresent(sessionId, (_, current) -> current.usedAt(now, expiry(now))) != null;
    }

    /**
     * The sessions this node remembers, the most recently used first.
     *
     * @return the sessions
     */
    public List<McpSession> sessions() {
        sessions.cleanUp();
        return sessions.asMap().values().stream()
            .sorted(Comparator.comparing(McpSession::lastUsed).reversed())
            .toList();
    }

    /**
     * End a session: it is forgotten, so the next request that names it is answered as for a session that does not
     * exist, and its client starts a new one.
     *
     * @param reference the reference of the session
     * @return the ended session, if one has that reference
     */
    public Optional<McpSession> end(final String reference) {
        for (val entry : sessions.asMap().entrySet()) {
            if (entry.getValue().reference().equals(reference) && sessions.asMap().remove(entry.getKey(), entry.getValue())) {
                return Optional.of(entry.getValue());
            }
        }
        return Optional.empty();
    }

    /**
     * Forget a session that its client ended.
     *
     * @param sessionId the session identifier
     */
    public void forget(final String sessionId) {
        sessions.invalidate(sessionId);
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
