package org.apereo.cas.version;

import module java.base;

/**
 * This is {@link EntityHistoryRepository}.
 *
 * @author Misagh Moayyed
 * @since 7.1.0
 */
public interface EntityHistoryRepository {
    /**
     * Save object.
     *
     * @param object the result
     * @return the saved object
     */
    Object save(Object object);

    /**
     * Gets history.
     *
     * @param object the registered service
     * @return the history
     */
    List<HistoricalEntity> getHistory(Object object);

    /**
     * Gets the latest versions of an entity, newest first.
     *
     * @param object the entity
     * @param limit  how many versions to return at most
     * @return the history
     */
    default List<HistoricalEntity> getHistory(final Object object, final int limit) {
        return getHistory(object).stream().limit(limit).toList();
    }

    /**
     * Format changes as string.
     *
     * @param object the instance
     * @return the string
     */
    String getChangelog(Object object);

    /**
     * The last version of a deleted entity, as it was just before it was deleted, so it can be saved again.
     *
     * @param id the entity's identifier
     * @return the version, or empty when no deletion of an entity with that identifier is recorded
     */
    default Optional<HistoricalEntity> getDeletedVersion(final String id) {
        return Optional.empty();
    }

    /**
     * Record that an entity was deleted, so its history ends with the deletion.
     *
     * @param object the deleted entity
     */
    default void delete(final Object object) {
    }

    /**
     * The latest changes to any entity, newest first, as recorded in the shared history.
     *
     * @param limit how many changes to return at most
     * @return the changes
     */
    default List<EntityChange> getRecentChanges(final int limit) {
        return List.of();
    }
}
