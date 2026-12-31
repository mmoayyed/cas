package org.apereo.cas.redis.modules;

import module java.base;
import org.apereo.cas.authentication.CasSSLContext;
import org.apereo.cas.configuration.model.support.redis.BaseRedisProperties;
import org.apereo.cas.redis.core.RedisModulesOperations;
import org.apereo.cas.redis.core.RedisObjectFactory;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.RedisURI;
import io.lettuce.core.api.sync.BaseRedisCommands;
import io.lettuce.core.api.sync.RediSearchCommands;
import io.lettuce.core.cluster.ClusterClientOptions;
import io.lettuce.core.cluster.RedisClusterClient;
import io.lettuce.core.codec.StringCodec;
import io.lettuce.core.output.ComplexData;
import io.lettuce.core.output.EncodedComplexOutput;
import io.lettuce.core.protocol.CommandArgs;
import io.lettuce.core.protocol.ProtocolKeyword;
import io.lettuce.core.search.AggregationReply;
import io.lettuce.core.search.FieldValue;
import io.lettuce.core.search.SearchReply;
import io.lettuce.core.search.arguments.AggregateArgs;
import io.lettuce.core.search.arguments.CreateArgs;
import io.lettuce.core.search.arguments.FieldArgs;
import io.lettuce.core.search.arguments.SearchArgs;
import io.lettuce.core.search.arguments.TagFieldArgs;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;
import org.springframework.util.StringUtils;

/**
 * This is {@link LettuceRedisModulesOperations}.
 *
 * @author Misagh Moayyed
 * @since 7.2.0
 */
@RequiredArgsConstructor
public class LettuceRedisModulesOperations implements RedisModulesOperations {
    private static final int SEARCH_RESULTS_PAGE_SIZE = 1000;

    private static final Duration SEARCH_CURSOR_MAX_IDLE = Duration.ofMinutes(1);

    private static final String INDEX_INFO_NUMBER_OF_DOCUMENTS = "num_docs";

    private static final ProtocolKeyword INDEX_INFO_COMMAND = new ProtocolKeyword() {
        private final byte[] bytes = toString().getBytes(StandardCharsets.US_ASCII);

        @Override
        public byte[] getBytes() {
            return bytes.clone();
        }

        @Override
        public String toString() {
            return "FT.INFO";
        }
    };

    private final RediSearchCommands<String> rediSearchCommands;

    @Override
    public void createIndexes(final String indexName, final String prefix, final List<TagField> fields) {
        if (indexExists(indexName)) {
            return;
        }
        val options = CreateArgs.builder().withPrefix(prefix).build();
        val indexFields = fields.stream().map(LettuceRedisModulesOperations::toTagField).toList();
        try {
            rediSearchCommands.ftCreate(indexName, options, indexFields);
        } catch (final RedisCommandExecutionException e) {
            if (e.getMessage() == null || !e.getMessage().contains("Index already exists")) {
                throw e;
            }
            LOGGER.debug("Search index [{}] was created concurrently by another client", indexName);
        }
    }

    @Override
    public void dropIndex(final String indexName) {
        if (indexExists(indexName)) {
            try {
                rediSearchCommands.ftDropindex(indexName);
                LOGGER.info("Dropped search index [{}]; the documents it indexed are kept", indexName);
            } catch (final RedisCommandExecutionException e) {
                LOGGER.debug("Search index [{}] was dropped concurrently by another client: [{}]", indexName, e.getMessage());
            }
        }
    }

    /**
     * Search through an aggregation that loads only the given fields of each document and hands the matches back
     * through a cursor a thousand at a time, so that a query matching millions of documents is neither returned in
     * one reply nor paged with offsets that the server has to walk again for every page. The cursor is deleted when
     * the stream is closed before it is exhausted, and otherwise by the server once it has been idle for a minute,
     * since an index only keeps a limited number of cursors.
     *
     * @param searchIndexName the search index name
     * @param query           the query
     * @param fields          the fields to read from each document
     * @return the fields of each matching document
     */
    @Override
    public Stream<Map<String, String>> search(final String searchIndexName, final String query, final List<String> fields) {
        val arguments = AggregateArgs.builder();
        fields.forEach(arguments::load);
        arguments.withCursor(AggregateArgs.WithCursor.of((long) SEARCH_RESULTS_PAGE_SIZE, SEARCH_CURSOR_MAX_IDLE));
        val pages = new SearchResultPages(searchIndexName, rediSearchCommands.ftAggregate(searchIndexName, query, arguments.build()));
        return StreamSupport.stream(Spliterators.spliteratorUnknownSize(pages, Spliterator.ORDERED | Spliterator.NONNULL), false)
            .onClose(pages::close)
            .flatMap(List::stream);
    }

