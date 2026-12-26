package org.apereo.cas.ticket.registry;

import module java.base;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.monitor.Monitorable;
import org.apereo.cas.ticket.ServiceAwareTicket;
import org.apereo.cas.ticket.ServiceTicket;
import org.apereo.cas.ticket.Ticket;
import org.apereo.cas.ticket.TicketCatalog;
import org.apereo.cas.ticket.TicketGrantingTicket;
import org.apereo.cas.ticket.serialization.TicketSerializationManager;
import org.apereo.cas.util.crypto.CipherExecutor;
import org.apereo.cas.util.function.FunctionUtils;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jooq.lambda.Unchecked;
import org.springframework.context.ConfigurableApplicationContext;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * This is {@link DynamoDbTicketRegistry}.
 *
 * @author Misagh Moayyed
 * @since 5.1.0
 */
@Slf4j
@Monitorable
public class DynamoDbTicketRegistry extends AbstractTicketRegistry {

    private final DynamoDbTicketRegistryFacilitator dbTableService;

    public DynamoDbTicketRegistry(final CipherExecutor cipherExecutor,
                                  final TicketSerializationManager ticketSerializationManager,
                                  final TicketCatalog ticketCatalog,
                                  final ConfigurableApplicationContext applicationContext,
                                  final DynamoDbTicketRegistryFacilitator dbTableService) {
        super(cipherExecutor, ticketSerializationManager, ticketCatalog, applicationContext);
        this.dbTableService = dbTableService;
    }

    /**
     * Get the unexpired sessions of the principal id exactly, case included: the principal index matches every spelling
     * of it, as counting and removing tickets do, and a session listed for another principal whose id only differs in
     * case would hand out its ticket-granting ticket.
     *
     * @param principalId the principal id
     * @return the sessions
     */
    @Override
    public Stream<? extends Ticket> getSessionsFor(final String principalId) {
        return dbTableService.getSessionsFor(digestPrincipalIdentifier(principalId))
            .map(this::decodeTicket)
            .filter(Objects::nonNull)
            .filter(ticket -> !ticket.isExpired())
            .filter(ticket -> isTicketIssuedTo(ticket, principalId));
    }

    /**
     * Count the unexpired sessions of the principal through the principal index, matching every spelling of the
     * principal id, without reading any ticket.
     *
     * @param principalId the principal id
     * @return the number of sessions
     */
    @Override
    public long countSessionsFor(final String principalId) {
        return dbTableService.countSessionsFor(digestPrincipalIdentifier(principalId));
    }

    @Override
    public Stream<? extends Ticket> getSessionsWithAttributes(final Map<String, List<Object>> queryAttributes) {
        val filterExpressions = new ArrayList<String>();
        val expressionValues = new HashMap<String, AttributeValue>();
        val expressionAttrNames = new HashMap<String, String>();

        queryAttributes.forEach((key, queryValues) -> {
            val expressionParameter = isCipherExecutorEnabled()
                ? digestIdentifier(key)
                : key.replace('.', '_').replace('-', '_');
            val expressionAttrName = '#' + expressionParameter;

            val criteriaValues = new ArrayList<String>();
            for (var i = 0; i < queryValues.size(); i++) {
                criteriaValues.add("contains(attributes." + expressionAttrName + ", :" + expressionParameter + i + ')');

                val attributeValue = digestIdentifier(queryValues.get(i).toString());
                expressionValues.put(':' + expressionParameter + i, AttributeValue.builder().s(attributeValue).build());
            }
            if (!criteriaValues.isEmpty()) {
                filterExpressions.add('(' + String.join(" OR ", criteriaValues) + ')');
                expressionAttrNames.put(expressionAttrName, digestIdentifier(key));
            }
        });
        val expression = String.join(" AND ", filterExpressions);
        val prefix = dbTableService.getTicketCatalog().findTicketDefinition(TicketGrantingTicket.class)
            .orElseThrow()
            .getPrefix();
        expressionValues.put(":key", AttributeValue.builder().s(prefix).build());
        return dbTableService.getSessionsWithAttributes(expression, expressionAttrNames, expressionValues)
            .map(this::decodeTicket)
            .filter(Objects::nonNull);
    }

    @Override
    public Stream<? extends Ticket> getTicketsFor(final Service service) {
        return dbTableService.getTicketsFor(service)
            .map(this::decodeTicket)
            .filter(Objects::nonNull);
    }

    @Override
    public long countTicketsFor(final Service service) {
        return dbTableService.getTicketCatalog()
            .findAll()
            .stream()
            .mapToLong(ticketDefinition -> dbTableService.countTicketsFor(ticketDefinition.getProperties().getStorageName(), service))
            .sum();
    }

    @Override
    public List<? extends Ticket> addTicket(final Stream<? extends Ticket> toSave) {
        val initialList = toSave.toList();
        val toPut = initialList.stream().map(Unchecked.function(this::toTicketPayload));
        dbTableService.put(toPut);
        return initialList;
    }

    @Override
    public Ticket addSingleTicket(final Ticket ticket) {
        FunctionUtils.doAndHandle(_ -> {
            LOGGER.debug("Adding ticket [{}] with ttl [{}s]", ticket.getId(),
                ticket.getExpirationPolicy().getTimeToLive());
            dbTableService.put(toTicketPayload(ticket));
        });
        return ticket;
    }

