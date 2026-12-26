package org.apereo.cas.web.session;

import module java.base;
import org.apereo.cas.ticket.TicketFactory;
import org.apereo.cas.ticket.TransientSessionTicket;
import org.apereo.cas.ticket.TransientSessionTicketFactory;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.util.EncodingUtils;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.util.serialization.SerializationUtils;
import org.apereo.cas.web.CasSessionStore;
import org.apereo.cas.web.cookie.CasCookieBuilder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link TicketRegistryCasSessionStore}. Values are kept as properties of a transient session ticket,
 * and the browser is tied to that ticket with a cookie. Values other than strings are kept as serialized text,
 * so ticket registries that only keep text properties, such as the stateless ticket registry, keep them intact.
 * Every value is stored with a prefix that says which of the two it is, so text is never read back as a serialized
 * object, whatever it starts with. The cookie carries the id of the ticket as stored by the registry, and is issued
 * again when an update gives the ticket a new id. The cookie value is chosen by the browser, and transient session
 * tickets of other features may have ids that a client can name or compute, so the store marks the tickets it creates
 * and only reads, updates or removes tickets that carry its marker; a session that does not name one of them starts
 * a ticket of its own under a new id.
 *
 * @author Misagh Moayyed
 * @author Jerome LELEU
 * @since 8.1.0
 * @deprecated Since 7.3.0; Use storage options that store sessions backed by the container, and replicate sessions instead.
 */
@Slf4j
@RequiredArgsConstructor
@Deprecated(since = "7.3.0", forRemoval = true)
public class TicketRegistryCasSessionStore implements CasSessionStore {
    private static final String SESSION_ID_IN_REQUEST_ATTRIBUTE = "sessionIdInRequestAttribute";

    private static final String SESSION_STORE_PROPERTY = "casSessionStore";

    private static final String TEXT_VALUE_PREFIX = "text:";

    private static final String SERIALIZED_VALUE_PREFIX = "java:";

    private final TicketRegistry ticketRegistry;

    private final TicketFactory ticketFactory;

    private final CasCookieBuilder cookieGenerator;

    @Override
    public Optional<String> getSessionId(final HttpServletRequest request, final boolean create) {
        return Optional.ofNullable(fetchSessionIdFromRequest(request));
    }

