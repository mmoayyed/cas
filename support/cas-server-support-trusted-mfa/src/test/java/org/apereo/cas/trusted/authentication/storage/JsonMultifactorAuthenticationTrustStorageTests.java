package org.apereo.cas.trusted.authentication.storage;

import module java.base;
import org.apereo.cas.configuration.model.support.mfa.trusteddevice.TrustedDevicesMultifactorProperties;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.trusted.AbstractMultifactorAuthenticationTrustStorageTests;
import org.apereo.cas.trusted.authentication.api.MultifactorAuthenticationTrustRecordKeyGenerator;
import org.apereo.cas.trusted.authentication.api.MultifactorAuthenticationTrustStorage;
import org.apereo.cas.util.crypto.CipherExecutor;
import lombok.val;
import org.apache.commons.io.FileUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cloud.autoconfigure.RefreshAutoConfiguration;
import org.springframework.core.io.FileSystemResource;
import org.springframework.test.context.TestPropertySource;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link JsonMultifactorAuthenticationTrustStorageTests}.
 *
 * @author Misagh Moayyed
 * @since 5.3.0
 */
@SpringBootTest(classes = AbstractMultifactorAuthenticationTrustStorageTests.SharedTestConfiguration.class)
@TestPropertySource(properties = "cas.authn.mfa.trusted.json.location=file:${java.io.tmpdir}/trusted-device.json")
@Tag("FileSystem")
@ExtendWith(CasTestExtension.class)
class JsonMultifactorAuthenticationTrustStorageTests extends AbstractMultifactorAuthenticationTrustStorageTests {

    @BeforeAll
    public static void beforeClass() {
        deleteJsonFile();
    }

    @AfterAll
    public static void afterClass() {
        deleteJsonFile();
    }

    /**
     * A file that cannot be read is reported. Keeping the records in memory instead would lose them on a restart.
     *
     * @param directory the directory of the file
     * @throws Exception in case of failure
     */
    @Test
    void verifyDamagedFileIsReported(@TempDir final Path directory) throws Exception {
        val file = Files.writeString(directory.resolve("devices.json"), "{");
        new ApplicationContextRunner()
            .withInitializer(context -> context.addBeanFactoryPostProcessor(new LazyInitializationBeanFactoryPostProcessor()))
            .withConfiguration(AutoConfigurations.of(RefreshAutoConfiguration.class))
            .withUserConfiguration(Class.forName("org.apereo.cas.config.MultifactorAuthnTrustConfiguration$MultifactorAuthnTrustCoreConfiguration"))
            .withBean("mfaTrustCipherExecutor", CipherExecutor.class, CipherExecutor::noOp)
            .withBean("mfaTrustRecordKeyGenerator", MultifactorAuthenticationTrustRecordKeyGenerator.class, () -> keyGenerationStrategy)
            .withPropertyValues("cas.authn.mfa.trusted.json.location=" + file.toUri())
            .run(context -> assertThrows(BeanCreationException.class,
                () -> context.getBean(MultifactorAuthenticationTrustStorage.BEAN_NAME, MultifactorAuthenticationTrustStorage.class).getAll()));
        assertEquals("{", Files.readString(file));
    }

    /**
     * Records already read outlive a file that is damaged for a while, so a record saved later does not erase them.
     *
     * @param directory the directory of the file
     */
    @Test
    void verifyRecordsOutliveDamagedFile(@TempDir final Path directory) {
        val damaged = new AtomicBoolean();
        val file = directory.resolve("devices.json").toFile();
        val location = new FileSystemResource(file) {
            @Override
            public boolean isFile() {
                return false;
            }

            @Override
            public InputStream getInputStream() throws IOException {
                return damaged.get() ? new ByteArrayInputStream("{".getBytes(StandardCharsets.UTF_8)) : super.getInputStream();
            }
        };
        val properties = new TrustedDevicesMultifactorProperties();
        val storage = new JsonMultifactorAuthenticationTrustStorage(properties, CipherExecutor.noOpOfSerializableToString(), location, keyGenerationStrategy);
        try {
            val first = storage.save(getMultifactorAuthenticationTrustRecord());
            damaged.set(true);
            assertThrows(RuntimeException.class, () -> storage.save(getMultifactorAuthenticationTrustRecord()));
            damaged.set(false);
            val last = storage.save(getMultifactorAuthenticationTrustRecord());

            val reopened = new JsonMultifactorAuthenticationTrustStorage(properties, CipherExecutor.noOpOfSerializableToString(), location, keyGenerationStrategy);
            try {
                assertEquals(1, reopened.get(first.getPrincipal()).size());
                assertEquals(1, reopened.get(last.getPrincipal()).size());
            } finally {
                reopened.destroy();
            }
        } finally {
            storage.destroy();
        }
    }

    /**
     * Records saved one after another all reach the file. On Linux the file watcher reloads the file as soon as a write
     * truncates it; were that reload to read the file empty, the next record saved would erase the others.
     *
     * @param directory the directory of the file
     */
    @Test
    void verifyRecordsSavedInSuccessionAreKept(@TempDir final Path directory) {
        val location = new FileSystemResource(directory.resolve("devices.json"));
        val properties = new TrustedDevicesMultifactorProperties();
        val storage = new JsonMultifactorAuthenticationTrustStorage(properties, CipherExecutor.noOpOfSerializableToString(), location, keyGenerationStrategy);
        try {
            val principals = IntStream.range(0, 50)
                .mapToObj(_ -> storage.save(getMultifactorAuthenticationTrustRecord()).getPrincipal())
                .toList();
            val reopened = new JsonMultifactorAuthenticationTrustStorage(properties, CipherExecutor.noOpOfSerializableToString(), location, keyGenerationStrategy);
            try {
                assertTrue(principals.stream().allMatch(principal -> reopened.get(principal).size() == 1));
            } finally {
                reopened.destroy();
            }
        } finally {
            storage.destroy();
        }
    }

    /**
     * Cleanup json file before and after test, quietly because of errors on Windows.
     */
    private static void deleteJsonFile() {
        val file = new File(FileUtils.getTempDirectory(), "trusted-device.json");
        if (file.exists()) {
            FileUtils.deleteQuietly(file);
        }
    }
}
