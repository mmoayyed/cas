package org.apereo.cas.ticket.registry;

import module java.base;
import org.apereo.cas.authentication.principal.Principal;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.monitor.Monitorable;
import org.apereo.cas.redis.core.CasRedisTemplate;
import org.apereo.cas.redis.core.RedisModulesOperations;
import org.apereo.cas.ticket.AuthenticationAwareTicket;
import org.apereo.cas.ticket.ExpirationPolicy;
import org.apereo.cas.ticket.IdleExpirationPolicy;
import org.apereo.cas.ticket.ServiceAwareTicket;
import org.apereo.cas.ticket.ServiceTicket;
import org.apereo.cas.ticket.Ticket;
import org.apereo.cas.ticket.TicketCatalog;
import org.apereo.cas.ticket.TicketDefinition;
import org.apereo.cas.ticket.TicketGrantingTicket;
import org.apereo.cas.ticket.UniqueTicketIdGenerator;
import org.apereo.cas.ticket.expiration.BaseDelegatingExpirationPolicy;
import org.apereo.cas.ticket.registry.key.RedisKeyGenerator;
import org.apereo.cas.ticket.registry.key.RedisKeyGeneratorFactory;
import org.apereo.cas.ticket.registry.pub.RedisTicketRegistryMessagePublisher;
import org.apereo.cas.ticket.serialization.TicketSerializationManager;
import org.apereo.cas.util.CompressionUtils;
import org.apereo.cas.util.crypto.CipherExecutor;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.util.thread.Cleanable;
import com.github.benmanes.caffeine.cache.Cache;
import com.google.common.collect.Iterators;
import io.lettuce.core.ExpireArgs;
import io.lettuce.core.KeyValue;
import io.lettuce.core.LettuceFutures;
import io.lettuce.core.Range;
import io.lettuce.core.RedisCommandTimeoutException;
import io.lettuce.core.RedisFuture;
import io.lettuce.core.ZRange;
import io.lettuce.core.cluster.api.async.RedisClusterAsyncCommands;
import lombok.Data;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.BooleanUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.hjson.JsonValue;
import org.hjson.Stringify;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;

/**
 * Key-value ticket registry implementation that stores tickets in redis.
 *
 * @author Misagh Moayyed
 * @author Jerome Leleu
 * @since 5.1.0
 */
@Slf4j
@Monitorable
@Getter
@SuppressWarnings("LongDoubleConversion")
public class RedisTicketRegistry extends AbstractTicketRegistry implements Cleanable {

    private static final String SEARCH_INDEX_NAME = RedisTicketDocument.class.getSimpleName() + "TagIndex";

    private static final String LEGACY_SEARCH_INDEX_NAME = RedisTicketDocument.class.getSimpleName() + "Index";

    private static final String SEARCH_TAG_SEPARATOR = String.valueOf((char) 0x1F);

    private static final String SEARCH_RESULT_KEY = "__key";

    /**
     * The attributes of single sign-on sessions that the search index holds: the session identifiers that delegated
     * single logout finds sessions by, the {@code sid} of an OpenID Connect provider and the {@code sessionindex} of a
     * SAML2 identity provider. Indexing every attribute value made each session several times larger in Redis and its
     * index for lookups that nothing else makes; a lookup by any other attribute reads every session instead.
     */
    private static final Set<String> SEARCHABLE_ATTRIBUTE_NAMES = Set.of("sid", "sessionindex");

    private static final byte[][] TICKET_READ_FIELDS = {
        toBytes(RedisTicketDocument.FIELD_NAME_BODY), toBytes(RedisTicketDocument.FIELD_NAME_TYPE)};

    private static final Duration DEFAULT_COMMAND_TIMEOUT = Duration.ofSeconds(60);

    private static final int READ_BATCH_SIZE = 1000;

    private static final int DEDICATED_READ_SIZE = 100;

    private static final long COUNT_SCAN_SIZE = 10_000L;

    private final CasRedisTemplates casRedisTemplates;

    private final ObjectProvider<Cache<String, Ticket>> ticketCache;

    private final ObjectProvider<RedisTicketRegistryMessagePublisher> messagePublisher;

    private final Optional<RedisModulesOperations> redisModulesOperations;

    private final RedisKeyGeneratorFactory redisKeyGeneratorFactory;

    private final CasConfigurationProperties casProperties;

    public RedisTicketRegistry(final CipherExecutor cipherExecutor,
                               final TicketSerializationManager ticketSerializationManager,
                               final TicketCatalog ticketCatalog,
                               final ConfigurableApplicationContext applicationContext,
                               final CasRedisTemplates casRedisTemplates,
                               final ObjectProvider<Cache<String, Ticket>> ticketCache,
                               final ObjectProvider<RedisTicketRegistryMessagePublisher> messagePublisher,
                               final Optional<RedisModulesOperations> redisModulesOperations,
                               final RedisKeyGeneratorFactory redisKeyGeneratorFactory,
                               final CasConfigurationProperties casProperties) {
        super(cipherExecutor, ticketSerializationManager, ticketCatalog, applicationContext);
        this.casRedisTemplates = casRedisTemplates;
        this.ticketCache = ticketCache;
        this.messagePublisher = messagePublisher;
        this.redisModulesOperations = redisModulesOperations;
        this.redisKeyGeneratorFactory = redisKeyGeneratorFactory;
        this.casProperties = casProperties;
        createIndexesIfNecessary();
    }

    /**
     * Digest principal ids, service ids and attribute names and values when tickets are encrypted, as the URL-safe Base64
     * of their SHA-256 digest, a third of the length of the hexadecimal SHA-512 digest, since each is kept in Redis keys,
     * sorted set members or search index tags; without encryption they are kept as they are. Ticket ids are always
     * digested, whether tickets are encrypted or not, by {@link RedisKeyGenerator#digest(String)}.
     *
     * @param identifier the identifier
     * @return the digested identifier, or the identifier itself when tickets are not encrypted or it is blank
     */
    @Override
    public String digestIdentifier(final String identifier) {
        return StringUtils.isBlank(identifier) || !isCipherExecutorEnabled() ? identifier : RedisKeyGenerator.digest(identifier);
    }

    /**
     * Remove every ticket, every principal's sessions and every principal's ticket index.
     * Sessions are kept under {@code CAS_PRINCIPAL:<principal>}, a key of two parts that the three-part
     * pattern of the principal key generator does not match, so they are matched by id instead.
     *
     * @return the number of removed tickets
     */
    @Override
    public long deleteAll() {
        val count = deleteKeysMatching(redisKeyGeneratorFactory.getRedisKeyGenerator(Ticket.class.getName()).orElseThrow().forEverything());
        deleteKeysMatching(redisKeyGeneratorFactory.getRedisKeyGenerator(Principal.class.getName()).orElseThrow().forId("*"));
        deleteKeysMatching(RedisKeyGenerator.forPrincipalTickets("*"));
        clean();
        return count;
    }

    /**
     * Unlink every key that matches the pattern, a thousand keys per scan call and per batch, on a dedicated connection.
     *
     * @param keyPattern the key pattern
     * @return the number of unlinked keys
     */
    private long deleteKeysMatching(final String keyPattern) {
        var deleted = 0L;
        try (val keys = scanKeys(keyPattern, READ_BATCH_SIZE)) {
            val batches = Iterators.partition(keys.iterator(), READ_BATCH_SIZE);
            while (batches.hasNext()) {
                val chunk = batches.next().stream().map(RedisTicketRegistry::toBytes).toArray(byte[][]::new);
                deleted += toCount(executeBatch(commands -> List.<RedisFuture<?>>of(commands.unlink(chunk)), true));
            }
        }
        return deleted;
    }

