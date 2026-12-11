package org.apereo.cas.services;

import module java.base;
import org.apereo.cas.config.CasGitServiceRegistryAutoConfiguration;
import org.apereo.cas.configuration.model.support.git.services.GitServiceRegistryProperties;
import org.apereo.cas.git.GitRepository;
import org.apereo.cas.git.GitRepositoryBuilder;
import org.apereo.cas.services.util.RegisteredServiceJsonSerializer;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.LoggingUtils;
import org.apereo.cas.util.RandomUtils;
import org.apereo.cas.util.function.FunctionUtils;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.file.PathUtils;
import org.apache.commons.io.file.StandardDeleteOption;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.JGitInternalException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.FileSystemResource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link GitServiceRegistryTests}.
 *
 * @author Misagh Moayyed
 * @since 6.1.0
 */
@SpringBootTest(classes = {
    CasGitServiceRegistryAutoConfiguration.class,
    AbstractServiceRegistryTests.SharedTestConfiguration.class
},
    properties = {
        "cas.service-registry.git.sign-commits=false",
        "cas.service-registry.git.root-directory=svc-cfg",
        "cas.service-registry.git.repository-url=file://${java.io.tmpdir}/cas-sample-data"
    })
@Slf4j
@Tag("Git")
@ExtendWith(CasTestExtension.class)
@Getter
class GitServiceRegistryTests extends AbstractServiceRegistryTests {

    @Autowired
    private ConfigurableApplicationContext applicationContext;

    @Autowired
    @Qualifier("gitServiceRegistryRepositoryInstance")
    private GitRepository gitRepositoryInstance;

    @Autowired
    @Qualifier(ServiceRegistry.BEAN_NAME)
    private ServiceRegistry newServiceRegistry;

    @BeforeAll
    public static void setup() {
        try {
            val gitRepoSampleDir = new File(FileUtils.getTempDirectory(), "cas-sample-data");
            if (gitRepoSampleDir.exists()) {
                FunctionUtils.doAndHandle(
                    _ -> PathUtils.deleteDirectory(gitRepoSampleDir.toPath(), StandardDeleteOption.OVERRIDE_READ_ONLY));
            }
            val gitDir = new File(FileUtils.getTempDirectory(), GitServiceRegistryProperties.DEFAULT_CAS_SERVICE_REGISTRY_NAME);
            if (gitDir.exists()) {
                FunctionUtils.doAndHandle(
                    _ -> PathUtils.deleteDirectory(gitDir.toPath(), StandardDeleteOption.OVERRIDE_READ_ONLY));
            }
            try (val gitSampleRepo = Git.init().setInitialBranch("master").setDirectory(gitRepoSampleDir).setBare(false).call()) {
                FileUtils.write(new File(gitRepoSampleDir, "readme.txt"), "text", StandardCharsets.UTF_8);
                gitSampleRepo.add().addFilepattern("*.txt").call();
                gitSampleRepo.commit().setSign(false).setMessage("Initial commit").call();
            }

            try (val git = Git.init().setInitialBranch("master").setDirectory(gitDir).setBare(false).call()) {
                FileUtils.write(new File(gitDir, "readme.txt"), "text", StandardCharsets.UTF_8);
                git.add().addFilepattern("*.txt").call();
                git.commit().setSign(false).setMessage("Initial commit").call();
            }
        } catch (final Exception e) {
            LoggingUtils.error(LOGGER, e);
            fail(e.getMessage(), e);
        }
    }

    @AfterAll
    public static void cleanUp() {
        try {
            val gitRepoDir = new File(FileUtils.getTempDirectory(), "cas-sample-data");
            FunctionUtils.doAndHandle(
                _ -> PathUtils.deleteDirectory(gitRepoDir.toPath(), StandardDeleteOption.OVERRIDE_READ_ONLY));
            val gitDir = new File(FileUtils.getTempDirectory(), GitServiceRegistryProperties.DEFAULT_CAS_SERVICE_REGISTRY_NAME);
            if (gitDir.exists()) {
                FunctionUtils.doAndHandle(
                    _ -> PathUtils.deleteDirectory(gitDir.toPath(), StandardDeleteOption.OVERRIDE_READ_ONLY));
            }
        } catch (final Exception e) {
            LoggingUtils.error(LOGGER, e);
        }
    }

