package org.apereo.cas.services;

import module java.base;
import org.apereo.cas.config.CasGoogleCloudStorageServiceRegistryAutoConfiguration;
import org.apereo.cas.configuration.model.support.gcp.GoogleCloudStorageServiceRegistryProperties;
import org.apereo.cas.services.resource.RegisteredServiceResourceNamingStrategy;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.util.RandomUtils;
import org.apereo.cas.util.junit.EnabledIfListeningOnPort;
import com.google.api.gax.core.CredentialsProvider;
import com.google.auth.ApiKeyCredentials;
import com.google.cloud.spring.autoconfigure.core.GcpContextAutoConfiguration;
import com.google.cloud.spring.autoconfigure.storage.GcpStorageAutoConfiguration;
import com.google.cloud.spring.autoconfigure.storage.GcpStorageProperties;
import com.google.cloud.spring.core.GcpProjectIdProvider;
import com.google.cloud.spring.core.UserAgentHeaderProvider;
import com.google.cloud.storage.Blob;
import com.google.cloud.storage.BlobInfo;
import com.google.cloud.storage.Storage;
import com.google.cloud.storage.StorageOptions;
import lombok.Getter;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link GoogleCloudStorageServiceRegistryTests}.
 *
 * @author Misagh Moayyed
 * @since 7.0.0
 */
@Getter
@Tag("GCP")
@ExtendWith(CasTestExtension.class)
@SpringBootTest(classes = {
    GoogleCloudStorageServiceRegistryTests.GoogleCloudStorageTestConfiguration.class,
    CasGoogleCloudStorageServiceRegistryAutoConfiguration.class,
    AbstractServiceRegistryTests.SharedTestConfiguration.class,
    GcpStorageAutoConfiguration.class,
    GcpContextAutoConfiguration.class
}, properties = {
    "spring.cloud.gcp.storage.enabled=true",
    "spring.cloud.gcp.storage.project-id=apereo-cas-gcp",
    "spring.cloud.gcp.storage.host=http://127.0.0.1:8100",
    "cas.service-registry.google-cloud-storage.bucket-prefix=" + GoogleCloudStorageServiceRegistryTests.BUCKET_PREFIX
})
@EnabledIfListeningOnPort(port = 8100)
class GoogleCloudStorageServiceRegistryTests extends AbstractServiceRegistryTests {
    static final String BUCKET_PREFIX = "registry-tests-";

    private static final String CAS_CLIENT_BUCKET = BUCKET_PREFIX + "cas-client";

    @Autowired
    @Qualifier(ServiceRegistry.BEAN_NAME)
    private ServiceRegistry newServiceRegistry;

    @Autowired
    private ConfigurableApplicationContext applicationContext;

    @Autowired
    @Qualifier("storage")
    private Storage storage;

    @Autowired
    @Qualifier(RegisteredServiceResourceNamingStrategy.BEAN_NAME)
    private RegisteredServiceResourceNamingStrategy namingStrategy;

    @Test
    void verifyBucketPrefix() {
        val registeredService = buildRegisteredServiceInstance(RandomUtils.nextInt(), CasRegisteredService.class);
        registeredService.setDescription(null);
        newServiceRegistry.save(registeredService);
        assertNotNull(storage.get(CAS_CLIENT_BUCKET));
        assertEquals(Set.of(registeredService.getId()), loadServiceIds());
        val metadata = storage.get(CAS_CLIENT_BUCKET, namingStrategy.build(registeredService, "json")).getMetadata();
        assertEquals(String.valueOf(registeredService.getId()), metadata.get("id"));
        assertFalse(metadata.containsKey("description"));
    }

    @Test
    void verifyUnreadableObjectsAreSkipped() {
        val registeredService = buildRegisteredServiceInstance(RandomUtils.nextInt(), CasRegisteredService.class);
        newServiceRegistry.save(registeredService);
        val objects = Map.of(
            "Broken-1.json", "{ \"@class\": \"org.apereo.cas.services.CasRegisteredService\", \"serviceId\": ",
            "Unknown-2.json", "{ \"@class\": \"org.example.UnknownRegisteredService\", \"id\": 2 }",
            "Empty-3.json", StringUtils.EMPTY,
            "notes.txt", "Service definitions are kept in this bucket");
        try {
            objects.forEach((name, content) -> storage.create(BlobInfo.newBuilder(CAS_CLIENT_BUCKET, name).build(),
                content.getBytes(StandardCharsets.UTF_8)));
            assertEquals(Set.of(registeredService.getId()), loadServiceIds());
            assertEquals(registeredService.getId(), newServiceRegistry.findServiceById(registeredService.getId()).getId());
            assertNull(newServiceRegistry.findServiceById(1));
            assertNull(newServiceRegistry.findServiceById(2));
            newServiceRegistry.deleteAll();
            assertTrue(newServiceRegistry.load().isEmpty());
            assertNotNull(storage.get(CAS_CLIENT_BUCKET, "notes.txt"));
        } finally {
            objects.keySet().forEach(name -> storage.delete(CAS_CLIENT_BUCKET, name));
        }
    }