    /**
     * Remove the ticket, its entries in the principal's ticket index and sessions, and announce the removal to other
     * nodes, all in one batch.
     *
     * @param ticket the ticket
     * @return the number of removed tickets
     */
    @Override
    public long deleteSingleTicket(final Ticket ticket) {
        val redisKeyGenerator = redisKeyGeneratorFactory.getRedisKeyGenerator(ticket.getPrefix()).orElseThrow();
        val redisTicketsKey = redisKeyGenerator.forPrefixAndId(ticket.getPrefix(), RedisKeyGenerator.digest(ticket.getId()));
        val toDelete = new RedisTicketToDelete(redisTicketsKey, redisKeyGenerator.rawKey(redisTicketsKey));
        return deleteTickets(List.of(toDelete), digestPrincipalOf(ticket));
    }

    /*
     * Removes a ticket known only by its id, such as a service ticket at validation, without reading it, so its
     * principal is not known and its entry in the principal's ticket index stays until it expires there.
     * A ticket-granting ticket is always removed through deleteSingleTicket(Ticket).
     */
    @Override
    public long deleteSingleTicket(final String ticketId) {
        val definition = ticketCatalog.find(ticketId);
        if (definition == null) {
            return 0;
        }
        val redisKeyGenerator = redisKeyGeneratorFactory.getRedisKeyGenerator(definition.getPrefix()).orElseThrow();
        val redisTicketsKey = redisKeyGenerator.forPrefixAndId(definition.getPrefix(), RedisKeyGenerator.digest(ticketId));
        return deleteTickets(List.of(new RedisTicketToDelete(redisTicketsKey, redisKeyGenerator.rawKey(redisTicketsKey))), null);
    }

    /**
     * Remove all service tickets listed by the ticket-granting ticket in one batch with one message to other nodes,
     * instead of a round trip and a message for each service ticket. They are issued for the principal of the
     * ticket-granting ticket, so they leave that principal's ticket index in the same batch.
     *
     * @param ticket the ticket-granting ticket
     * @return the number of removed tickets
     */
    @Override
    protected int deleteServiceTickets(final TicketGrantingTicket ticket) {
        val services = ticket.getServices();
        if (services == null || services.isEmpty()) {
            return 0;
        }
        val toDelete = services.keySet()
            .stream()
            .map(ticketId -> Optional.ofNullable(ticketCatalog.find(ticketId))
                .flatMap(definition -> redisKeyGeneratorFactory.getRedisKeyGenerator(definition.getPrefix())
                    .map(generator -> {
                        val redisKey = generator.forPrefixAndId(definition.getPrefix(), RedisKeyGenerator.digest(ticketId));
                        return new RedisTicketToDelete(redisKey, generator.rawKey(redisKey));
                    })))
            .flatMap(Optional::stream)
            .toList();
        return Math.toIntExact(deleteTickets(toDelete, digestPrincipalOf(ticket)));
    }

    @Override
    public Ticket addSingleTicket(final Ticket ticket) {
        LOGGER.debug("Adding ticket [{}]", ticket);
        addOrUpdateTicket(ticket, false);
        return ticket;
    }

    @Override
    public Ticket updateTicket(final Ticket ticket) {
        FunctionUtils.doIfNotNull(ticket, _ -> {
            LOGGER.debug("Updating ticket [{}]", ticket);
            addOrUpdateTicket(ticket, true);
        });
        return ticket;
    }

    @Override
    public Ticket getTicket(final String ticketId, final Predicate<Ticket> predicate) {
        return FunctionUtils.doAndHandle(() -> {
            val ticketPrefix = StringUtils.substring(ticketId, 0, ticketId.indexOf(UniqueTicketIdGenerator.SEPARATOR));
            val redisKeyGenerator = redisKeyGeneratorFactory.getRedisKeyGenerator(ticketPrefix).orElseThrow();
            val redisTicketsKey = redisKeyGenerator.forPrefixAndId(ticketPrefix, RedisKeyGenerator.digest(ticketId));
            return getTicketFromRedis(predicate, redisTicketsKey, redisKeyGenerator);
        });
    }

    @Override
    public Collection<? extends Ticket> getTickets() {
        try (val ticketsStream = stream()) {
            return ticketsStream.collect(Collectors.toSet());
        }
    }

    /**
     * Read the tickets a page at a time. A request for the tickets whose expiration has already passed, such as the expiry
     * candidates the ticket registry cleaner asks for on most runs, finds none: Redis removes a ticket once the expiration
     * it was written with, which follows the ticket's expiration policy, has passed, so such a request reads nothing instead
     * of the whole registry. Tickets that expire for other reasons, such as running out of uses, are found by the cleaner's
     * periodic reads of every ticket. A request for tickets that expire at some later instant reads every ticket, as
     * registries that keep no expiration of their own may, and the caller still checks each ticket for expiration.
     *
     * @param criteria the criteria
     * @return the tickets
     */
    @Override
    public Stream<? extends Ticket> stream(final TicketRegistryStreamCriteria criteria) {
        val expiringBefore = criteria.getExpiringBefore();
        if (expiringBefore != null && !expiringBefore.isAfter(ZonedDateTime.now(Clock.systemUTC()))) {
            LOGGER.trace("Redis removes tickets once they expire; there are no tickets that expired before [{}]", expiringBefore);
            return Stream.empty();
        }
        return readTickets(fetchKeysForTickets().skip(criteria.getFrom()).limit(criteria.getCount()));
    }


    /**
     * Find the tickets issued for the service by its exact id in the search index, reading only the fields
     * needed to rebuild each ticket; without the search index, every ticket is read.
     *
     * @param service the service
     * @return the tickets issued for the service that have not expired
     */
    @Override
    public Stream<? extends Ticket> getTicketsFor(final Service service) {
        if (StringUtils.isBlank(service.getId())) {
            return Stream.empty();
        }
        return redisModulesOperations
            .map(operations -> searchTickets(operations, toServiceQuery(service))
                .filter(ticket -> !ticket.isExpired())
                .filter(ticket -> isTicketForService(ticket, service)))
            .orElseGet(() -> (Stream<Ticket>) super.getTicketsFor(service));
    }

    /**
     * Read the principal's sessions, the keys of its ticket-granting tickets scored by their expiration, a thousand
     * live sessions at a time, and read the tickets in batches of the same size. The sessions are kept under the
     * principal id regardless of case, so that counting and removing them matches every spelling of it, while the
     * sessions handed out here are those of the principal id exactly, as the default registry returns them: a session
     * carries its ticket-granting ticket, and listing it for another principal whose id only differs in case, such
     * as on the account profile page, would disclose it.
     *
     * @param principalId the principal id
     * @return the ticket-granting tickets of the principal that have not expired
     */
    @Override
    public Stream<? extends Ticket> getSessionsFor(final String principalId) {
        return Optional.ofNullable(toPrincipalKey(principalId))
            .flatMap(this::toSessionsKey)
            .map(sessionsKey -> {
                val keys = liveMembersOf(sessionsKey).filter(this::isTicketGrantingTicketKey);
                return readTickets(keys).filter(ticket -> !ticket.isExpired()
                    && ticket instanceof final AuthenticationAwareTicket aat && aat.getAuthentication() != null
                    && Strings.CS.equals(aat.getAuthentication().getPrincipal().getId(), principalId));
            })
            .orElseGet(Stream::empty);
    }

