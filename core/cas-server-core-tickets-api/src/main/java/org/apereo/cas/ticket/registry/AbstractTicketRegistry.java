package org.apereo.cas.ticket.registry;

import module java.base;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.authentication.CoreAuthenticationUtils;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.support.events.logout.CasRequestSingleLogoutEvent;
import org.apereo.cas.support.events.ticket.CasTicketGrantingTicketDestroyedEvent;
import org.apereo.cas.ticket.AuthenticationAwareTicket;
import org.apereo.cas.ticket.EncodedTicket;
import org.apereo.cas.ticket.ExpirationPolicy;
import org.apereo.cas.ticket.IdleExpirationPolicy;
import org.apereo.cas.ticket.InvalidTicketException;
import org.apereo.cas.ticket.ServiceAwareTicket;
import org.apereo.cas.ticket.ServiceTicket;
import org.apereo.cas.ticket.Ticket;
import org.apereo.cas.ticket.TicketCatalog;
import org.apereo.cas.ticket.TicketGrantingTicket;
import org.apereo.cas.ticket.expiration.BaseDelegatingExpirationPolicy;
import org.apereo.cas.ticket.proxy.ProxyGrantingTicket;
import org.apereo.cas.ticket.serialization.TicketSerializationManager;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.CompressionUtils;
import org.apereo.cas.util.DigestUtils;
import org.apereo.cas.util.LoggingUtils;
import org.apereo.cas.util.crypto.CipherExecutor;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.util.serialization.SerializationUtils;
import com.google.common.io.ByteSource;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.jooq.lambda.Unchecked;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationContext;

/**
 * Base ticket registry class that implements common ticket-related ops.
 *
 * @author Scott Battaglia
 * @since 3.0.0
 */
@Slf4j
@AllArgsConstructor
public abstract class AbstractTicketRegistry implements TicketRegistry {

    private static final int UNKNOWN_EXPIRATION_IN_YEARS = 100;

    private static final String TICKET_ENCRYPTION_LOG_MESSAGE = "Ticket encryption is not enabled. Falling back to default behavior";

    @Setter
    @Getter
    protected CipherExecutor cipherExecutor;

    protected final TicketSerializationManager ticketSerializationManager;

    protected final TicketCatalog ticketCatalog;

    protected final ApplicationContext applicationContext;

    protected String getPrincipalIdFrom(final Ticket ticket) {
        return ticket instanceof final AuthenticationAwareTicket authenticationAwareTicket
            ? Optional.ofNullable(authenticationAwareTicket.getAuthentication())
            .map(auth -> auth.getPrincipal().getId()).orElse(StringUtils.EMPTY)
            : StringUtils.EMPTY;
    }

    /**
     * The principal id as registries that index tickets by principal store it and look it up: in lower case, so that
     * counting, removing and querying the tickets of a principal match every spelling of it, and digested when tickets
     * are encrypted. Lookups that hand out sessions, such as {@link #getSessionsFor(String)}, and queries that ask for
     * the exact principal ({@link TicketRegistryQueryCriteria#isExactPrincipal()}) match the principal id of the decoded
     * tickets exactly on top of it.
     *
     * @param principalId the principal id
     * @return the principal key, blank for a blank principal id
     */
    protected String digestPrincipalIdentifier(final String principalId) {
        return StringUtils.isBlank(principalId) ? principalId : digestIdentifier(principalId.toLowerCase(Locale.ROOT));
    }

    /**
     * Whether the ticket was issued to the principal id exactly, case included, as sessions handed out for a principal
     * must be.
     *
     * @param ticket      the ticket
     * @param principalId the principal id
     * @return true if the ticket's principal id is the given one
     */
    protected static boolean isTicketIssuedTo(final @Nullable Ticket ticket, final String principalId) {
        return ticket instanceof final AuthenticationAwareTicket aat && aat.getAuthentication() != null
            && Strings.CS.equals(aat.getAuthentication().getPrincipal().getId(), principalId);
    }