    @Test
    void verifyFindServiceByExactId() {
        val first = buildRegisteredServiceInstance(RandomUtils.nextInt(), CasRegisteredService.class);
        first.setName("Application");
        first.setId(12);
        newServiceRegistry.save(first);
        val second = buildRegisteredServiceInstance(RandomUtils.nextInt(), CasRegisteredService.class);
        second.setName("Application");
        second.setId(123);
        newServiceRegistry.save(second);

        assertEquals(first.getServiceId(), newServiceRegistry.findServiceById(12).getServiceId());
        assertEquals(second.getServiceId(), newServiceRegistry.findServiceById(123).getServiceId());
        assertNull(newServiceRegistry.findServiceById(1));
        assertNull(newServiceRegistry.findServiceById(23));
    }

    @Test
    void verifyRenameLeavesSingleDefinition() {
        val registeredService = buildRegisteredServiceInstance(RandomUtils.nextInt(), CasRegisteredService.class);
        registeredService.setName("Before");
        newServiceRegistry.save(registeredService);
        registeredService.setName("After");
        newServiceRegistry.save(registeredService);

        val suffix = "-" + registeredService.getId() + ".json";
        val objects = storage.list(CAS_CLIENT_BUCKET).streamAll()
            .map(Blob::getName)
            .filter(name -> name.endsWith(suffix))
            .toList();
        assertEquals(List.of("After" + suffix), objects);
        val loaded = newServiceRegistry.load();
        assertEquals(1, loaded.size());
        assertEquals("After", loaded.iterator().next().getName());
    }

    @Test
    void verifyDeleteDoesNotCreateBucket() {
        val bucketPrefix = "delete-" + RandomUtils.randomAlphabetic(8).toLowerCase(Locale.ENGLISH) + '-';
        val registry = new GoogleCloudStorageServiceRegistry(applicationContext, List.of(), namingStrategy, storage,
            new GoogleCloudStorageServiceRegistryProperties().setBucketPrefix(bucketPrefix));
        val registeredService = buildRegisteredServiceInstance(RandomUtils.nextInt(), CasRegisteredService.class);
        assertFalse(registry.delete(registeredService));
        assertNull(storage.get(bucketPrefix + "cas-client"));
    }

    @Test
    void verifyBlankBucketPrefixIsRefused() {
        val properties = new GoogleCloudStorageServiceRegistryProperties().setBucketPrefix(" ");
        assertThrows(IllegalArgumentException.class,
            () -> new GoogleCloudStorageServiceRegistry(applicationContext, List.of(), namingStrategy, storage, properties));
    }

    private Set<Long> loadServiceIds() {
        return newServiceRegistry.load()
            .stream()
            .map(RegisteredService::getId)
            .collect(Collectors.toSet());
    }

    @TestConfiguration(value = "GoogleCloudStorageTestConfiguration", proxyBeanMethods = false)
    static class GoogleCloudStorageTestConfiguration {
        @Bean
        public GcpProjectIdProvider gcpProjectIdProvider(final GcpStorageProperties properties) {
            return properties::getProjectId;
        }

        @Bean
        public CredentialsProvider googleCredentialsProvider() {
            return () -> ApiKeyCredentials.create(UUID.randomUUID().toString());
        }

        @Bean
        public Storage storage(final GcpProjectIdProvider gcpProjectIdProvider,
                               final CredentialsProvider googleCredentialsProvider,
                               final GcpStorageProperties properties)
                throws IOException {
            val storageOptionsBuilder = StorageOptions.newBuilder()
                .setHeaderProvider(new UserAgentHeaderProvider(GcpStorageAutoConfiguration.class))
                .setProjectId(gcpProjectIdProvider.getProjectId())
                .setCredentials(googleCredentialsProvider.getCredentials());
            storageOptionsBuilder.setHost(properties.getHost());
            return storageOptionsBuilder.build().getService();
        }
    }
}