    @Test
    void verifyMalformedJsonFile() throws Throwable {
        val gitDir = new File(FileUtils.getTempDirectory(), GitServiceRegistryProperties.DEFAULT_CAS_SERVICE_REGISTRY_NAME);

        FileUtils.write(Paths.get(gitDir.getAbsolutePath(), "svc-cfg", CasRegisteredService.FRIENDLY_NAME,
            "malformed-1.json").normalize().toFile(), "{\"@class\":\"xxxx\"", StandardCharsets.UTF_8);
        gitRepositoryInstance.commitAll("Malformed json file");

        val svc = buildRegisteredServiceInstance(RandomUtils.nextLong(), CasRegisteredService.class);
        svc.setId(RegisteredServiceDefinition.INITIAL_IDENTIFIER_VALUE);
        newServiceRegistry.save(svc);

        val size = newServiceRegistry.load().size();
        assertEquals(1, size);
    }

    @Test
    void verifyLookupsUseLoadedServicesWithoutPulling() throws Throwable {
        val id = RandomUtils.nextLong();
        val service = buildRegisteredServiceInstance(id, CasRegisteredService.class);
        val serializer = new RegisteredServiceJsonSerializer(applicationContext);
        val gitRepository = mock(GitRepository.class);
        when(gitRepository.pull()).thenReturn(true);
        when(gitRepository.getObjectsInRepository(any())).thenReturn(List.of(GitRepository.GitObject.builder()
            .content(serializer.toString(service)).path("svc.json").build()));
        val registry = new GitServiceRegistry(applicationContext, gitRepository,
            CollectionUtils.wrapList(serializer), false, null, List.of(), List.of());

        assertEquals(1, registry.load().size());
        assertNotNull(registry.findServiceBy("http://www.serviceid%s.org".formatted(id)));
        assertNull(registry.findServiceBy("https://unknown.example.org"));
        assertNotNull(registry.findServiceByExactServiceName(service.getName()));
        assertEquals(1, registry.size());
        verify(gitRepository, times(1)).pull();
    }

    @Test
    void verifyPullFails() throws Throwable {
        val gitRepository = mock(GitRepository.class);
        when(gitRepository.pull()).thenThrow(new JGitInternalException("Remote unavailable"));
        val service = buildRegisteredServiceInstance(RandomUtils.nextLong(), CasRegisteredService.class);
        val serializer = new RegisteredServiceJsonSerializer(applicationContext);
        when(gitRepository.getObjectsInRepository(any())).thenReturn(List.of(GitRepository.GitObject.builder()
            .content(serializer.toString(service)).path("svc.json").build()))
            .thenThrow(new IOException("Branch unavailable"));
        val registry = new GitServiceRegistry(applicationContext, gitRepository,
            CollectionUtils.wrapList(serializer), false, null, List.of(), List.of());

        assertEquals(List.of(service.getId()), registry.load().stream().map(RegisteredService::getId).toList());
        assertThrows(RuntimeException.class, registry::load);
        assertNotNull(registry.findServiceById(service.getId()));
        verify(gitRepository, never()).getRepositoryDirectory();
    }