    /**
     * The earliest time the ticket expires unless it is used again: now for a ticket that is already expired, such as
     * one marked expired or out of uses, otherwise the earlier of its maximum and its idle expiration time, looking
     * through a delegating policy, such as the remember-me policy, at the policy it hands the ticket to. A policy that
     * gives neither time is taken to expire a hundred years from now. Stores that filter or expire tickets by a time kept
     * next to an encoded ticket, which cannot tell whether it expired, keep this one.
     *
     * @param ticket the ticket
     * @return the expiration time
     */
    public static ZonedDateTime getEarliestExpirationTime(final Ticket ticket) {
        val now = ZonedDateTime.now(Clock.systemUTC());
        if (ticket.isExpired()) {
            return now;
        }
        val policy = ticket.getExpirationPolicy();
        return Stream.of(policy.toMaximumExpirationTime(ticket), getIdleExpirationTime(policy, ticket))
            .filter(Objects::nonNull)
            .min(Comparator.comparing(ZonedDateTime::toInstant))
            .orElseGet(() -> now.plusYears(UNKNOWN_EXPIRATION_IN_YEARS));
    }

    private static @Nullable ZonedDateTime getIdleExpirationTime(final ExpirationPolicy policy, final Ticket ticket) {
        if (policy instanceof final BaseDelegatingExpirationPolicy delegating
            && ticket instanceof final AuthenticationAwareTicket authenticationAware) {
            return delegating.getExpirationPolicyFor(authenticationAware)
                .map(delegate -> getIdleExpirationTime(delegate, ticket))
                .orElse(null);
        }
        return policy instanceof final IdleExpirationPolicy idle ? idle.getIdleExpirationTime(ticket) : null;
    }

    protected Map collectAndDigestTicketAttributes(final Ticket ticket) {
        val currentAttributes = getCombinedTicketAttributes(ticket);
        if (isCipherExecutorEnabled()) {
            val encodedAttributes = new HashMap<String, Object>(currentAttributes.size());
            currentAttributes.forEach((key, value) -> {
                val allValues = digestIdentifier(value);
                if (!allValues.isEmpty()) {
                    encodedAttributes.put(digestIdentifier(key), allValues);
                }
            });
            return encodedAttributes;
        }
        return currentAttributes;
    }

    private static Map<String, List<Object>> getCombinedTicketAttributes(final Ticket ticket) {
        if (ticket instanceof final AuthenticationAwareTicket authnTicket) {
            val authentication = authnTicket.getAuthentication();
            if (authentication != null) {
                val attributes = new HashMap<>(authentication.getAttributes());
                val principal = authentication.getPrincipal();
                return CoreAuthenticationUtils.mergeAttributes(attributes, principal.getAttributes());
            }
        }
        return new HashMap<>();
    }

    @Override
    public long deleteTicketsFor(final String principalId) {
        try (val tickets = getTickets(ticket -> ticket instanceof final AuthenticationAwareTicket aat
            && aat.getAuthentication() instanceof final Authentication authentication
            && Strings.CI.equals(authentication.getPrincipal().getId(), principalId))) {
            return tickets
                .mapToLong(ticket -> FunctionUtils.doAndHandle(() -> deleteTicket(ticket), t -> 0).get())
                .sum();
        }
    }

    @Override
    public Ticket addTicket(final Ticket ticket) throws Exception {
        return ticket != null && !ticket.isExpired() ? addSingleTicket(ticket) : null;
    }

    @Override
    public @Nullable Ticket getTicket(final String ticketId) {
        val returnTicket = getTicket(ticketId, ticket -> {
            if (ticket.isExpired()) {
                val ticketAgeSeconds = getTicketAgeSeconds(ticket);
                LOGGER.debug("Ticket [{}] has expired according to policy [{}] after [{}] seconds and [{}] uses and will be removed from the ticket registry",
                    ticketId, ticket.getExpirationPolicy().getName(), ticketAgeSeconds, ticket.getCountOfUses());
                val clientInfo = ClientInfoHolder.getClientInfo();
                if (ticket instanceof final TicketGrantingTicket tgt) {
                    applicationContext.publishEvent(new CasRequestSingleLogoutEvent(this, tgt, clientInfo));
                }
                try {
                    deleteTicket(ticket);
                    if (ticket instanceof final TicketGrantingTicket tgt) {
                        applicationContext.publishEvent(new CasTicketGrantingTicketDestroyedEvent(this, tgt, clientInfo));
                    }
                } catch (final Exception e) {
                    LoggingUtils.warn(LOGGER, e);
                }
                return false;
            }
            return true;
        });
        if (returnTicket != null) {
            val ticketAgeSeconds = getTicketAgeSeconds(returnTicket);
            if (ticketAgeSeconds < -1) {
                LOGGER.warn("Ticket created [{}] second(s) in the future. Check time synchronization on all servers.", ticketAgeSeconds * -1);
            }
        }
        return returnTicket;
    }