    @Override
    public Ticket getTicket(final String ticketId, final Predicate<Ticket> predicate) {
        val encTicketId = digestIdentifier(ticketId);
        if (StringUtils.isBlank(encTicketId)) {
            return null;
        }
        LOGGER.debug("Retrieving ticket [{}]", ticketId);
        val ticket = dbTableService.get(ticketId, encTicketId);
        val decodedTicket = decodeTicket(ticket);
        if (decodedTicket != null && predicate.test(decodedTicket)) {
            return decodedTicket;
        }
        return null;
    }

    @Override
    public long deleteAll() {
        return dbTableService.deleteAll();
    }

    @Override
    public Collection<? extends Ticket> getTickets() {
        return decodeTickets(dbTableService.getAll());
    }

    @Override
    public Stream<? extends Ticket> stream(final TicketRegistryStreamCriteria criteria) {
        return dbTableService
            .stream()
            .skip(criteria.getFrom())
            .limit(criteria.getCount())
            .map(this::decodeTicket);
    }

    @Override
    public Ticket updateTicket(final Ticket ticket) throws Exception {
        addTicket(ticket);
        return ticket;
    }

    @Override
    public long deleteSingleTicket(final Ticket ticketToDelete) {
        return deleteSingleTicket(ticketToDelete.getId());
    }

    @Override
    public long deleteSingleTicket(final String ticketId) {
        return dbTableService.delete(ticketId, digestIdentifier(ticketId)) ? 1 : 0;
    }

    @Override
    public long deleteTicketsFor(final String principalId) {
        return dbTableService.deleteTicketsFor(digestPrincipalIdentifier(principalId));
    }

    /**
     * Count the tickets of each type through the prefix index of its table, without reading any ticket.
     *
     * @return the number of tickets per prefix
     */
    @Override
    public Map<String, Long> countTicketsByType() {
        val counts = new TreeMap<String, Long>();
        ticketCatalog.findAll().forEach(definition -> {
            val count = dbTableService.countTickets(definition);
            if (count > 0) {
                counts.put(definition.getPrefix(), count);
            }
        });
        return counts;
    }

    @Override
    public long sessionCount() {
        return dbTableService.countTickets(TicketGrantingTicket.class, TicketGrantingTicket.PREFIX);
    }

    @Override
    public long serviceTicketCount() {
        return dbTableService.countTickets(ServiceTicket.class, ServiceTicket.PREFIX);
    }

    /**
     * Find the tickets of a type, decoded or as they are stored. A ticket asked for by id is read and decoded to match
     * its principal and expiration; otherwise the indexes of the table only return items whose expiration attribute has
     * not passed, as the database removes expired items only some time later. That attribute holds the earliest time the
     * ticket expires, idle expiration included, so an encoded ticket, which cannot tell whether it expired, is left out
     * once it has; decoded tickets are also checked against their own expiration policy and, since the principal index
     * holds the principal in lower case, against the principal again, exactly when the criteria ask for it, and the
     * number of tickets asked for is counted among those that remain.
     *
     * @param criteria the criteria
     * @return the tickets
     */
    @Override
    public List<? extends Serializable> query(final TicketRegistryQueryCriteria criteria) {
        if (StringUtils.isNotBlank(criteria.getId())) {
            val ticket = dbTableService.get(criteria.getId(), digestIdentifier(criteria.getId()));
            if (ticket == null) {
                return List.of();
            }
            val decodedTicket = decodeTicket(ticket);
            if ((decodedTicket != null && decodedTicket.isExpired()) || !criteria.matchesPrincipal(decodedTicket)) {
                return List.of();
            }
            return Optional.ofNullable(criteria.isDecode() ? decodedTicket : ticket)
                .filter(Objects::nonNull)
                .map(List::of)
                .orElseGet(List::of);
        }
        try (val tickets = dbTableService.query(criteria.withPrincipal(digestPrincipalIdentifier(criteria.getPrincipal())))) {
            return tickets
                .map(ticket -> criteria.isDecode() ? decodeTicket(ticket) : ticket)
                .filter(Objects::nonNull)
                .filter(ticket -> !ticket.isExpired())
                .filter(ticket -> !criteria.isDecode() || criteria.matchesPrincipal(ticket))
                .limit(criteria.getCount() > 0 ? criteria.getCount() : Long.MAX_VALUE)
                .collect(Collectors.toList());
        }
    }

    private DynamoDbTicketRegistryFacilitator.TicketPayload toTicketPayload(final Ticket ticket) throws Exception {
        val encTicket = encodeTicket(ticket);
        val principal = digestPrincipalIdentifier(getPrincipalIdFrom(ticket));
        return DynamoDbTicketRegistryFacilitator.TicketPayload
            .builder()
            .originalTicket(ticket)
            .encodedTicket(encTicket)
            .principal(principal)
            .attributes(collectAndDigestTicketAttributes(ticket))
            .service(ticket instanceof final ServiceAwareTicket sat && Objects.nonNull(sat.getService()) ? sat.getService().getId() : StringUtils.EMPTY)
            .build();
    }
}