    /**
     * Count the documents that match the query by asking for none of them, so only the total crosses the wire.
     *
     * @param searchIndexName the search index name
     * @param query           the query
     * @return the number of matching documents
     */
    @Override
    public long count(final String searchIndexName, final String query) {
        val reply = rediSearchCommands.ftSearch(searchIndexName, query, limitResultsTo(0));
        if (!reply.getWarnings().isEmpty()) {
            LOGGER.warn("Counting [{}] on search index [{}] may be incomplete: [{}]", query, searchIndexName, reply.getWarnings());
        }
        return reply.getCount();
    }

    /**
     * Count every document of the index from the statistics the index keeps, through {@code FT.INFO}, which answers in
     * constant time, whereas a search for every document walks all of them on the main thread of Redis. Lettuce has no
     * method for the command, so it is dispatched as is; its reply is a map with RESP3 and a flat list of names and
     * values with RESP2, and the number of documents is either a number or its text.
     *
     * @param searchIndexName the search index name
     * @return the number of documents in the index
     */
    @Override
    public long countDocuments(final String searchIndexName) {
        if (rediSearchCommands instanceof final BaseRedisCommands<?, ?> commands) {
            val arguments = new CommandArgs<>(StringCodec.UTF8).add(searchIndexName);
            val output = new EncodedComplexOutput<String, String, Long>(StringCodec.UTF8, LettuceRedisModulesOperations::toNumberOfDocuments);
            val count = ((BaseRedisCommands<String, String>) commands).dispatch(INDEX_INFO_COMMAND, output, arguments);
            return Objects.requireNonNull(count);
        }
        return count(searchIndexName, "*");
    }

    private static Long toNumberOfDocuments(final ComplexData data) {
        val fields = new LinkedHashMap<String, Object>();
        if (data.isMap()) {
            data.getDynamicMap().forEach((name, value) -> fields.put(toText(name), value));
        } else {
            val entries = data.getDynamicList();
            for (var index = 0; index + 1 < entries.size(); index += 2) {
                fields.put(toText(entries.get(index)), entries.get(index + 1));
            }
        }
        val value = fields.get(INDEX_INFO_NUMBER_OF_DOCUMENTS);
        if (value == null) {
            throw new IllegalStateException("Search index statistics carry no " + INDEX_INFO_NUMBER_OF_DOCUMENTS);
        }
        return value instanceof final Number number ? number.longValue() : (long) Double.parseDouble(toText(value));
    }

    private static String toText(final Object value) {
        return value instanceof final ByteBuffer buffer ? StringCodec.UTF8.decodeKey(buffer.duplicate()) : String.valueOf(value);
    }

    private static SearchArgs<String> limitResultsTo(final long count) {
        return SearchArgs.<String>builder().limit(0, count).build();
    }

    private boolean indexExists(final String indexName) {
        return rediSearchCommands.ftList().stream().anyMatch(index -> Strings.CI.equals(indexName, index));
    }

    private static FieldArgs toTagField(final TagField field) {
        val builder = TagFieldArgs.builder().name(field.name()).separator(field.separator());
        return field.caseSensitive() ? builder.caseSensitive().build() : builder.build();
    }

    /**
     * New redi search commands.
     *
     * @param redis         the redis
     * @param casSslContext the cas ssl context
     * @return the optional
     * @throws Exception the exception
     */
    public static RediSearchCommands<String> newRediSearchCommands(
        final BaseRedisProperties redis, final CasSSLContext casSslContext)
            throws Exception {

        if (redis.getCluster() != null && !redis.getCluster().getNodes().isEmpty()) {
            return newClusterRediSearchCommands(redis, casSslContext);
        }

        var uriBuilder = RedisURI.builder()
            .withStartTls(redis.isStartTls())
            .withVerifyPeer(redis.isVerifyPeer())
            .withDatabase(redis.getDatabase())
            .withSsl(redis.isUseSsl());

        if (StringUtils.hasText(redis.getUsername()) && StringUtils.hasText(redis.getPassword())) {
            uriBuilder = uriBuilder.withAuthentication(redis.getUsername(), redis.getPassword());
        } else if (StringUtils.hasText(redis.getPassword())) {
            uriBuilder = uriBuilder.withPassword(redis.getPassword().toCharArray());
        }
        if (redis.getSentinel() != null && StringUtils.hasText(redis.getSentinel().getMaster())) {
            uriBuilder = uriBuilder.withSentinelMasterId(redis.getSentinel().getMaster());
            val nodes = redis.getSentinel().getNode();
            for (val node : nodes) {
                val hostAndPort = Objects.requireNonNull(StringUtils.split(node, ":"));
                uriBuilder = uriBuilder.withSentinel(hostAndPort[0],
                    Integer.parseInt(hostAndPort[1]),
                    redis.getSentinel().getPassword());
            }
        } else {
            uriBuilder = uriBuilder.withHost(redis.getHost()).withPort(redis.getPort());
        }

        val redisClient = RedisClient.create(uriBuilder.build());
        val clientOptions = RedisObjectFactory.newClientOptions(redis, casSslContext);
        redisClient.setOptions(clientOptions);
        val connection = redisClient.connect();
        val commands = connection.sync();
        verifyRedisSearchSupport(commands);
        return commands;
    }