    @Override
    public <T extends Ticket> T getTicket(final String ticketId, final @NonNull Class<T> clazz) {
        val ticket = getTicket(ticketId);
        if (ticket == null) {
            LOGGER.debug("Ticket [{}] with type [{}] cannot be found", ticketId, clazz.getSimpleName());
            throw new InvalidTicketException(ticketId);
        }
        if (!clazz.isAssignableFrom(ticket.getClass())) {
            throw new ClassCastException("Ticket [" + ticket.getId() + " is of type "
                + ticket.getClass() + " when we were expecting " + clazz);
        }
        return clazz.cast(ticket);
    }

    @Override
    public int deleteTicket(final String ticketId) throws Exception {
        if (StringUtils.isBlank(ticketId)) {
            LOGGER.trace("No ticket id is provided for deletion");
            return 0;
        }
        val ticket = getTicket(ticketId);
        if (ticket == null) {
            LOGGER.debug("Ticket [{}] could not be fetched from the registry; it may have been expired and deleted.", ticketId);
            return 0;
        }
        return deleteTicket(ticket);
    }

    @Override
    public int deleteTicket(final Ticket ticket) throws Exception {
        return deleteTicket(ticket, true);
    }

    private int deleteTicket(final Ticket ticket, final boolean detachFromParent) throws Exception {
        val count = new AtomicLong(0);
        if (ticket instanceof final TicketGrantingTicket tgt) {
            LOGGER.debug("Removing children of ticket [{}] from the registry.", ticket.getId());
            count.getAndAdd(deleteServiceTickets(tgt));
            if (ticket instanceof final ProxyGrantingTicket pgt) {
                if (detachFromParent) {
                    deleteProxyGrantingTicketFromParent(pgt);
                }
            } else {
                deleteLinkedProxyGrantingTickets(count, tgt);
            }
        }
        LOGGER.debug("Removing ticket [{}] from the registry.", ticket);
        count.getAndAdd(deleteSingleTicket(ticket));
        return count.intValue();
    }

    @Override
    public long sessionCount() {
        try (val tgtStream = stream().filter(TicketGrantingTicket.class::isInstance)) {
            return tgtStream.count();
        } catch (final Exception t) {
            LOGGER.trace("sessionCount() operation is not implemented by the ticket registry instance [{}]. "
                + "Message is: [{}] Returning unknown as [{}]", this.getClass().getName(), t.getMessage(), Long.MIN_VALUE);
            return Long.MIN_VALUE;
        }
    }

    @Override
    public long serviceTicketCount() {
        try (val stStream = stream().filter(ServiceTicket.class::isInstance)) {
            return stStream.count();
        } catch (final Exception t) {
            LOGGER.trace("serviceTicketCount() operation is not implemented by the ticket registry instance [{}]. "
                + "Message is: [{}] Returning unknown as [{}]", this.getClass().getName(), t.getMessage(), Long.MIN_VALUE);
            return Long.MIN_VALUE;
        }
    }

    @Override
    public long countSessionsFor(final String principalId) {
        val ticketPredicate = (Predicate<Ticket>) t -> {
            if (t instanceof final TicketGrantingTicket ticket) {
                return Strings.CI.equals(ticket.getAuthentication().getPrincipal().getId(), principalId);
            }
            return false;
        };
        try (val tickets = getTickets(ticketPredicate)) {
            return tickets.count();
        }
    }

    @Override
    public String digestIdentifier(final String identifier) {
        if (StringUtils.isBlank(identifier)) {
            return identifier;
        }
        if (!isCipherExecutorEnabled()) {
            LOGGER.trace(TICKET_ENCRYPTION_LOG_MESSAGE);
            return identifier;
        }
        val encodedId = DigestUtils.sha512(identifier);
        LOGGER.debug("Digested original ticket id [{}] to [{}]", identifier, encodedId);
        return encodedId;
    }

    protected List<String> digestIdentifier(final Collection<Object> identifiers) {
        return identifiers
            .stream()
            .map(Object::toString)
            .map(this::digestIdentifier)
            .collect(Collectors.toList());
    }