    /**
     * The ticket keys of a sorted set of ticket keys scored by their expiration, such as a principal's sessions or
     * ticket index, whose tickets have not expired, read a thousand at a time as the stream is consumed.
     *
     * @param sortedSetKey the key of the sorted set
     * @return the ticket keys
     */
    private Stream<String> liveMembersOf(final String sortedSetKey) {
        val now = Instant.now(Clock.systemUTC()).getEpochSecond();
        return Stream.iterate(readLiveMembers(sortedSetKey, now, 0),
                page -> !page.keys().isEmpty(),
                page -> page.keys().size() < READ_BATCH_SIZE
                    ? new MembersPage(page.offset(), List.of())
                    : readLiveMembers(sortedSetKey, now, page.offset() + READ_BATCH_SIZE))
            .flatMap(page -> page.keys().stream());
    }

    private MembersPage readLiveMembers(final String sortedSetKey, final long now, final long offset) {
        val range = ZRange.byScore(fromScore(now)).limit(offset, READ_BATCH_SIZE);
        val replies = executeBatch(commands -> List.<RedisFuture<?>>of(commands.zrange(toBytes(sortedSetKey), range)));
        val members = (List<byte[]>) replies.getFirst();
        return new MembersPage(offset, members.stream().map(member -> new String(member, StandardCharsets.UTF_8)).toList());
    }

    /**
     * Delete all tickets of a principal by reading the principal's ticket index, which every ticket write
     * keeps current, so the cost depends only on the number of tickets issued to that principal and not on
     * the size of the registry. The index is read a thousand members at a time, and each thousand tickets are
     * unlinked together with the removal of their members from the index, so a principal with a very large
     * number of tickets, such as a client issued many access tokens, never has its whole index read at once,
     * and a ticket written for the same principal while this runs remains indexed. The ticket-granting tickets
     * among them leave the principal's sessions in the same batches.
     *
     * @param principalId the principal id
     * @return the number of deleted tickets
     */
    @Override
    public long deleteTicketsFor(final String principalId) {
        val principal = toPrincipalKey(principalId);
        if (principal == null) {
            return 0;
        }
        val indexKey = RedisKeyGenerator.forPrincipalTickets(principal);
        var deleted = 0L;
        var members = readPrincipalTicketIndex(indexKey);
        while (!members.isEmpty()) {
            val toDelete = members
                .stream()
                .map(redisKey -> {
                    val compositeKey = RedisKeyGenerator.parse(redisKey);
                    val redisKeyGenerator = redisKeyGeneratorFactory.getRedisKeyGenerator(compositeKey.getPrefix()).orElseThrow();
                    return new RedisTicketToDelete(redisKey, redisKeyGenerator.rawKey(redisKey));
                })
                .toList();
            deleted += deleteTickets(toDelete, principal);
            members = members.size() < READ_BATCH_SIZE ? List.of() : readPrincipalTicketIndex(indexKey);
        }
        return deleted;
    }

    private List<String> readPrincipalTicketIndex(final String indexKey) {
        val members = casRedisTemplates.getTicketsRedisTemplate().execute((RedisCallback<Set<byte[]>>)
            connection -> connection.zSetCommands().zRange(toBytes(indexKey), 0, READ_BATCH_SIZE - 1));
        return Optional.ofNullable(members)
            .stream()
            .flatMap(Set::stream)
            .map(member -> new String(member, StandardCharsets.UTF_8))
            .toList();
    }

    /**
     * Unlink the given tickets in chunks of a thousand. Each chunk is one batch that also removes the tickets from
     * the ticket index and the sessions of the principal they were read for, if any, and announces all of them to
     * other nodes in one message.
     *
     * @param toDelete  the tickets to delete
     * @param principal the digested principal whose ticket index the tickets were read from, if any
     * @return the number of deleted tickets
     */
    private long deleteTickets(final List<RedisTicketToDelete> toDelete, final @Nullable String principal) {
        val indexKey = principal != null ? toBytes(RedisKeyGenerator.forPrincipalTickets(principal)) : null;
        val sessionsKey = Optional.ofNullable(principal).flatMap(this::toSessionsKey).map(RedisTicketRegistry::toBytes).orElse(null);
        val delChunk = 1000;
        var deleted = 0L;
        for (var i = 0; i < toDelete.size(); i += delChunk) {
            val ticketChunk = toDelete.subList(i, Math.min(i + delChunk, toDelete.size()));
            val chunk = ticketChunk
                .stream()
                .map(ticket -> toBytes(ticket.redisKey()))
                .toArray(byte[][]::new);
            val cacheKeys = ticketChunk.stream().map(RedisTicketToDelete::cacheKey).toList();
            val sessions = sessionsKey != null ? toTicketGrantingTicketKeys(ticketChunk) : new byte[0][];
            val replies = executeBatch(commands -> {
                val futures = new ArrayList<RedisFuture<?>>();
                futures.add(commands.unlink(chunk));
                if (indexKey != null) {
                    futures.add(commands.zrem(indexKey, chunk));
                }
                if (sessionsKey != null && sessions.length > 0) {
                    futures.add(commands.zrem(sessionsKey, sessions));
                }
                publishInvalidation(commands, futures, cacheKeys);
                return futures;
            });
            deleted += toCount(replies);
            ticketCache.ifAvailable(cache -> cache.invalidateAll(cacheKeys));
        }
        return deleted;
    }

    private byte[][] toTicketGrantingTicketKeys(final List<RedisTicketToDelete> tickets) {
        return tickets
            .stream()
            .map(RedisTicketToDelete::redisKey)
            .filter(this::isTicketGrantingTicketKey)
            .map(RedisTicketRegistry::toBytes)
            .toArray(byte[][]::new);
    }

    private boolean isTicketGrantingTicketKey(final String redisKey) {
        return redisKeyGeneratorFactory.getRedisKeyGenerator(TicketGrantingTicket.PREFIX)
            .map(generator -> redisKey.startsWith(generator.forPrefixAndId(TicketGrantingTicket.PREFIX, StringUtils.EMPTY) + ':'))
            .orElse(Boolean.FALSE);
    }

    /**
     * Count the principal's sessions that have not expired by their score, without changing the sessions.
     *
     * @param principalId the principal id
     * @return the number of live sessions
     */
    @Override
    public long countSessionsFor(final String principalId) {
        return Optional.ofNullable(toPrincipalKey(principalId))
            .flatMap(this::toSessionsKey)
            .map(sessionsKey -> {
                val now = Instant.now(Clock.systemUTC()).getEpochSecond();
                return toCount(executeBatch(commands -> List.<RedisFuture<?>>of(commands.zcount(toBytes(sessionsKey), fromScore(now)))));
            })
            .orElse(0L);
    }

    @Override
    public long sessionCount() {
        return countTicketsWithPrefix(TicketGrantingTicket.PREFIX);
    }

    @Override
    public long serviceTicketCount() {
        return countTicketsWithPrefix(ServiceTicket.PREFIX);
    }

