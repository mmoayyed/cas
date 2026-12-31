package org.apereo.cas.session;

import module java.base;
import org.apereo.cas.ticket.InvalidTicketException;
import org.apereo.cas.ticket.Ticket;
import org.apereo.cas.ticket.TicketFactory;
import org.apereo.cas.ticket.TransientSessionTicket;
import org.apereo.cas.ticket.TransientSessionTicketFactory;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.ticket.registry.TicketRegistryQueryCriteria;
import org.apereo.cas.util.EncodingUtils;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.util.serialization.SerializationUtils;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.session.DelegatingIndexResolver;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.IndexResolver;
import org.springframework.session.MapSession;
import org.springframework.session.PrincipalNameIndexResolver;
import org.springframework.session.Session;
import org.springframework.session.SessionIdGenerator;
import org.springframework.session.UuidSessionIdGenerator;
import org.springframework.transaction.annotation.Transactional;

/**
 * This is {@link TicketRegistrySessionRepository}.
 * Sessions are kept as transient tickets whose properties are all text: times as ISO-8601 instants and
 * all session attributes serialized together as text under a single property, so ticket registries that only keep text
 * properties, such as the stateless ticket registry, keep them intact. A session always has the same set of properties,
 * so saving a session only replaces their values and never adds or removes properties of a ticket that a registry, such as
 * the default in-memory registry, may be handing out to concurrent requests at the same time.
 * After a session is saved, its id becomes the id of the ticket as stored by the registry,
 * so the session cookie carries an id the registry can find. Every session ticket carries a marker property, and only
 * tickets that carry it are found, listed or deleted as sessions: the session cookie is not signed, so the id it names may be
 * that of any other transient session ticket, which must neither be read as the caller's session nor deleted when the
 * session is invalidated.
 * Saving a session writes only the attributes its request set or removed, merged into those already stored, and a session
 * whose attributes did not change is not written at all, so requests that load the same session at the same time, such as
 * a page and its resources, keep what the others stored (see {@link TicketRegistrySession}).
 *
 * @author Misagh Moayyed
 * @since 7.3.0
 */
@Slf4j
@Transactional(transactionManager = TicketRegistry.TICKET_TRANSACTION_MANAGER)
@RequiredArgsConstructor
public class TicketRegistrySessionRepository implements FindByIndexNameSessionRepository<TicketRegistrySession> {
    private static final String ATTRIBUTES_PROPERTY = "attributes";

    private static final String SESSION_PROPERTY = "httpSession";

    private final IndexResolver<Session> indexResolver = new DelegatingIndexResolver<>(new PrincipalNameIndexResolver<>());

    private final ObjectProvider<TicketRegistry> ticketRegistry;

    private final ObjectProvider<TicketFactory> ticketFactory;

    @Setter
    private SessionIdGenerator sessionIdGenerator = UuidSessionIdGenerator.getInstance();

    @Setter
    private Duration defaultMaxInactiveInterval = Duration.ofSeconds(MapSession.DEFAULT_MAX_INACTIVE_INTERVAL_SECONDS);

    @Override
    public TicketRegistrySession createSession() {
        val session = new MapSession(sessionIdGenerator);
        session.setMaxInactiveInterval(defaultMaxInactiveInterval);
        return new TicketRegistrySession(session, false);
    }

    /**
     * Save the session. A session whose id changed is stored whole under its new id. A stored session is written only
     * when its request set or removed attributes, and then only those are merged into the attributes stored for it.
     *
     * @param session the session
     */
    @Override
    public void save(final TicketRegistrySession session) {
        FunctionUtils.doUnchecked(_ -> {
            val idChanged = !session.getId().equals(session.getOriginalId());
            if (idChanged) {
                deleteById(session.getOriginalId());
            }
            if (session.isStored() && !idChanged && session.getChangedAttributeNames().isEmpty()) {
                LOGGER.trace("Session [{}] has no changed attributes to save", session.getId());
                return;
            }
            val ticketId = TransientSessionTicketFactory.normalizeTicketId(session.getId());
            val storedTicket = storeSession(session, ticketId);
            if (!storedTicket.getId().equals(ticketId)) {
                LOGGER.trace("Session [{}] is stored as [{}]", ticketId, storedTicket.getId());
                session.setId(storedTicket.getId());
            }
            session.markStored();
        });
    }

    private Ticket storeSession(final TicketRegistrySession session, final String ticketId) throws Exception {
        try {
            val currentTicket = ticketRegistry.getObject().getTicket(ticketId, TransientSessionTicket.class);
            val attributes = readAttributes(currentTicket);
            session.getChangedAttributeNames().forEach(name -> Optional.ofNullable(session.<Serializable>getAttribute(name))
                .ifPresentOrElse(value -> attributes.put(name, value), () -> attributes.remove(name)));
            currentTicket.getProperties().putAll(convertSessionAttributes(session, attributes));
            LOGGER.trace("Updating session [{}] with attributes [{}]", currentTicket.getId(), session.getChangedAttributeNames());
            return Objects.requireNonNull(ticketRegistry.getObject().updateTicket(currentTicket), () -> "Unable to update session " + ticketId);
        } catch (final InvalidTicketException e) {
            val factory = (TransientSessionTicketFactory) ticketFactory.getObject().get(TransientSessionTicket.class);
            val attributes = new LinkedHashMap<String, Serializable>();
            session.getAttributeNames().forEach(name -> Optional.ofNullable(session.<Serializable>getAttribute(name))
                .ifPresent(value -> attributes.put(name, value)));
            val ticket = factory.create(ticketId, convertSessionAttributes(session, attributes));
            LOGGER.trace("Saving session [{}] with properties [{}]", ticket.getId(), ticket);
            return Objects.requireNonNull(ticketRegistry.getObject().addTicket(ticket), () -> "Unable to store session " + ticketId);
        }
    }