    @Override
    public Stream<? extends Ticket> getTicketsFor(final Service service) {
        return stream()
            .map(this::decodeTicket)
            .filter(ServiceAwareTicket.class::isInstance)
            .filter(ticket -> !ticket.isExpired())
            .map(ServiceAwareTicket.class::cast)
            .filter(ticket -> Objects.nonNull(ticket.getService()))
            .filter(ticket -> ticket.getService().getId().equals(service.getId()));
    }

    @Override
    public Stream<? extends Ticket> getSessionsWithAttributes(final Map<String, List<Object>> queryAttributes) {
        return getTickets(ticket -> {
            if (ticket instanceof final TicketGrantingTicket ticketGrantingTicket && !ticket.isExpired()
                && ticketGrantingTicket.getAuthentication() != null) {
                val attributes = collectAndDigestTicketAttributes(ticketGrantingTicket);

                return queryAttributes.entrySet().stream().anyMatch(queryEntry -> {
                    val attributeKey = digestIdentifier(queryEntry.getKey());

                    if (attributes.containsKey(attributeKey)) {

                        val authnAttributeValues = CollectionUtils.toCollection(attributes.get(attributeKey));

                        return authnAttributeValues.stream().anyMatch(value -> {
                            val attributeValue = value.toString();
                            return queryEntry.getValue()
                                .stream()
                                .map(queryValue -> digestIdentifier(queryValue.toString()))
                                .anyMatch(attributeValue::equalsIgnoreCase);
                        });
                    }
                    return false;
                });
            }
            return false;
        });
    }

    /**
     * Query the registry as every registry does by default, matching type, id, principal and expiry on the decoded
     * tickets. When decoding is not asked and tickets are encrypted, each ticket is returned in the encoded form the
     * registry stores, with its digested id and the encrypted ticket, rather than decoded. The encoded form is built
     * again from the decoded ticket, so its ciphertext differs from the stored bytes while it carries the same ticket.
     *
     * @param criteria the criteria
     * @return the tickets, decoded or encoded
     */
    @Override
    public List<? extends Serializable> query(final TicketRegistryQueryCriteria criteria) {
        val tickets = TicketRegistry.super.query(criteria);
        if (criteria.isDecode() || !isCipherExecutorEnabled()) {
            return tickets;
        }
        return tickets
            .stream()
            .map(Ticket.class::cast)
            .map(Unchecked.function(this::encodeTicket))
            .filter(Objects::nonNull)
            .collect(Collectors.toList());
    }

    /**
     * Answer a query of one ticket type, with no id or principal, from that type's own table, region or collection: the
     * storage of other types is never read, and tickets of other types that share the storage are read and dropped by
     * their prefix. The decoded tickets of the asked type that have not expired and that
     * {@link TicketRegistryQueryCriteria#matches(Ticket)} keeps are counted until the number asked for, and decoding stops
     * there; reading stops there too when the registry hands over a lazy stream (Cassandra, Geode, Ignite), while Google
     * Cloud Firestore reads the documents of the type with one query. When decoding is not asked and tickets
     * are encrypted, they are returned encoded, as {@link #query(TicketRegistryQueryCriteria)} does. The stream is
     * closed once read.
     *
     * @param criteria       the criteria
     * @param decodedTickets the decoded tickets stored for the type, possibly null where one cannot be decoded
     * @return the tickets, decoded or encoded
     */
    protected List<? extends Serializable> queryTicketsOfType(final TicketRegistryQueryCriteria criteria,
                                                             final Stream<? extends Ticket> decodedTickets) {
        try (decodedTickets) {
            val tickets = decodedTickets
                .filter(Objects::nonNull)
                .map(Ticket.class::cast)
                .filter(ticket -> Objects.equals(criteria.getType(), ticket.getPrefix()))
                .filter(ticket -> !ticket.isExpired())
                .filter(criteria::matches)
                .limit(criteria.getCount() > 0 ? criteria.getCount() : Long.MAX_VALUE)
                .collect(Collectors.toList());
            if (criteria.isDecode() || !isCipherExecutorEnabled()) {
                return tickets;
            }
            return tickets
                .stream()
                .map(Unchecked.function(this::encodeTicket))
                .filter(Objects::nonNull)
                .collect(Collectors.toList());
        }
    }