    /**
     * Find the ticket-granting tickets that carry any of the attribute values through the search index, where each
     * value is a tag of its own, and read only the fields needed to rebuild each ticket. The index holds only the
     * attributes delegated single logout finds sessions by; a lookup by any other attribute, or without the search
     * index, reads every ticket.
     *
     * @param queryAttributes the attribute names and the values to look for
     * @return the ticket-granting tickets that carry any of the values and have not expired
     */
    @Override
    public Stream<? extends Ticket> getSessionsWithAttributes(final Map<String, List<Object>> queryAttributes) {
        return redisModulesOperations
            .filter(_ -> SEARCHABLE_ATTRIBUTE_NAMES.containsAll(queryAttributes.keySet()))
            .map(operations -> {
                val tags = queryAttributes.entrySet()
                    .stream()
                    .flatMap(entry -> entry.getValue()
                        .stream()
                        .filter(Objects::nonNull)
                        .map(value -> toAttributeTag(digestIdentifier(entry.getKey()), digestIdentifier(value.toString()))))
                    .toList();
                if (tags.isEmpty()) {
                    return Stream.<Ticket>empty();
                }
                val query = toTagQuery(RedisTicketDocument.FIELD_NAME_ATTRIBUTES, tags)
                    + ' ' + toTagQuery(RedisTicketDocument.FIELD_NAME_PREFIX, List.of(TicketGrantingTicket.PREFIX));
                return searchTickets(operations, query).filter(ticket -> !ticket.isExpired());
            })
            .orElseGet(() -> (Stream<Ticket>) super.getSessionsWithAttributes(queryAttributes));
    }

    /**
     * Count the tickets issued for the service through the search index, which answers with a total without reading
     * the tickets; without the search index, every ticket is read. A ticket that has expired is counted until Redis
     * removes it, which happens when it expires since its Redis expiration follows its expiration policy.
     *
     * @param service the service
     * @return the number of tickets issued for the service
     */
    @Override
    public long countTicketsFor(final Service service) {
        if (StringUtils.isBlank(service.getId())) {
            return 0;
        }
        return redisModulesOperations
            .map(operations -> operations.count(SEARCH_INDEX_NAME, toServiceQuery(service)))
            .orElseGet(() -> super.countTicketsFor(service));
    }

    /**
     * Count every ticket from the statistics of the search index when it is available, which answer in constant time
     * however many tickets the registry holds; otherwise count the keys of the tickets with a scan that walks ten
     * thousand keys per call.
     *
     * @return the number of tickets
     */
    @Override
    public long countTickets() {
        return redisModulesOperations
            .map(command -> command.countDocuments(SEARCH_INDEX_NAME))
            .orElseGet(() -> countKeys(redisKeyGeneratorFactory.getRedisKeyGenerator(Ticket.class.getName()).orElseThrow().forEverything()));
    }

    /**
     * Count the tickets of a type through the search index when it is available, which answers with a total
     * without listing the tickets; otherwise count their keys with a scan that walks ten thousand keys per call.
     *
     * @param prefix the ticket prefix
     * @return the number of tickets
     */
    private long countTicketsWithPrefix(final String prefix) {
        return redisModulesOperations
            .map(command -> command.count(SEARCH_INDEX_NAME, toTagQuery(RedisTicketDocument.FIELD_NAME_PREFIX, List.of(prefix))))
            .orElseGet(() -> countKeys(redisKeyGeneratorFactory.getRedisKeyGenerator(prefix).orElseThrow().forPrefixAndId(prefix, "*")));
    }

    private long countKeys(final String keyPattern) {
        try (val keys = scanKeys(keyPattern, COUNT_SCAN_SIZE)) {
            return keys.count();
        }
    }

    /**
     * Find the tickets of a type, decoded, or else as the keys that store them. With a principal and no id, the keys come
     * from the principal's ticket index, which matches the principal regardless of case; decoded tickets are matched
     * against it again, exactly when the criteria ask for it. With an id, the ticket of that id
     * is the answer, and with a principal as well it must be indexed for that principal. Keys listed by the search index
     * or a scan are checked a batch at a time to exist, since a key whose time to live has passed counts as gone while
     * the index may still list it, and the number of tickets asked for is counted among the tickets or keys that remain.
     *
     * @param queryCriteria the query criteria
     * @return the tickets, or the keys of the tickets
     */
    @Override
    public List<? extends Serializable> query(final TicketRegistryQueryCriteria queryCriteria) {
        val redisKeyGenerator = redisKeyGeneratorFactory.getRedisKeyGenerator(queryCriteria.getType()).orElseThrow();
        if (StringUtils.isNotBlank(queryCriteria.getPrincipal()) && StringUtils.isBlank(queryCriteria.getId())) {
            return queryCriteria.isDecode()
                ? queryTicketsOfPrincipal(queryCriteria, redisKeyGenerator)
                : queryTicketKeysOfPrincipal(queryCriteria, redisKeyGenerator);
        }
        val keys = StringUtils.isNotBlank(queryCriteria.getId())
            ? Stream.of(redisKeyGenerator.forPrefixAndId(queryCriteria.getType(), RedisKeyGenerator.digest(queryCriteria.getId())))
            : keysOfType(queryCriteria.getType(), redisKeyGenerator);
        val limit = queryCriteria.getCount() > 0 ? queryCriteria.getCount() : Long.MAX_VALUE;

        if (queryCriteria.isDecode()) {
            try (val tickets = readTickets(keys)) {
                return tickets
                    .filter(queryCriteria::matchesPrincipal)
                    .filter(ticket -> !ticket.isExpired())
                    .limit(limit)
                    .collect(Collectors.toList());
            }
        }
        try (keys) {
            if (StringUtils.isBlank(queryCriteria.getId())) {
                val batches = Iterators.partition(keys.iterator(), READ_BATCH_SIZE);
                return StreamSupport.stream(Spliterators.spliteratorUnknownSize(batches, Spliterator.ORDERED), false)
                    .flatMap(this::existingKeys)
                    .limit(limit)
                    .collect(Collectors.toList());
            }
            return StringUtils.isBlank(queryCriteria.getPrincipal())
                ? keys.filter(key -> BooleanUtils.isTrue(casRedisTemplates.getTicketsRedisTemplate().hasKey(key))).collect(Collectors.toList())
                : keys.filter(key -> isLiveTicketOfPrincipal(key, toPrincipalKey(queryCriteria.getPrincipal()))).collect(Collectors.toList());
        }
    }

    /**
     * The keys of the tickets of a type, read a thousand at a time as the stream is consumed: from the search index when it
     * is available, which lists the documents of that type alone, so that the tickets of other types are never walked;
     * otherwise from a scan of the keyspace that matches the keys of the type.
     *
     * @param type              the ticket prefix
     * @param redisKeyGenerator the key generator of the ticket type
     * @return the keys of the tickets of the type
     */
    private Stream<String> keysOfType(final String type, final RedisKeyGenerator redisKeyGenerator) {
        return redisModulesOperations
            .map(operations -> searchKeys(operations, toTagQuery(RedisTicketDocument.FIELD_NAME_PREFIX, List.of(type))))
            .orElseGet(() -> scanKeys(redisKeyGenerator.forPrefixAndId(type, "*"), READ_BATCH_SIZE));
    }

    /**
     * Find the tickets of a type that belong to a principal from the principal's ticket index, which lists the key of
     * every ticket issued to the principal, so that the tickets of other principals are never read; the number of
     * tickets asked for is counted among the tickets that match.
     *
     * @param queryCriteria     the query criteria
     * @param redisKeyGenerator the key generator of the ticket type
     * @return the tickets
     */
    private List<? extends Serializable> queryTicketsOfPrincipal(final TicketRegistryQueryCriteria queryCriteria,
                                                                 final RedisKeyGenerator redisKeyGenerator) {
        val principal = toPrincipalKey(queryCriteria.getPrincipal());
        if (principal == null) {
            return List.of();
        }
        try (val tickets = readTickets(ticketKeysOfPrincipal(principal, queryCriteria.getType(), redisKeyGenerator))) {
            return tickets
                .filter(queryCriteria::matchesPrincipal)
                .filter(ticket -> !ticket.isExpired())
                .limit(queryCriteria.getCount() > 0 ? queryCriteria.getCount() : Long.MAX_VALUE)
                .collect(Collectors.toList());
        }
    }