    private static Map<String, String> toFieldValues(final SearchReply.SearchResult<String> result) {
        val fields = new LinkedHashMap<String, String>();
        result.getFields().forEach((name, value) -> {
            if (value != null && !value.isNull()) {
                fields.put(name, value.getKind() == FieldValue.Kind.SCALAR ? value.asString() : value.toString());
            }
        });
        return fields;
    }

    private static void verifyRedisSearchSupport(final RediSearchCommands<String> commands) {
        try {
            commands.ftList();
        } catch (final RedisCommandExecutionException e) {
            LOGGER.trace(e.getMessage(), e);
            if (e.getMessage().contains("ERR unknown command")) {
                throw new UnsupportedOperationException("Redis server does not support Redis Search");
            }
        }
    }

    private static RediSearchCommands<String> newClusterRediSearchCommands(
        final BaseRedisProperties redis, final CasSSLContext casSslContext)
            throws Exception {
        val redisUris = redis.getCluster()
            .getNodes()
            .stream()
            .map(node -> {
                var builder = RedisURI.builder()
                    .withStartTls(redis.isStartTls())
                    .withVerifyPeer(redis.isVerifyPeer())
                    .withSsl(redis.isUseSsl());
                if (StringUtils.hasText(redis.getUsername()) && StringUtils.hasText(redis.getPassword())) {
                    builder = builder.withAuthentication(redis.getUsername(), redis.getPassword());
                } else if (StringUtils.hasText(redis.getPassword())) {
                    builder = builder.withPassword(redis.getPassword().toCharArray());
                }
                return builder
                    .withHost(node.getHost())
                    .withPort(node.getPort())
                    .build();
            })
            .toList();
        val redisClusterClient = RedisClusterClient.create(redisUris);
        val clientOptions = (ClusterClientOptions) RedisObjectFactory.newClientOptions(redis, casSslContext);
        redisClusterClient.setOptions(clientOptions);
        val connection = redisClusterClient.connect();
        val commands = connection.sync();
        verifyRedisSearchSupport(commands);
        return commands;
    }

    private final class SearchResultPages implements Iterator<List<Map<String, String>>> {
        private final String indexName;

        private @Nullable AggregationReply<String> page;

        private AggregationReply.@Nullable Cursor cursor;

        SearchResultPages(final String indexName, final AggregationReply<String> firstPage) {
            this.indexName = indexName;
            accept(firstPage);
        }

        @Override
        public boolean hasNext() {
            if (page == null && cursor != null) {
                accept(rediSearchCommands.ftCursorread(indexName, cursor, SEARCH_RESULTS_PAGE_SIZE));
            }
            return page != null;
        }

        @Override
        public List<Map<String, String>> next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            val results = Objects.requireNonNull(page).getReplies()
                .stream()
                .flatMap(reply -> reply.getResults().stream())
                .map(LettuceRedisModulesOperations::toFieldValues)
                .toList();
            page = null;
            return results;
        }

        void close() {
            if (cursor != null) {
                try {
                    rediSearchCommands.ftCursordel(indexName, cursor);
                } catch (final RedisCommandExecutionException e) {
                    LOGGER.debug("Search cursor on [{}] is already gone: [{}]", indexName, e.getMessage());
                }
                cursor = null;
            }
            page = null;
        }

        private void accept(final AggregationReply<String> reply) {
            page = reply;
            cursor = reply.getCursor().filter(next -> next.getCursorId() != 0).orElse(null);
        }
    }
}