    /**
     * Whether a query asks for the tickets of one known type, with no id or principal, which a registry that keeps each
     * type in storage of its own can answer from that storage alone ({@link #queryTicketsOfType}).
     *
     * @param criteria the criteria
     * @return true or false
     */
    protected boolean isQueryForTicketsOfType(final TicketRegistryQueryCriteria criteria) {
        return StringUtils.isNotBlank(criteria.getType()) && ticketCatalog.find(criteria.getType()) != null
            && StringUtils.isBlank(criteria.getId()) && StringUtils.isBlank(criteria.getPrincipal());
    }

    protected long deleteSingleTicket(final Ticket ticket) {
        return 0;
    }

    /*
     * Removes a ticket known only by its identifier, such as a service or proxy ticket listed by
     * its ticket-granting ticket. Registries that can remove such a ticket without reading it first
     * should override this; by default the ticket is read so it can be handed to the registry.
     */
    protected long deleteSingleTicket(final String ticketId) {
        val ticket = getTicket(ticketId);
        return ticket != null ? deleteSingleTicket(ticket) : 0;
    }

    protected abstract Ticket addSingleTicket(Ticket ticket) throws Exception;

    protected int deleteTickets(final Set<String> tickets) {
        return deleteTickets(tickets.stream());
    }

    protected int deleteTickets(final Stream<String> tickets) {
        return tickets.mapToInt(Unchecked.toIntFunction(this::deleteTicket)).sum();
    }

    /**
     * Delete ticket-granting ticket's service tickets.
     *
     * @param ticket the ticket
     * @return the count of tickets that were removed including child tickets and zero if the ticket was not deleted
     */
    protected int deleteServiceTickets(final TicketGrantingTicket ticket) {
        val services = ticket.getServices();
        if (services == null || services.isEmpty()) {
            return 0;
        }
        val count = services.keySet()
            .stream()
            .mapToLong(this::deleteSingleTicket)
            .sum();
        return Math.toIntExact(count);
    }

    protected @Nullable Ticket encodeTicket(final Ticket ticket) throws Exception {
        if (!isCipherExecutorEnabled()) {
            LOGGER.trace(TICKET_ENCRYPTION_LOG_MESSAGE);
            return ticket;
        }
        if (ticket == null) {
            LOGGER.debug("Ticket passed is null and cannot be encoded");
            return null;
        }
        val encodedTicket = createEncodedTicket(ticket);
        LOGGER.debug("Created encoded ticket [{}]", encodedTicket);
        return encodedTicket;
    }

    protected @Nullable Ticket decodeTicket(final Ticket ticketToProcess) {
        if (ticketToProcess instanceof EncodedTicket && !isCipherExecutorEnabled()) {
            LOGGER.warn("Found removable encoded ticket [{}] yet cipher operations are disabled.", ticketToProcess.getId());
            FunctionUtils.doUnchecked(_ -> deleteTicket(ticketToProcess));
            return null;
        }

        if (!isCipherExecutorEnabled()) {
            LOGGER.trace(TICKET_ENCRYPTION_LOG_MESSAGE);
            return ticketToProcess;
        }
        if (ticketToProcess == null) {
            LOGGER.warn("Ticket passed is null and cannot be decoded");
            return null;
        }
        if (!(ticketToProcess instanceof final EncodedTicket encodedTicket)) {
            LOGGER.debug("Ticket passed is not an encoded ticket: [{}], no decoding is necessary.",
                ticketToProcess.getClass().getSimpleName());
            return ticketToProcess;
        }
        LOGGER.debug("Attempting to decode [{}]", ticketToProcess);
        val ticket = decodeAndDeserialize(encodedTicket.getEncodedTicket());
        LOGGER.debug("Decoded ticket to [{}]", ticket);
        return ticket;
    }

    /**
     * Decrypt the ticket and read it back. The decrypted bytes are the compressed serialized ticket, or, for tickets
     * encrypted before tickets were compressed, the serialized ticket itself, which starts with the serialization
     * stream header that compressed data never does.
     *
     * @param encodedTicket the encrypted ticket
     * @return the ticket
     */
    protected Ticket decodeAndDeserialize(final byte[] encodedTicket) {
        val decoded = (byte[]) Objects.requireNonNull(cipherExecutor.decode(encodedTicket));
        val serialized = isSerializedObject(decoded)
            ? decoded
            : FunctionUtils.doUnchecked(() -> CompressionUtils.inflate(decoded, 0, false));
        return SerializationUtils.deserializeAndCheckObject(serialized, Ticket.class);
    }