    /**
     * Find the keys of the tickets of a type that belong to a principal, undecoded, from the principal's ticket index, which
     * matches the principal regardless of case as the decoded tickets are matched. Members whose ticket is gone, such as
     * one removed by id alone, are left out, and the number of keys asked for is counted among those that remain.
     *
     * @param queryCriteria     the query criteria
     * @param redisKeyGenerator the key generator of the ticket type
     * @return the keys of the tickets
     */
    private List<String> queryTicketKeysOfPrincipal(final TicketRegistryQueryCriteria queryCriteria,
                                                    final RedisKeyGenerator redisKeyGenerator) {
        val principal = toPrincipalKey(queryCriteria.getPrincipal());
        if (principal == null) {
            return List.of();
        }
        val batches = Iterators.partition(ticketKeysOfPrincipal(principal, queryCriteria.getType(), redisKeyGenerator).iterator(), READ_BATCH_SIZE);
        return StreamSupport.stream(Spliterators.spliteratorUnknownSize(batches, Spliterator.ORDERED), false)
            .flatMap(this::existingKeys)
            .limit(queryCriteria.getCount() > 0 ? queryCriteria.getCount() : Long.MAX_VALUE)
            .collect(Collectors.toList());
    }

    private Stream<String> ticketKeysOfPrincipal(final String principal, final String type, final RedisKeyGenerator redisKeyGenerator) {
        val keyPrefix = redisKeyGenerator.forPrefixAndId(type, StringUtils.EMPTY) + ':';
        return liveMembersOf(RedisKeyGenerator.forPrincipalTickets(principal)).filter(redisKey -> redisKey.startsWith(keyPrefix));
    }

    private Stream<String> existingKeys(final List<String> redisKeys) {
        val replies = executeBatch(commands -> redisKeys.stream().<RedisFuture<?>>map(redisKey -> commands.exists(toBytes(redisKey))).toList(),
            redisKeys.size() > DEDICATED_READ_SIZE);
        return IntStream.range(0, replies.size())
            .filter(index -> replies.get(index) instanceof final Long count && count > 0)
            .mapToObj(redisKeys::get);
    }

    /**
     * Whether the ticket stored under the key exists and is indexed, unexpired, for the principal.
     *
     * @param redisKey  the redis key of the ticket
     * @param principal the principal key, as the principal's ticket index is named
     * @return true if the ticket belongs to the principal
     */
    private boolean isLiveTicketOfPrincipal(final String redisKey, final @Nullable String principal) {
        if (principal == null) {
            return false;
        }
        val now = Instant.now(Clock.systemUTC()).getEpochSecond();
        val replies = executeBatch(commands -> List.<RedisFuture<?>>of(
            commands.exists(toBytes(redisKey)),
            commands.zscore(toBytes(RedisKeyGenerator.forPrincipalTickets(principal)), toBytes(redisKey))));
        return toCount(replies) > 0 && replies.getLast() instanceof final Double score && score >= now;
    }

