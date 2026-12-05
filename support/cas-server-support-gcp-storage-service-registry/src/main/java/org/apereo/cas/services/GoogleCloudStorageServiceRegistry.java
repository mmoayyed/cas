package org.apereo.cas.services;

import module java.base;
import org.apereo.cas.configuration.model.support.gcp.GoogleCloudStorageServiceRegistryProperties;
import org.apereo.cas.services.resource.RegisteredServiceResourceNamingStrategy;
import org.apereo.cas.services.util.RegisteredServiceJsonSerializer;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.util.serialization.StringSerializer;
import com.google.cloud.storage.Blob;
import com.google.cloud.storage.BlobId;
import com.google.cloud.storage.BlobInfo;
import com.google.cloud.storage.Bucket;
import com.google.cloud.storage.BucketInfo;
import com.google.cloud.storage.Storage;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.MediaType;

/**
 * This is {@link GoogleCloudStorageServiceRegistry}.
 *
 * @author Misagh Moayyed
 * @since 7.2.0
 */
@Slf4j
public class GoogleCloudStorageServiceRegistry extends AbstractServiceRegistry {
    private static final String FILE_EXTENSION = "json";

    private final StringSerializer<RegisteredService> serializer;
    private final Storage cloudStorage;
    private final RegisteredServiceResourceNamingStrategy namingStrategy;
    private final String bucketPrefix;

    public GoogleCloudStorageServiceRegistry(final ConfigurableApplicationContext applicationContext,
                                             final Collection<ServiceRegistryListener> serviceRegistryListeners,
                                             final RegisteredServiceResourceNamingStrategy namingStrategy,
                                             final Storage cloudStorage,
                                             final GoogleCloudStorageServiceRegistryProperties properties) {
        super(applicationContext, serviceRegistryListeners);
        if (StringUtils.isBlank(properties.getBucketPrefix())) {
            throw new IllegalArgumentException("The bucket prefix of the Google Cloud Storage service registry must not be blank");
        }
        this.serializer = new RegisteredServiceJsonSerializer(applicationContext);
        this.cloudStorage = cloudStorage;
        this.namingStrategy = namingStrategy;
        this.bucketPrefix = properties.getBucketPrefix();
    }

    @Override
    public RegisteredService save(final RegisteredService registeredService) {
        return FunctionUtils.doUnchecked(() -> {
            registeredService.assignIdIfNecessary();
            invokeServiceRegistryListenerPreSave(registeredService);
            LOGGER.debug("Saved registered service: [{}]", registeredService);
            val filename = namingStrategy.build(registeredService, FILE_EXTENSION);
            val bucket = determineBucketForRegisteredService(registeredService);
            createBucketIfNecessary(bucket);
            try (val baos = new ByteArrayOutputStream()) {
                val blobId = BlobId.of(bucket, filename);
                val blobInfo = BlobInfo.newBuilder(blobId)
                    .setMetadata(Map.of(
                        "name", registeredService.getName(),
                        "id", String.valueOf(registeredService.getId()),
                        "description", registeredService.getDescription()
                    ))
                    .setContentEncoding(StandardCharsets.UTF_8.name())
                    .setContentType(MediaType.APPLICATION_JSON_VALUE)
                    .build();
                serializer.to(baos, registeredService);
                cloudStorage.create(blobInfo, baos.toByteArray());
                LOGGER.debug("Added service [{}] to [{}] in bucket [{}]", registeredService.getName(), filename, bucket);
                return registeredService;
            }
        });
    }

    @Override
    public boolean delete(final RegisteredService registeredService) {
        val filename = namingStrategy.build(registeredService, FILE_EXTENSION);
        val bucket = determineBucketForRegisteredService(registeredService);
        LOGGER.debug("Deleting service [{}] @ [{}] in bucket [{}]", registeredService.getName(), filename, bucket);
        return cloudStorage.delete(bucket, filename);
    }

    @Override
    public void deleteAll() {
        listRegistryBuckets()
            .flatMap(this::listServiceDefinitions)
            .forEach(Blob::delete);
    }

    @Override
    public Collection<RegisteredService> load() {
        return listRegistryBuckets()
            .peek(bucket -> LOGGER.debug("Loading services from bucket [{}]", bucket.getName()))
            .flatMap(this::listServiceDefinitions)
            .map(this::readServiceDefinition)
            .flatMap(Optional::stream)
            .map(this::invokeServiceRegistryListenerPostLoad)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    }

    @Override
    public RegisteredService findServiceById(final long id) {
        return listRegistryBuckets()
            .peek(bucket -> LOGGER.debug("Locating service with id [{}] in bucket [{}]", id, bucket.getName()))
            .flatMap(this::listServiceDefinitions)
            .filter(blob -> isServiceDefinitionFor(blob.getName(), id))
            .map(this::readServiceDefinition)
            .flatMap(Optional::stream)
            .filter(registeredService -> registeredService.getId() == id)
            .map(this::invokeServiceRegistryListenerPostLoad)
            .findFirst()
            .orElse(null);
    }

    protected Bucket createBucketIfNecessary(final String bucketName) {
        var bucket = cloudStorage.get(bucketName);
        if (bucket == null) {
            LOGGER.info("Creating bucket [{}]", bucketName);
            bucket = cloudStorage.create(BucketInfo.newBuilder(bucketName).build());
        }
        return bucket;
    }

    protected String determineBucketForRegisteredService(final RegisteredService registeredService) {
        return bucketPrefix + Strings.CI.replace(registeredService.getFriendlyName(), " ", "-").toLowerCase(Locale.ENGLISH);
    }

    private Stream<Bucket> listRegistryBuckets() {
        return cloudStorage.list(Storage.BucketListOption.prefix(bucketPrefix)).streamAll();
    }

    private Stream<Blob> listServiceDefinitions(final Bucket bucket) {
        return cloudStorage.list(bucket.getName()).streamAll()
            .filter(blob -> Strings.CI.endsWith(blob.getName(), '.' + FILE_EXTENSION));
    }

    /**
     * Read the registered service definition stored in the object.
     * An object that cannot be parsed, or that does not describe a registered service, is skipped
     * so that it does not keep other definitions from loading. Failures to read the object from
     * storage are not caught: they fail the load, and the services manager keeps the services it has already loaded.
     *
     * @param blob the object
     * @return the registered service, or empty
     */
    private Optional<RegisteredService> readServiceDefinition(final Blob blob) {
        val content = new String(blob.getContent(), StandardCharsets.UTF_8);
        try {
            val registeredService = serializer.from(content);
            if (registeredService == null) {
                LOGGER.warn("Skipping [{}] in bucket [{}]: it does not contain a registered service definition",
                    blob.getName(), blob.getBucket());
            }
            return Optional.ofNullable(registeredService);
        } catch (final Exception e) {
            LOGGER.warn("Skipping [{}] in bucket [{}]: it cannot be parsed as a registered service definition: [{}]",
                blob.getName(), blob.getBucket(), e.getMessage());
            return Optional.empty();
        }
    }

    private boolean isServiceDefinitionFor(final String objectName, final long id) {
        try {
            return namingStrategy.extractServiceId(objectName) == id;
        } catch (final Exception e) {
            LOGGER.trace("Object name [{}] does not carry a registered service identifier: [{}]", objectName, e.getMessage());
            return false;
        }
    }
}