    private static boolean isSerializedObject(final byte[] content) {
        return content.length > 1 && (short) ((content[0] << Byte.SIZE) | Byte.toUnsignedInt(content[1])) == ObjectStreamConstants.STREAM_MAGIC;
    }

    protected Collection<Ticket> decodeTickets(final Collection<Ticket> items) {
        return decodeTickets(items.stream()).collect(Collectors.toSet());
    }

    protected Stream<Ticket> decodeTickets(final Stream<Ticket> items) {
        if (!isCipherExecutorEnabled()) {
            LOGGER.trace(TICKET_ENCRYPTION_LOG_MESSAGE);
            return items;
        }
        return items.map(this::decodeTicket);
    }

    protected boolean isCipherExecutorEnabled() {
        return this.cipherExecutor != null && this.cipherExecutor.isEnabled();
    }

    protected String serializeTicket(final Ticket ticket) {
        return ticketSerializationManager.serializeTicket(ticket);
    }

    protected Ticket createEncodedTicket(final Ticket ticket) throws Exception {
        LOGGER.debug("Encoding ticket [{}]", ticket);
        val encodedTicketObject = serializeAndEncodeTicket(ticket);
        return toEncodedTicket(ticket, encodedTicketObject);
    }

    /**
     * Serialize the ticket, compress it and encrypt it. Serialized tickets repeat class descriptors and attribute
     * names and compress well, while ciphertext does not compress at all, so compressing first is what makes the
     * encrypted ticket smaller; the signed ciphertext is then several times smaller than that of the serialized ticket.
     *
     * @param ticket the ticket
     * @return the encrypted ticket
     */
    protected byte[] serializeAndEncodeTicket(final Ticket ticket) {
        val compressed = CompressionUtils.deflate(SerializationUtils.serialize(ticket), Deflater.DEFAULT_COMPRESSION, false);
        return (byte[]) cipherExecutor.encode(compressed);
    }

    protected Ticket toEncodedTicket(final Ticket ticket, final byte[] encodedTicketObject) throws Exception {
        val encodedTicketId = digestIdentifier(ticket.getId());
        return new DefaultEncodedTicket(encodedTicketId,
            ByteSource.wrap(encodedTicketObject).read(), ticket.getPrefix());
    }

    /*
     * The parent is about to be removed with its proxy-granting tickets, so it is not rewritten
     * once per proxy-granting ticket, nor once more after they are gone.
     */
    private void deleteLinkedProxyGrantingTickets(final AtomicLong count,
                                                  final TicketGrantingTicket tgt)
            throws Exception {
        for (val proxyGrantingTicketId : List.copyOf(tgt.getProxyGrantingTickets().keySet())) {
            val proxyGrantingTicket = getTicket(proxyGrantingTicketId, _ -> true);
            if (proxyGrantingTicket != null) {
                count.getAndAdd(deleteTicket(proxyGrantingTicket, false));
            }
        }
    }

    /*
     * The proxy-granting ticket carries a copy of its parent taken when it was issued. Writing that
     * copy back would undo every change made to the parent since, so the current parent is read
     * and only rewritten when it still lists this proxy-granting ticket.
     */
    private void deleteProxyGrantingTicketFromParent(final ProxyGrantingTicket ticket) throws Exception {
        val parentTicket = ticket.getTicketGrantingTicket();
        if (parentTicket != null
            && getTicket(parentTicket.getId(), _ -> true) instanceof final TicketGrantingTicket parent
            && !parent.isExpired()
            && parent.getProxyGrantingTickets().remove(ticket.getId()) != null) {
            updateTicket(parent);
        }
    }

    private static long getTicketAgeSeconds(final @NonNull Ticket ticket) {
        return ZonedDateTime.now(ticket.getExpirationPolicy().getClock()).toEpochSecond() - ticket.getCreationTime().toEpochSecond();
    }

    protected Ticket deserializeTicket(final String ticketContent, final String type) {
        return ticketSerializationManager.deserializeTicket(ticketContent, type);
    }
}