    /**
     * Services come from the committed tree of the active branch, found by its full name: neither a tag with the name of
     * the branch nor a definition written into the root directory of the clone without being committed is loaded.
     */
    @Test
    void verifyUncommittedServiceDefinitionsAreIgnored(@TempDir final Path directory) throws Throwable {
        val source = directory.resolve("source");
        val clone = directory.resolve("clone");
        val serializer = new RegisteredServiceJsonSerializer(applicationContext);
        val tagged = buildRegisteredServiceInstance(RandomUtils.nextLong(), CasRegisteredService.class);
        val committed = buildRegisteredServiceInstance(RandomUtils.nextLong(), CasRegisteredService.class);
        try (val git = Git.init().setInitialBranch("production").setDirectory(source.toFile()).call()) {
            val taggedFile = source.resolve("svc-cfg").resolve("Tagged-%s.json".formatted(tagged.getId()));
            Files.createDirectories(taggedFile.getParent());
            Files.writeString(taggedFile, serializer.toString(tagged));
            git.add().addFilepattern(".").call();
            git.commit().setSign(false).setMessage("Service only the tag holds").call();
            git.tag().setName("production").setAnnotated(false).call();
            Files.delete(taggedFile);
            Files.writeString(source.resolve("svc-cfg").resolve("Committed-%s.json".formatted(committed.getId())), serializer.toString(committed));
            git.add().addFilepattern(".").call();
            git.commit().setSign(false).setAll(true).setMessage("Service of the production branch").call();
        }
        val properties = new GitServiceRegistryProperties();
        properties.setRepositoryUrl(source.toUri().toString());
        properties.setActiveBranch("production");
        properties.setBranchesToClone("production");
        properties.setSignCommits(false);
        properties.getCloneDirectory().setLocation(new FileSystemResource(clone));
        val repository = GitRepositoryBuilder.newInstance(properties).build();
        try {
            val registry = new GitServiceRegistry(applicationContext, repository, CollectionUtils.wrapList(serializer),
                false, "svc-cfg", List.of(), List.of());
            assertEquals(List.of(committed.getId()), registry.load().stream().map(RegisteredService::getId).toList());

            val uncommitted = buildRegisteredServiceInstance(RandomUtils.nextLong(), CasRegisteredService.class);
            val uncommittedFile = clone.resolve("svc-cfg").resolve("Uncommitted-%s.json".formatted(uncommitted.getId()));
            Files.writeString(uncommittedFile, serializer.toString(uncommitted));
            assertEquals(List.of(committed.getId()), registry.load().stream().map(RegisteredService::getId).toList());
            assertNull(registry.findServiceById(uncommitted.getId()));
            assertTrue(Files.exists(uncommittedFile));

            repository.commitAll("Commit the service");
            assertEquals(Set.of(committed.getId(), uncommitted.getId()),
                registry.load().stream().map(RegisteredService::getId).collect(Collectors.toSet()));
        } finally {
            repository.destroy();
        }
    }

    /**
     * Load only service definitions inside the configured root directory with a supported extension.
     */
    @Test
    void verifyLoadWithRootDirectory() throws IOException {
        val svc = buildRegisteredServiceInstance(RandomUtils.nextLong(), CasRegisteredService.class);
        val svc2 = buildRegisteredServiceInstance(RandomUtils.nextLong(), CasRegisteredService.class);
        svc.setId(RegisteredServiceDefinition.INITIAL_IDENTIFIER_VALUE);
        svc2.setId(RegisteredServiceDefinition.INITIAL_IDENTIFIER_VALUE);
        newServiceRegistry.save(svc);
        newServiceRegistry.save(svc2);
        val size = newServiceRegistry.load().size();
        assertEquals(2, size);
        val gitDir = new File(FileUtils.getTempDirectory(), GitServiceRegistryProperties.DEFAULT_CAS_SERVICE_REGISTRY_NAME);
        val rootDir = new File(gitDir, "svc-cfg");
        val clientDir = new File(rootDir, CasRegisteredService.FRIENDLY_NAME);
        val svc2FileName = svc2.getName() + '-' + svc2.getId() + ".json";
        val svc2File = new File(clientDir, svc2FileName);
        val anotherRootDir = new File(gitDir, "svc-cfg2");
        FileUtils.copyFile(svc2File, new File(gitDir, svc2FileName));
        FileUtils.copyFile(svc2File, new File(anotherRootDir, svc2FileName));
        FileUtils.copyFile(svc2File, new File(new File(anotherRootDir, "svc-cfg"), svc2FileName));
        FileUtils.copyFile(svc2File, new File(clientDir, svc2FileName + ".bak"));
        newServiceRegistry.delete(svc2);
        val size2 = newServiceRegistry.load().size();
        assertEquals(1, size2);
    }
}
