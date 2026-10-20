package org.apereo.cas.redis.core;

import module java.base;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * This is {@link RedisModulesOperations}.
 *
 * @author Misagh Moayyed
 * @since 7.2.0
 */
public interface RedisModulesOperations {
    /**
     * Logger instance.
     */
    Logger LOGGER = LoggerFactory.getLogger(RedisModulesOperations.class);

    /**
     * The default bean name.
     */
    String BEAN_NAME = "redisModulesOperations";

    /**
     * Create the index, unless it exists, with every field indexed as a tag, matched only as a whole value.
     *
     * @param indexName the index name
     * @param prefix    the key prefix of the documents to index
     * @param fields    the tag fields
     */
    default void createIndexes(final String indexName, final String prefix, final List<TagField> fields) {
    }

    /**
     * Drop the index, if it exists, and keep the documents it indexed.
     *
     * @param indexName the index name
     */
    default void dropIndex(final String indexName) {
    }

    /**
     * Search for the documents that match the query and read only the given fields of each.
     * The stream may hold a server-side cursor, so it should be closed once it is no longer read.
     *
     * @param searchIndexName the search index name
     * @param query           the query
     * @param fields          the fields to read from each document
     * @return the fields of each matching document
     */
    default Stream<Map<String, String>> search(final String searchIndexName, final String query, final List<String> fields) {
        return Stream.empty();
    }

    /**
     * Count the documents that match the query, without fetching them.
     *
     * @param searchIndexName the search index name
     * @param query           the query
     * @return the number of matching documents
     */
    default long count(final String searchIndexName, final String query) {
        try (var results = search(searchIndexName, query, List.of())) {
            return results.count();
        }
    }

    /**
     * Count every document of the index.
     *
     * @param searchIndexName the search index name
     * @return the number of documents in the index
     */
    default long countDocuments(final String searchIndexName) {
        return count(searchIndexName, "*");
    }

    /**
     * A field indexed as a tag: the value is split on the separator, and each part is matched only as a whole.
     *
     * @param name          the field name
     * @param separator     the character that separates the tags of one value
     * @param caseSensitive whether tags keep their case, or are matched ignoring it
     */
    record TagField(String name, String separator, boolean caseSensitive) {
    }
}