    @Override
    public Optional<Object> get(final HttpServletRequest request, final String key) {
        LOGGER.trace("Getting key: [{}]", key);
        val ticket = getTransientSessionTicketForSession(request);
        if (ticket == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(ticket.getProperties().get(key)).map(TicketRegistryCasSessionStore::decodeValue);
    }

    @Override
    public void set(final HttpServletRequest request, final HttpServletResponse response,
                    final String key, final @Nullable Object value) {
        LOGGER.trace("Setting key: [{}]", key);
        if (SESSION_STORE_PROPERTY.equals(key)) {
            LOGGER.warn("Key [{}] is reserved by the session store and cannot be assigned", key);
            return;
        }
        val properties = new HashMap<String, Serializable>();
        if (value instanceof final String text) {
            properties.put(key, TEXT_VALUE_PREFIX + text);
        } else if (value instanceof final Serializable serializable) {
            properties.put(key, serializeValue(serializable));
        } else if (value != null) {
            LOGGER.warn("Object value [{}] assigned to [{}] is not serializable and may not be part of the session", value, key);
        }

        val ticket = getTransientSessionTicketForSession(request);
        if (value == null) {
            if (ticket != null) {
                ticket.getProperties().remove(key);
                updateTicket(request, response, ticket);
            }
        } else if (ticket == null) {
            FunctionUtils.doAndHandle(_ -> {
                val sessionId = UUID.randomUUID().toString();
                LOGGER.trace("Generated session id: [{}]", sessionId);
                properties.put(SESSION_STORE_PROPERTY, Boolean.TRUE.toString());
                val transientFactory = (TransientSessionTicketFactory) ticketFactory.get(TransientSessionTicket.class);
                val transientSessionTicket = transientFactory.create(sessionId, properties);
                val addedTicket = Objects.requireNonNull(ticketRegistry.addTicket(transientSessionTicket));
                cookieGenerator.addCookie(request, response, addedTicket.getId());
                request.setAttribute(SESSION_ID_IN_REQUEST_ATTRIBUTE, addedTicket.getId());
            });
        } else {
            ticket.getProperties().putAll(properties);
            updateTicket(request, response, ticket);
        }
    }

    @Override
    public boolean destroySession(final HttpServletRequest request, final HttpServletResponse response) {
        val sessionId = fetchSessionIdFromRequest(request);
        if (sessionId != null) {
            val ticket = getTransientSessionTicketForSession(request);
            if (ticket != null) {
                FunctionUtils.doUnchecked(_ -> ticketRegistry.deleteTicket(ticket.getId()));
                LOGGER.trace("Removed session ticket [{}]", ticket.getId());
            }
            cookieGenerator.removeCookie(response);
        }
        return true;
    }

    @Override
    public boolean renewSession(final HttpServletRequest request) {
        return false;
    }

    @Override
    public Optional<Object> getTrackableSession(final HttpServletRequest request) {
        val sessionId = fetchSessionIdFromRequest(request);
        LOGGER.trace("Track session id: [{}]", sessionId);
        return Optional.ofNullable(sessionId);
    }

    @Override
    public Optional<CasSessionStore> buildFromTrackableSession(final HttpServletRequest request, final Object trackableSession) {
        request.setAttribute(SESSION_ID_IN_REQUEST_ATTRIBUTE, trackableSession);
        LOGGER.trace("Force session id: [{}]", trackableSession);
        return Optional.of(this);
    }

    protected @Nullable String fetchSessionIdFromRequest(final HttpServletRequest request) {
        var sessionId = (String) request.getAttribute(SESSION_ID_IN_REQUEST_ATTRIBUTE);
        if (StringUtils.isBlank(sessionId)) {
            LOGGER.trace("Session id not found as a request attribute; checking session cookie [{}]", cookieGenerator.getCookieName());
            sessionId = cookieGenerator.retrieveCookieValue(request);
        }
        LOGGER.trace("Fetched session id: [{}]", sessionId);
        return sessionId;
    }

    private void updateTicket(final HttpServletRequest request, final HttpServletResponse response,
                              final TransientSessionTicket ticket) {
        FunctionUtils.doUnchecked(_ -> {
            val updatedTicket = Objects.requireNonNull(ticketRegistry.updateTicket(ticket));
            request.setAttribute(SESSION_ID_IN_REQUEST_ATTRIBUTE, updatedTicket.getId());
            if (!updatedTicket.getId().equals(ticket.getId())) {
                cookieGenerator.addCookie(request, response, updatedTicket.getId());
            }
        });
    }

    /**
     * The session ticket the request names, if it is one this store created: the session id comes from the browser,
     * and a transient session ticket of another feature, whose id a client may know, is never read, changed or removed
     * as a session.
     *
     * @param request the request
     * @return the session ticket, or null
     */
    private @Nullable TransientSessionTicket getTransientSessionTicketForSession(final HttpServletRequest request) {
        try {
            val sessionId = fetchSessionIdFromRequest(request);
            if (sessionId != null) {
                val ticketId = TransientSessionTicketFactory.normalizeTicketId(sessionId);
                LOGGER.trace("Fetching ticket: [{}]", ticketId);
                val ticket = ticketRegistry.getTicket(ticketId, TransientSessionTicket.class);
                if (isSessionTicket(ticket)) {
                    return ticket;
                }
                LOGGER.debug("Ticket [{}] is not a session ticket of this store and is ignored", ticketId);
            }
        } catch (final Exception e) {
            LOGGER.trace(e.getMessage(), e);
        }
        return null;
    }

    private static boolean isSessionTicket(final @Nullable TransientSessionTicket ticket) {
        return ticket != null && Boolean.parseBoolean(Objects.toString(ticket.getProperties().get(SESSION_STORE_PROPERTY), null));
    }

    private static String serializeValue(final Serializable value) {
        if (value instanceof final Throwable throwable) {
            throwable.setStackTrace(new StackTraceElement[0]);
        }
        return SERIALIZED_VALUE_PREFIX + SerializationUtils.serializeBase64(value);
    }

    /**
     * Read a stored value back: text stored as text, and serialized text, which only this store writes, as the object it
     * holds. A value with neither prefix is not one this store wrote, and is returned as it is, never deserialized.
     *
     * @param value the stored value
     * @return the value
     */
    private static @Nullable Object decodeValue(final Object value) {
        if (value instanceof final String text) {
            if (text.startsWith(TEXT_VALUE_PREFIX)) {
                return text.substring(TEXT_VALUE_PREFIX.length());
            }
            if (text.startsWith(SERIALIZED_VALUE_PREFIX)) {
                val serialized = text.substring(SERIALIZED_VALUE_PREFIX.length());
                return FunctionUtils.doAndHandle(
                    () -> SerializationUtils.deserialize(EncodingUtils.decodeBase64(serialized), Serializable.class),
                    e -> {
                        LOGGER.debug("Unable to read serialized session value: [{}]", e.getMessage());
                        return null;
                    }).get();
            }
        }
        return value;
    }
}