    @Override
    public @Nullable TicketRegistrySession findById(final String id) {
        return findSessionTicket(id).map(TicketRegistrySessionRepository::convertTicketToSession).orElse(null);
    }

    private Optional<TransientSessionTicket> findSessionTicket(final String id) {
        try {
            val ticketId = TransientSessionTicketFactory.normalizeTicketId(id);
            LOGGER.trace("Finding session by id [{}]", ticketId);
            val ticket = ticketRegistry.getObject().getTicket(ticketId, TransientSessionTicket.class);
            if (isSessionTicket(ticket)) {
                return Optional.of(ticket);
            }
            LOGGER.debug("Ticket [{}] is not a session ticket", ticketId);
        } catch (final InvalidTicketException e) {
            LOGGER.trace("Session with id [{}] not found", id, e);
        }
        return Optional.empty();
    }

    private static boolean isSessionTicket(@Nullable final TransientSessionTicket ticket) {
        return ticket != null && Boolean.parseBoolean(Objects.toString(ticket.getProperties().get(SESSION_PROPERTY), null));
    }

    private static @NonNull TicketRegistrySession convertTicketToSession(final TransientSessionTicket ticket) {
        val newSession = new MapSession(ticket.getId());
        newSession.setCreationTime(toInstant(ticket.getProperties().get("creationTime")));
        newSession.setLastAccessedTime(toInstant(ticket.getProperties().get("lastAccessedTime")));
        readAttributes(ticket).forEach(newSession::setAttribute);
        LOGGER.trace("Found session [{}] with attributes [{}]", newSession.getId(), newSession.getAttributeNames());
        return new TicketRegistrySession(newSession, true);
    }

    private static Map<String, Serializable> readAttributes(final TransientSessionTicket ticket) {
        val attributes = new LinkedHashMap<String, Serializable>();
        val encoded = ticket.getProperties().get(ATTRIBUTES_PROPERTY);
        if (encoded != null) {
            val decoded = EncodingUtils.decodeBase64(encoded.toString());
            attributes.putAll((Map<String, Serializable>) SerializationUtils.deserialize(decoded, Map.class));
        }
        return attributes;
    }

    private static Instant toInstant(final @Nullable Object value) {
        return switch (value) {
            case final Instant instant -> instant;
            case null -> Instant.now();
            default -> Instant.parse(value.toString());
        };
    }

    @Override
    public void deleteById(final String id) {
        FunctionUtils.doUnchecked(_ -> {
            LOGGER.trace("Deleting session by id [{}]", id);
            val ticket = findSessionTicket(id);
            if (ticket.isPresent()) {
                ticketRegistry.getObject().deleteTicket(ticket.get());
            }
        });
    }

    /**
     * Find the sessions with the given index value, such as the sessions of a principal. Only transient session tickets
     * are read from the registry, rather than every ticket it holds, and those with the index value are kept.
     *
     * @param indexName  the index name
     * @param indexValue the index value
     * @return the sessions by id
     */
    @Override
    public Map<String, TicketRegistrySession> findByIndexNameAndIndexValue(final String indexName, final String indexValue) {
        val criteria = TicketRegistryQueryCriteria.builder()
            .type(TransientSessionTicket.PREFIX)
            .decode(true)
            .build();
        return ticketRegistry.getObject().query(criteria)
            .stream()
            .filter(TransientSessionTicket.class::isInstance)
            .map(TransientSessionTicket.class::cast)
            .filter(TicketRegistrySessionRepository::isSessionTicket)
            .filter(ticket -> indexValue.equals(ticket.getProperty(indexName, String.class)))
            .map(TicketRegistrySessionRepository::convertTicketToSession)
            .collect(Collectors.toMap(TicketRegistrySession::getId, Function.identity()));
    }

    /**
     * The properties of the ticket that keeps the session: its times and identifiers, the session marker, the principal
     * name index and the attributes to keep, serialized together as text.
     *
     * @param session    the session
     * @param attributes the attributes to keep
     * @return the ticket properties
     */
    private Map<String, Object> convertSessionAttributes(final TicketRegistrySession session,
                                                         final Map<String, Serializable> attributes) {
        val properties = new LinkedHashMap<String, Object>();
        properties.put("lastAccessedTime", session.getLastAccessedTime().toString());
        properties.put("creationTime", session.getCreationTime().toString());
        properties.put("originalId", session.getOriginalId());
        properties.put("id", session.getId());
        properties.put(SESSION_PROPERTY, Boolean.TRUE.toString());

        val indexedSession = new MapSession(session.getId());
        attributes.forEach(indexedSession::setAttribute);
        val principalName = this.indexResolver
            .resolveIndexesFor(indexedSession)
            .get(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME);
        properties.put(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, principalName);
        properties.put(ATTRIBUTES_PROPERTY, SerializationUtils.serializeBase64(new LinkedHashMap<>(attributes)));
        return properties;
    }
}
