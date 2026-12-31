package org.apereo.cas.services;

import module java.base;
import org.apereo.cas.services.resource.RegisteredServiceResourceNamingStrategy;
import org.apereo.cas.util.serialization.StringSerializer;
import com.google.cloud.pubsub.v1.AckReplyConsumer;
import com.google.cloud.pubsub.v1.MessageReceiver;
import com.google.cloud.storage.BlobId;
import com.google.cloud.storage.Storage;
import com.google.pubsub.v1.PubsubMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;

/**
 * This is {@link CasGoogleCloudServiceRegistryMessageReceiver}.
 *
 * @author Misagh Moayyed
 * @since 8.0.0
 */
@Slf4j
@RequiredArgsConstructor
public class CasGoogleCloudServiceRegistryMessageReceiver implements MessageReceiver {
    private static final String FILE_EXTENSION = ".json";

    private final CacheableServicesManager servicesManager;
    private final Storage storage;
    private final StringSerializer<RegisteredService> serializer;
    private final RegisteredServiceResourceNamingStrategy namingStrategy;

    @Override
    public void receiveMessage(final PubsubMessage message, final AckReplyConsumer consumer) {
        val eventType = message.getAttributesOrDefault("eventType", StringUtils.EMPTY);
        val bucketId = message.getAttributesOrDefault("bucketId", StringUtils.EMPTY);
        val objectId = message.getAttributesOrDefault("objectId", StringUtils.EMPTY);
        val generation = message.getAttributesOrDefault("objectGeneration", StringUtils.EMPTY);
        LOGGER.debug("Event received: [{}] bucket=[{}] object[{}] generation=[{}]",
            eventType, bucketId, objectId, generation);

        if (!Strings.CI.endsWith(objectId, FILE_EXTENSION)) {
            LOGGER.debug("Ignoring object [{}] in bucket [{}] since it is not a registered service definition", objectId, bucketId);
        } else if (Strings.CI.equals(EventTypes.OBJECT_FINALIZE.name(), eventType)) {
            val blob = storage.get(BlobId.of(bucketId, objectId));
            if (blob != null) {
                val content = new String(blob.getContent(), StandardCharsets.UTF_8);
                handleUpdatedObject(bucketId, objectId, content);
            }
        } else if (Strings.CI.equals(EventTypes.OBJECT_DELETE.name(), eventType)) {
            handleDeletedObject(bucketId, objectId);
        }
        consumer.ack();
    }

    /**
     * Cache the registered service stored in the updated object.
     * Content that cannot be parsed, or that does not describe a registered service, is skipped
     * so that the message is still acknowledged instead of being delivered again.
     *
     * @param bucket     the bucket
     * @param objectName the object name
     * @param content    the content
     */
    protected void handleUpdatedObject(final String bucket, final String objectName, final String content) {
        //CHECKSTYLE:OFF
        LOGGER.trace("Updating object: gs://{}/{}", bucket, objectName);
        //CHECKSTYLE:ON
        readServiceDefinition(bucket, objectName, content).ifPresent(servicesManager::cacheRegisteredService);
    }

    /**
     * Remove the registered service of the deleted object from the cache.
     * An object name that carries no registered service identifier is ignored.
     *
     * @param bucket     the bucket
     * @param objectName the object name
     */
    protected void handleDeletedObject(final String bucket, final String objectName) {
        extractServiceId(objectName)
            .stream()
            .mapToObj(servicesManager::findServiceBy)
            .filter(Objects::nonNull)
            .forEach(registeredService -> {
                //CHECKSTYLE:OFF
                LOGGER.trace("Deleting object: gs://{}/{}", bucket, objectName);
                servicesManager.removeRegisteredServiceFromCache(registeredService);
                LOGGER.debug("Deleted object: gs://{}/{}", bucket, objectName);
                //CHECKSTYLE:ON
            });
    }

    private Optional<RegisteredService> readServiceDefinition(final String bucket, final String objectName, final String content) {
        try {
            val registeredService = serializer.from(content);
            if (registeredService == null) {
                LOGGER.warn("Skipping [{}] in bucket [{}]: it does not contain a registered service definition", objectName, bucket);
            }
            return Optional.ofNullable(registeredService);
        } catch (final Exception e) {
            LOGGER.warn("Skipping [{}] in bucket [{}]: it cannot be parsed as a registered service definition: [{}]",
                objectName, bucket, e.getMessage());
            return Optional.empty();
        }
    }

    private OptionalLong extractServiceId(final String objectName) {
        try {
            return OptionalLong.of(namingStrategy.extractServiceId(objectName));
        } catch (final Exception e) {
            LOGGER.debug("Ignoring object [{}] since its name carries no registered service identifier: [{}]", objectName, e.getMessage());
            return OptionalLong.empty();
        }
    }

    /**
     * The enum event types.
     */
    public enum EventTypes {
        /**
         * Object finalize event types.
         */
        OBJECT_FINALIZE,
        /**
         * Object delete event types.
         */
        OBJECT_DELETE
    }
}