    /**
     * Count the tickets of each type the ticket catalog knows through the search index when it is available, one count
     * per type, without reading any ticket; otherwise group the keys of all tickets by type, with one scan that walks
     * ten thousand keys per call.
     *
     * @return the number of tickets per prefix
     */
    @Override
    public Map<String, Long> countTicketsByType() {
        if (isRedisSearchAvailable()) {
            return ticketCatalog.findAll()
                .stream()
                .map(TicketDefinition::getPrefix)
                .distinct()
                .map(prefix -> Map.entry(prefix, countTicketsWithPrefix(prefix)))
                .filter(entry -> entry.getValue() > 0)
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (first, _) -> first, TreeMap::new));
        }
        val redisKeyGenerator = redisKeyGeneratorFactory.getRedisKeyGenerator(Ticket.class.getName()).orElseThrow();
        try (val keys = scanKeys(redisKeyGenerator.forEverything(), COUNT_SCAN_SIZE)) {
            return keys
                .map(RedisTicketRegistry::ticketPrefixOf)
                .collect(Collectors.groupingBy(Function.identity(), TreeMap::new, Collectors.counting()));
        }
    }

    private static String ticketPrefixOf(final String redisKey) {
        try {
            return StringUtils.defaultIfBlank(RedisKeyGenerator.parse(redisKey).getPrefix(), "UNKNOWN");
        } catch (final IllegalArgumentException e) {
            LOGGER.trace("Ticket key [{}] has no prefix: [{}]", redisKey, e.getMessage());
            return "UNKNOWN";
        }
    }

    @Override
    public void clean() {
        ticketCache.ifAvailable(Cache::invalidateAll);
        messagePublisher.ifAvailable(RedisTicketRegistryMessagePublisher::deleteAll);
    }

    private Stream<String> fetchKeysForTickets() {
        val redisKeyGenerator = redisKeyGeneratorFactory.getRedisKeyGenerator(Ticket.class.getName()).orElseThrow();
        return scanKeys(redisKeyGenerator.forEverything(), READ_BATCH_SIZE);
    }

    /**
     * Scan the keys that match the pattern, asking Redis for the given number of keys per call. Keys are not
     * de-duplicated, which would hold every key of the registry in memory; a key that Redis returns twice
     * while its keyspace is being resized is read twice.
     *
     * @param keyPattern the key pattern
     * @param count      the number of keys per scan call
     * @return the keys
     */
    private Stream<String> scanKeys(final String keyPattern, final long count) {
        LOGGER.debug("Scanning keys for pattern [{}]", keyPattern);
        val options = ScanOptions.scanOptions().match(keyPattern).count(count).build();
        return casRedisTemplates.getTicketsRedisTemplate().scan(options).stream();
    }

    /**
     * Read the tickets stored under the given keys a thousand keys at a time. Tickets the local cache holds are taken
     * from it, and the rest of each thousand are fetched with one batch of commands, on a dedicated connection when there
     * are more than a hundred, so that reading a large registry does not hold up the commands of other requests on the
     * shared one while a few tickets, such as a user's sessions, need no connection from the pool; what is fetched is not
     * added to the cache, so that scanning the registry does not crowd out the tickets in active use.
     *
     * @param redisKeys the redis keys of the tickets
     * @return the decoded tickets that still exist
     */
    private Stream<Ticket> readTickets(final Stream<String> redisKeys) {
        val batches = Iterators.partition(redisKeys.iterator(), READ_BATCH_SIZE);
        return StreamSupport.stream(Spliterators.spliteratorUnknownSize(batches, Spliterator.ORDERED), false)
            .onClose(redisKeys::close)
            .flatMap(this::readTicketBatch);
    }

    private Stream<Ticket> readTicketBatch(final List<String> redisKeys) {
        val cache = ticketCache.getIfAvailable();
        val tickets = new Ticket[redisKeys.size()];
        val missing = new ArrayList<Integer>();
        IntStream.range(0, redisKeys.size()).forEach(index -> {
            val redisKey = redisKeys.get(index);
            val compositeKey = RedisKeyGenerator.parse(redisKey);
            val cacheKey = redisKeyGeneratorFactory.getRedisKeyGenerator(compositeKey.getPrefix()).orElseThrow().rawKey(redisKey);
            Optional.ofNullable(cache)
                .map(localCache -> localCache.getIfPresent(cacheKey))
                .ifPresentOrElse(ticket -> tickets[index] = ticket, () -> missing.add(index));
        });
        val replies = missing.isEmpty()
            ? List.of()
            : executeBatch(commands -> missing.stream().<RedisFuture<?>>map(index -> readTicketFields(commands, redisKeys.get(index))).toList(),
                missing.size() > DEDICATED_READ_SIZE);
        IntStream.range(0, replies.size()).forEach(reply -> {
            val index = missing.get(reply);
            tickets[index] = toTicket(redisKeys.get(index), (List<KeyValue<byte[], byte[]>>) replies.get(reply));
        });
        return Arrays.stream(tickets).filter(Objects::nonNull);
    }

    private static RedisFuture<List<KeyValue<byte[], byte[]>>> readTicketFields(final RedisClusterAsyncCommands<byte[], byte[]> commands,
                                                                               final String redisKey) {
        return commands.hmget(toBytes(redisKey), TICKET_READ_FIELDS);
    }

    /**
     * Rebuild the ticket from the body and type fields of its hash: a body with a type is the deflated JSON of
     * the ticket, and a body without one is the encrypted ticket, which only a registry that encrypts tickets can read.
     * A ticket that cannot be read, such as one encrypted with other keys, is skipped and left to expire, so that one
     * such ticket does not stop a read of many tickets, such as the ticket registry cleaner's.
     *
     * @param redisKey the redis key of the ticket
     * @param fields   the body and type fields, in that order, as read from the hash
     * @return the ticket, or null if the hash is gone or cannot be read by this registry
     */
    private @Nullable Ticket toTicket(final String redisKey, final List<KeyValue<byte[], byte[]>> fields) {
        val body = fields.getFirst();
        if (!body.hasValue()) {
            return null;
        }
        val type = fields.getLast();
        if (!type.hasValue() && !isCipherExecutorEnabled()) {
            LOGGER.debug("Ticket [{}] is encrypted, yet ticket encryption is not enabled; the ticket is ignored", redisKey);
            return null;
        }
        try {
            if (type.hasValue()) {
                val json = new String(CompressionUtils.inflate(body.getValue(), 0, false), StandardCharsets.UTF_8);
                return deserializeTicket(json, new String(type.getValue(), StandardCharsets.UTF_8));
            }
            return decodeAndDeserialize(body.getValue());
        } catch (final Exception e) {
            LOGGER.warn("Unable to read ticket [{}]; the ticket is ignored: [{}]", redisKey, e.getMessage());
            LOGGER.debug(e.getMessage(), e);
            return null;
        }
    }

    /**
     * Build the hash of the ticket. When tickets are encrypted, the body is the encrypted ticket as the cipher
     * produces it, the compressed serialized ticket signed and encrypted, kept as bytes rather than wrapped in the
     * JSON of an encoded ticket and encoded as text twice more; otherwise it is the deflated JSON of the ticket,
     * with its type, as bytes. The fields the search index matches on are only written when it is available, and the
     * attributes only for ticket-granting tickets, the only tickets looked up by attribute, so that the many service
     * tickets and tokens of a session neither repeat its attributes in Redis nor add them to the index; of those, only
     * the attributes that delegated single logout finds sessions by are written.
     *
     * @param ticket the ticket
     * @return the document
     */
    protected RedisTicketDocument buildTicketAsDocument(final Ticket ticket) {
        if (casProperties.getSlo().isDisabled() && ticket instanceof final TicketGrantingTicket tgt) {
            tgt.removeAllServices();
        }
        val document = RedisTicketDocument.builder();
        if (isCipherExecutorEnabled()) {
            document.body(serializeAndEncodeTicket(ticket));
        } else {
            val json = serializeTicket(ticket);
            if (StringUtils.isBlank(json)) {
                throw new IllegalArgumentException("Ticket %s cannot be serialized to JSON".formatted(ticket.getId()));
            }
            if (LOGGER.isTraceEnabled()) {
                LOGGER.trace("Serialized ticket into a JSON document as\n [{}]", JsonValue.readJSON(json).toString(Stringify.FORMATTED));
            }
            val body = CompressionUtils.deflate(json.getBytes(StandardCharsets.UTF_8), Deflater.DEFAULT_COMPRESSION, false);
            document.body(body).type(ticket.getClass().getName());
        }
        if (isRedisSearchAvailable()) {
            val service = ticket instanceof final ServiceAwareTicket sat && Objects.nonNull(sat.getService())
                ? toTag(digestIdentifier(sat.getService().getId()))
                : null;
            val attributes = TicketGrantingTicket.PREFIX.equals(ticket.getPrefix()) ? encodeTicketAttributes(ticket) : null;
            document.prefix(ticket.getPrefix()).service(service).attributes(attributes);
        }
        return document.build();
    }

    /**
     * Encode the searchable attributes of the ticket, from its authentication and its principal, as tags, one per
     * attribute value, each of the form {@code name=value} with the name and value digested when the registry encrypts
     * tickets. Only those attributes are read and digested, rather than every attribute of the session.
     *
     * @param ticket the ticket
     * @return the tags joined by the tag separator, or null when there are none
     */
    private @Nullable String encodeTicketAttributes(final Ticket ticket) {
        if (!(ticket instanceof final AuthenticationAwareTicket aat) || aat.getAuthentication() == null) {
            return null;
        }
        val authentication = aat.getAuthentication();
        val tags = SEARCHABLE_ATTRIBUTE_NAMES
            .stream()
            .flatMap(name -> Stream.of(authentication.getAttributes().get(name), authentication.getPrincipal().getAttributes().get(name))
                .filter(Objects::nonNull)
                .flatMap(List::stream)
                .filter(Objects::nonNull)
                .map(value -> toAttributeTag(digestIdentifier(name), digestIdentifier(value.toString()))))
            .filter(StringUtils::isNotBlank)
            .distinct()
            .collect(Collectors.joining(SEARCH_TAG_SEPARATOR));
        return StringUtils.defaultIfBlank(tags, null);
    }

    /**
     * Find the keys of the matching tickets through the search index, a thousand at a time, and read the tickets
     * the way every other bulk read does, taking cached copies first.
     *
     * @param operations the search operations
     * @param query      the query
     * @return the matching tickets that still exist
     */
    private Stream<Ticket> searchTickets(final RedisModulesOperations operations, final String query) {
        return readTickets(searchKeys(operations, query));
    }

    private static Stream<String> searchKeys(final RedisModulesOperations operations, final String query) {
        LOGGER.debug("Executing search query [{}]", query);
        return operations.search(SEARCH_INDEX_NAME, query, List.of(SEARCH_RESULT_KEY))
            .map(document -> document.get(SEARCH_RESULT_KEY))
            .filter(StringUtils::isNotBlank);
    }

    private String toServiceQuery(final Service service) {
        return toTagQuery(RedisTicketDocument.FIELD_NAME_SERVICE, List.of(digestIdentifier(service.getId())));
    }

    private static boolean isTicketForService(final Ticket ticket, final Service service) {
        return ticket instanceof final ServiceAwareTicket serviceAwareTicket
            && serviceAwareTicket.getService() != null
            && serviceAwareTicket.getService().getId().equals(service.getId());
    }

    private static String toAttributeTag(final String name, final String value) {
        return toTag(name + '=' + value);
    }

    /**
     * Turn a value into the tag stored in the search index: without the tag separator, which would split it, and
     * without surrounding whitespace, which the index trims.
     *
     * @param value the value
     * @return the tag
     */
    private static String toTag(final String value) {
        return StringUtils.strip(StringUtils.remove(value, SEARCH_TAG_SEPARATOR));
    }

    /**
     * Build a query that matches the documents whose tag field holds any of the values as a whole tag. Every character
     * other than a letter, a digit or an underscore is escaped, so that the punctuation of service ids and attribute
     * values is matched literally instead of being read as query syntax.
     *
     * @param field  the tag field
     * @param values the values, any of which matches
     * @return the query
     */
    private static String toTagQuery(final String field, final Collection<String> values) {
        return values
            .stream()
            .map(RedisTicketRegistry::toTag)
            .map(RedisTicketRegistry::escapeTag)
            .collect(Collectors.joining(" | ", '@' + field + ":{", "}"));
    }

    private static String escapeTag(final String tag) {
        val builder = new StringBuilder(tag.length());
        tag.codePoints().forEach(codePoint -> {
            if (!Character.isLetterOrDigit(codePoint) && codePoint != '_') {
                builder.append('\\');
            }
            builder.appendCodePoint(codePoint);
        });
        return builder.toString();
    }

    private boolean isRedisSearchAvailable() {
        return redisModulesOperations.isPresent();
    }

    protected @Nullable Ticket getTicketFromRedis(final Predicate<Ticket> predicate, final String redisKeyPattern,
                                                  final RedisKeyGenerator redisKeyGenerator) {
        val rawTicketId = redisKeyGenerator.rawKey(redisKeyPattern);
        val cache = ticketCache.getIfAvailable();
        val ticket = cache != null
            ? cache.get(rawTicketId, _ -> readTicketFromRedis(rawTicketId, redisKeyPattern))
            : readTicketFromRedis(rawTicketId, redisKeyPattern);

        if (ticket != null && predicate.test(ticket) && !ticket.isExpired()) {
            return ticket;
        }
        ticketCache.ifAvailable(c -> c.invalidate(rawTicketId));
        if (ticket != null) {
            messagePublisher.ifAvailable(publisher -> publisher.delete(ticket));
        }
        return null;
    }

    /*
     * Runs as the cache's own loader, so a change announced by another node while the read is in flight removes
     * the copy once the read completes instead of being overtaken by it. Only the body and type of the hash are read.
     */
    private @Nullable Ticket readTicketFromRedis(final String rawTicketId, final String redisKey) {
        val replies = executeBatch(commands -> List.<RedisFuture<?>>of(readTicketFields(commands, redisKey)));
        val ticket = toTicket(redisKey, (List<KeyValue<byte[], byte[]>>) replies.getFirst());
        return ticket != null ? ticket : handleMissingTicket(rawTicketId, redisKey);
    }

    protected Ticket handleMissingTicket(final String rawTicketId, final String redisKey) {
        return null;
    }

    /**
     * Write the ticket and everything that tracks it in one batch: the ticket hash, for an update the fields of a
     * previous version that this one no longer has, the ticket expiration, the principal's ticket index, the
     * principal's sessions for ticket-granting tickets and, for an update, the message that tells other nodes
     * to drop their cached copy. A new ticket needs neither, since it has no previous version and no node can have
     * cached it yet; a ticket added again under an id that exists, whose hash then gains fewer new fields than were
     * written, has those fields removed and is announced in a second batch once the first returns.
     * Fields left from a previous version of the ticket are removed only where they can differ: the type, which
     * an encrypted body does not have, and the fields of the search index, when it is available.
     * The hash is written with the fields of the document as bytes, without the type hints and the keyspace set
     * that a Spring Data mapping would add.
     *
     * @param ticket   the ticket
     * @param announce whether to tell other nodes to drop their cached copy
     */
    private void addOrUpdateTicket(final Ticket ticket, final boolean announce) {
        val digestedId = RedisKeyGenerator.digest(ticket.getId());
        val redisKeyGenerator = redisKeyGeneratorFactory.getRedisKeyGenerator(ticket.getPrefix()).orElseThrow();
        val redisKey = toBytes(redisKeyGenerator.forPrefixAndId(ticket.getPrefix(), digestedId));
        val ticketDocument = buildTicketAsDocument(ticket);
        val hash = ticketDocument.toHash();
        val absentFields = ticketDocument.getAbsentFieldNames()
            .stream()
            .filter(field -> isRedisSearchAvailable() || RedisTicketDocument.FIELD_NAME_TYPE.equals(field))
            .map(RedisTicketRegistry::toBytes)
            .toArray(byte[][]::new);

        val now = Instant.now(Clock.systemUTC());
        val expiration = getTicketExpiration(ticket, now);
        val principal = StringUtils.defaultString(digestPrincipalOf(ticket));

        val replies = executeBatch(commands -> {
            val futures = new ArrayList<RedisFuture<?>>();
            futures.add(commands.hset(redisKey, hash));
            if (announce && absentFields.length > 0) {
                futures.add(commands.hdel(redisKey, absentFields));
            }
            futures.add(commands.pexpireat(redisKey, expiration.toEpochMilli()));
            if (StringUtils.isNotBlank(principal)) {
                indexPrincipalTicket(commands, futures, principal, redisKey, now, expiration);
                if (TicketGrantingTicket.PREFIX.equals(ticket.getPrefix())) {
                    toSessionsKey(principal).ifPresent(sessionsKey ->
                        addToExpiringSet(commands, futures, toBytes(sessionsKey), redisKey, now, expiration));
                }
            }
            if (announce) {
                publishInvalidation(commands, futures, List.of(digestedId));
            }
            return futures;
        });
        if (!announce && toCount(replies) < hash.size() && (absentFields.length > 0 || messagePublisher.getIfAvailable() != null)) {
            executeBatch(commands -> {
                val futures = new ArrayList<RedisFuture<?>>();
                if (absentFields.length > 0) {
                    futures.add(commands.hdel(redisKey, absentFields));
                }
                publishInvalidation(commands, futures, List.of(digestedId));
                return futures;
            });
        }
        ticketCache.ifAvailable(cache -> cache.put(digestedId, ticket));
    }

    /**
     * Compute when Redis should drop the ticket: at its idle expiration for policies that expire idle tickets, otherwise
     * once its time to live has passed from now, and never later than the maximum expiration time its policy sets, so
     * that tickets of users who stay active, or tickets that are updated, do not outlive their policy in Redis.
     *
     * @param ticket the ticket
     * @param now    the current time
     * @return the expiration instant
     */
    private static Instant getTicketExpiration(final Ticket ticket, final Instant now) {
        val policy = resolveExpirationPolicy(ticket.getExpirationPolicy(), ticket);
        val expiration = policy instanceof final IdleExpirationPolicy iep
            ? iep.getIdleExpirationTime(ticket).toInstant()
            : now.plusSeconds(RedisKeyGenerator.getTicketExpirationInSeconds(ticket));
        val maximum = Optional.ofNullable(policy.toMaximumExpirationTime(ticket))
            .map(ZonedDateTime::toInstant)
            .filter(instant -> instant.isAfter(now) && instant.isBefore(expiration));
        return maximum.orElse(expiration);
    }

    /**
     * The policy that decides when the ticket expires: a delegating policy, such as the remember-me policy of
     * ticket-granting tickets, hands the ticket to one of its policies, whose idle expiration then applies.
     *
     * @param policy the expiration policy of the ticket
     * @param ticket the ticket
     * @return the policy that applies to the ticket
     */
    private static ExpirationPolicy resolveExpirationPolicy(final ExpirationPolicy policy, final Ticket ticket) {
        if (policy instanceof final BaseDelegatingExpirationPolicy delegating
            && ticket instanceof final AuthenticationAwareTicket authenticationAware) {
            return delegating.getExpirationPolicyFor(authenticationAware)
                .map(delegate -> resolveExpirationPolicy(delegate, ticket))
                .orElse(policy);
        }
        return policy;
    }

    /**
     * Add the ticket key to the principal's ticket index, scored by the ticket expiration, and drop members whose
     * tickets have expired.
     *
     * @param commands   the batch commands
     * @param futures    the replies of the batch
     * @param principal  the digested principal id
     * @param ticketKey  the redis key of the ticket
     * @param now        the current time
     * @param expiration the ticket expiration
     */
    private static void indexPrincipalTicket(final RedisClusterAsyncCommands<byte[], byte[]> commands, final List<RedisFuture<?>> futures,
                                             final String principal, final byte[] ticketKey, final Instant now, final Instant expiration) {
        addToExpiringSet(commands, futures, toBytes(RedisKeyGenerator.forPrincipalTickets(principal)), ticketKey, now, expiration);
    }

    /**
     * Add the ticket key to a sorted set of ticket keys scored by their expiration, as the principal's ticket index and
     * the principal's sessions are, and drop the members that have expired. The set expires with its longest-lived
     * ticket: {@code NX} sets an expiration on a new set and {@code GT} only ever extends it, since {@code GT} alone
     * treats a key without expiration as never expiring.
     *
     * @param commands   the batch commands
     * @param futures    the replies of the batch
     * @param setKey     the key of the sorted set
     * @param ticketKey  the redis key of the ticket
     * @param now        the current time
     * @param expiration the ticket expiration
     */
    private static void addToExpiringSet(final RedisClusterAsyncCommands<byte[], byte[]> commands, final List<RedisFuture<?>> futures,
                                         final byte[] setKey, final byte[] ticketKey, final Instant now, final Instant expiration) {
        futures.add(commands.zadd(setKey, expiration.getEpochSecond(), ticketKey));
        futures.add(commands.zremrangebyscore(setKey, Range.create(0L, now.getEpochSecond() - 1)));
        futures.add(commands.expireat(setKey, expiration.getEpochSecond(), ExpireArgs.Builder.nx()));
        futures.add(commands.expireat(setKey, expiration.getEpochSecond(), ExpireArgs.Builder.gt()));
    }

    private @Nullable String digestPrincipalOf(final Ticket ticket) {
        return toPrincipalKey(getPrincipalIdFrom(ticket));
    }

    /**
     * The principal as it keys the principal's ticket index and sessions: ignoring case, as principals are matched
     * when their tickets are removed, and digested when tickets are encrypted.
     *
     * @param principalId the principal id
     * @return the principal key, or null for a blank principal
     */
    private @Nullable String toPrincipalKey(final String principalId) {
        return StringUtils.isBlank(principalId) ? null : digestPrincipalIdentifier(principalId);
    }

    private Optional<String> toSessionsKey(final String principal) {
        return redisKeyGeneratorFactory.getRedisKeyGenerator(Principal.class.getName()).map(generator -> generator.forId(principal));
    }

    private static Range<Long> fromScore(final long score) {
        return Range.from(Range.Boundary.including(score), Range.Boundary.unbounded());
    }

    private List<Object> executeBatch(final Function<RedisClusterAsyncCommands<byte[], byte[]>, List<RedisFuture<?>>> batch) {
        return executeBatch(batch, false);
    }

    /**
     * Send a batch of commands without waiting for each reply, then wait for all of them, so the batch costs one
     * round trip. Small batches of a request go over the native connection the registry shares when connection sharing
     * is on, so they do not hold a connection from the pool the way a pipeline does. Large batches that read or remove
     * many tickets ask for a dedicated connection from the pool, the one a pipeline would use, so that their replies do
     * not queue ahead of the commands other requests send over the shared connection.
     *
     * @param batch     the commands to send, returning the futures of their replies
     * @param dedicated whether to send the batch over a dedicated connection
     * @return the replies, in the order of the futures
     */
    private List<Object> executeBatch(final Function<RedisClusterAsyncCommands<byte[], byte[]>, List<RedisFuture<?>>> batch,
                                      final boolean dedicated) {
        val template = casRedisTemplates.getTicketsRedisTemplate();
        val timeout = template.getConnectionFactory() instanceof final LettuceConnectionFactory factory && factory.getTimeout() > 0
            ? Duration.ofMillis(factory.getTimeout())
            : DEFAULT_COMMAND_TIMEOUT;
        val replies = template.execute((RedisCallback<List<Object>>) connection -> {
            if (dedicated) {
                connection.openPipeline();
            }
            try {
                val commands = (RedisClusterAsyncCommands<byte[], byte[]>) connection.getNativeConnection();
                val futures = batch.apply(commands);
                if (!LettuceFutures.awaitAll(timeout, futures.toArray(Future[]::new))) {
                    throw new RedisCommandTimeoutException("Redis did not answer a batch of %s commands within %s".formatted(futures.size(), timeout));
                }
                return futures.stream().map(future -> (Object) future.toCompletableFuture().join()).toList();
            } finally {
                if (dedicated) {
                    connection.closePipeline();
                }
            }
        });
        return Objects.requireNonNull(replies);
    }

    private void publishInvalidation(final RedisClusterAsyncCommands<byte[], byte[]> commands,
                                     final List<RedisFuture<?>> futures, final List<String> cacheKeys) {
        messagePublisher.ifAvailable(publisher -> futures.add(commands.publish(
            toBytes(RedisKeyGenerator.REDIS_TICKET_REGISTRY_MESSAGE_TOPIC), publisher.toInvalidationMessage(cacheKeys))));
    }

    private static long toCount(final List<Object> replies) {
        return !replies.isEmpty() && replies.getFirst() instanceof final Long count ? count : 0L;
    }

    private static byte[] toBytes(final String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Create the search index of the tickets, with the fields that are queried indexed as tags: the ticket prefix and
     * the service matched exactly, and the attribute values matched ignoring case. The index that earlier versions
     * built on the same keys with text fields is dropped, keeping the tickets, which Redis then indexes again once.
     */
    private void createIndexesIfNecessary() {
        redisModulesOperations.ifPresent(operations -> {
            operations.dropIndex(LEGACY_SEARCH_INDEX_NAME);
            val fields = List.of(
                new RedisModulesOperations.TagField(RedisTicketDocument.FIELD_NAME_PREFIX, SEARCH_TAG_SEPARATOR, true),
                new RedisModulesOperations.TagField(RedisTicketDocument.FIELD_NAME_SERVICE, SEARCH_TAG_SEPARATOR, true),
                new RedisModulesOperations.TagField(RedisTicketDocument.FIELD_NAME_ATTRIBUTES, SEARCH_TAG_SEPARATOR, false));
            redisKeyGeneratorFactory.getRedisKeyGenerators()
                .stream()
                .filter(RedisKeyGenerator::isTicketKeyGenerator)
                .map(redisKeyGenerator -> redisKeyGenerator.getNamespace() + ':')
                .distinct()
                .forEach(prefix -> operations.createIndexes(SEARCH_INDEX_NAME, prefix, fields));
        });
    }

    private record RedisTicketToDelete(String redisKey, String cacheKey) {
    }

    private record MembersPage(long offset, List<String> keys) {
    }

    @Data
    public static class CasRedisTemplates {
        private final CasRedisTemplate<String, RedisTicketDocument> ticketsRedisTemplate;

        private final CasRedisTemplate<String, String> sessionsRedisTemplate;
    }

}
