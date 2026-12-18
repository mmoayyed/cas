package org.apereo.cas.git;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.model.support.git.services.BaseGitProperties;
import org.apereo.cas.configuration.model.support.git.services.GitServiceRegistryProperties;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.util.ResourceUtils;
import lombok.val;
import org.apache.commons.io.FileUtils;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Constants;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.autoconfigure.RefreshAutoConfiguration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link GitRepositoryBuilderTests}.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@SpringBootTest(classes = RefreshAutoConfiguration.class)
@ExtendWith(CasTestExtension.class)
@EnableConfigurationProperties(CasConfigurationProperties.class)
@Tag("Git")
class GitRepositoryBuilderTests {

    @Test
    void verifyTestPrivateKey() throws Throwable {
        val props = new GitServiceRegistryProperties();
        props.setRepositoryUrl("git@github.com:mmoayyed/sample-data.git");
        props.setBranchesToClone("master");
        props.setActiveBranch("master");
        props.setClearExistingIdentities(true);
        props.getCloneDirectory().setLocation(ResourceUtils.getRawResourceFrom(
            FileUtils.getTempDirectoryPath() + File.separator + UUID.randomUUID()));
        props.setPrivateKeyPassphrase("mis@gh");
        props.getPrivateKey().setLocation(new ClassPathResource("apereocasgithub"));
        props.setStrictHostKeyChecking(false);
        val builder = GitRepositoryBuilder.newInstance(props);
        assertDoesNotThrow((Executable) builder::build);
    }

    @Test
    void verifyBuild() throws Throwable {
        val props = new GitServiceRegistryProperties();
        props.setRepositoryUrl("git@github.com:mmoayyed/sample-data.git");
        props.setUsername("casuser");
        props.setPassword("password");
        props.setBranchesToClone("master");
        props.setActiveBranch("master");
        props.setHttpClientType(BaseGitProperties.HttpClientTypes.HTTP_CLIENT);
        props.getCloneDirectory().setLocation(ResourceUtils.getRawResourceFrom(
            FileUtils.getTempDirectoryPath() + File.separator + UUID.randomUUID()));
        props.setPrivateKeyPassphrase("something");
        props.setSshSessionPassword("more-password");
        props.getPrivateKey().setLocation(new ClassPathResource("priv.key"));
        props.setStrictHostKeyChecking(true);
        val builder = GitRepositoryBuilder.newInstance(props);
        assertThrows(IllegalArgumentException.class, builder::build);
        props.setStrictHostKeyChecking(false);
        val builder2 = GitRepositoryBuilder.newInstance(props);
        assertThrows(IllegalArgumentException.class, builder2::build);
    }

    /**
     * Test that clone directory works with file: prefix.
     * Uses the file:// prefix rather than file: because it should work on windows or linux.
     */
    @Test
    void verifyBuildWithFilePrefix() throws Throwable {
        val props = new GitServiceRegistryProperties();
        props.setRepositoryUrl("https://github.com/mmoayyed/sample-data.git");
        props.setUsername("casuser");
        props.setPassword("password");
        props.setBranchesToClone("master");
        props.setActiveBranch("master");
        props.getCloneDirectory().setLocation(ResourceUtils.getRawResourceFrom(
            "file://" + FileUtils.getTempDirectoryPath() + File.separator + UUID.randomUUID()));
        val builder = GitRepositoryBuilder.newInstance(props);
        assertDoesNotThrow(builder::build);
    }

    @Test
    void verifyConfiguredBranchOnCloneAndReopen(@TempDir final Path directory) throws Throwable {
        val source = directory.resolve("source");
        val clone = directory.resolve("clone");
        val props = new GitServiceRegistryProperties();
        props.setRepositoryUrl(source.toUri().toString());
        props.setActiveBranch("main");
        props.getCloneDirectory().setLocation(new FileSystemResource(clone));
        val builder = GitRepositoryBuilder.newInstance(props);
        try (val git = Git.init().setInitialBranch("main").setDirectory(source.toFile()).call()) {
            val initialCommit = git.commit().setSign(false).setMessage("Initial commit").call();
            git.tag().setName("main").setAnnotated(false).call();
            Files.writeString(source.resolve("branch.txt"), "branch content");
            git.add().addFilepattern("branch.txt").call();
            git.commit().setSign(false).setMessage("Add branch file").call();
            git.branchCreate().setName("other").call();
            git.tag().setName("other").setObjectId(initialCommit).setAnnotated(false).call();
        }

        val initial = builder.build();
        try (val git = Git.open(clone.toFile())) {
            assertEquals(Constants.R_HEADS + "main", git.getRepository().getFullBranch());
        } finally {
            initial.destroy();
        }
        val repository = builder.build();
        try (val git = Git.open(clone.toFile())) {
            assertEquals(Constants.R_HEADS + "main", git.getRepository().getFullBranch());
            git.checkout().setName(Constants.R_TAGS + "main").call();
            val paths = repository.getObjectsInRepository().stream().map(GitRepository.GitObject::getPath).toList();
            assertEquals(List.of("branch.txt"), paths);
        } finally {
            repository.destroy();
        }

        props.setActiveBranch("other");
        val otherRepository = GitRepositoryBuilder.newInstance(props).build();
        try (val git = Git.open(clone.toFile())) {
            assertEquals(Constants.R_HEADS + "other", git.getRepository().getFullBranch());
            assertEquals(Constants.R_HEADS + "other", git.getRepository().getConfig().getString("branch", "other", "merge"));
            val paths = otherRepository.getObjectsInRepository().stream().map(GitRepository.GitObject::getPath).toList();
            assertEquals(List.of("branch.txt"), paths);
        } finally {
            otherRepository.destroy();
        }
    }

    @Test
    void verifyBuildFromEmptyRepository(@TempDir final Path directory) throws Throwable {
        val source = directory.resolve("source");
        val clone = directory.resolve("clone");
        Git.init().setInitialBranch("main").setDirectory(source.toFile()).call().close();
        val props = new GitServiceRegistryProperties();
        props.setRepositoryUrl(source.toUri().toString());
        props.setActiveBranch("main");
        props.getCloneDirectory().setLocation(new FileSystemResource(clone));

        val repository = GitRepositoryBuilder.newInstance(props).build();
        try (val git = Git.open(clone.toFile())) {
            assertEquals(Constants.R_HEADS + "main", git.getRepository().getFullBranch());
            assertTrue(repository.getObjectsInRepository().isEmpty());
            Files.writeString(clone.resolve("service.json"), "{}");
            repository.commitAll("Add service");
            assertNotNull(git.getRepository().exactRef(Constants.R_HEADS + "main"));
        } finally {
            repository.destroy();
        }
        val reopened = GitRepositoryBuilder.newInstance(props).build();
        try {
            val paths = reopened.getObjectsInRepository().stream().map(GitRepository.GitObject::getPath).toList();
            assertEquals(List.of("service.json"), paths);
        } finally {
            reopened.destroy();
        }
    }

    @Test
    void verifyBuildWithBadBranchButWithExistingDirectory(@TempDir final Path directory) throws Throwable {
        val source = directory.resolve("source");
        try (val git = Git.init().setInitialBranch("main").setDirectory(source.toFile()).call()) {
            git.commit().setSign(false).setMessage("Initial commit").call();
            git.tag().setName("missing").setAnnotated(false).call();
        }
        val props = new GitServiceRegistryProperties();
        props.setRepositoryUrl(source.toUri().toString());
        props.setActiveBranch("missing");
        props.getCloneDirectory().setLocation(new FileSystemResource(source));
        val builder = GitRepositoryBuilder.newInstance(props);
        assertThrows(IllegalArgumentException.class, builder::build);

        props.getCloneDirectory().setLocation(new FileSystemResource(directory.resolve("clone")));
        val cloneBuilder = GitRepositoryBuilder.newInstance(props);
        assertThrows(IllegalArgumentException.class, cloneBuilder::build);
    }

    @Test
    void verifyActiveBranchIsNotResolvedToTag(@TempDir final Path directory) throws Throwable {
        val source = directory.resolve("source");
        val clone = directory.resolve("clone");
        try (val git = Git.init().setInitialBranch("main").setDirectory(source.toFile()).call()) {
            git.commit().setSign(false).setMessage("Initial commit").call();
            git.checkout().setCreateBranch(true).setName("staging").call();
            Files.writeString(source.resolve("tagged.json"), "{}");
            git.add().addFilepattern("tagged.json").call();
            git.commit().setSign(false).setMessage("Tagged commit").call();
            git.tag().setName("main").setAnnotated(false).call();
            git.checkout().setName(Constants.R_HEADS + "main").call();
        }
        val props = new GitServiceRegistryProperties();
        props.setRepositoryUrl(source.toUri().toString());
        props.setActiveBranch("main");
        props.getCloneDirectory().setLocation(new FileSystemResource(clone));

        assertActiveBranchCheckedOut(props, clone);
        assertActiveBranchCheckedOut(props, clone);
        try (val git = Git.open(clone.toFile())) {
            assertNotNull(git.getRepository().exactRef(Constants.R_TAGS + "main"));
            git.checkout().setName(Constants.R_TAGS + "main").call();
        }
        assertActiveBranchCheckedOut(props, clone);
    }

    private static void assertActiveBranchCheckedOut(final BaseGitProperties props, final Path clone) throws Exception {
        val repository = GitRepositoryBuilder.newInstance(props).build();
        try (val git = Git.open(clone.toFile())) {
            assertEquals(Constants.R_HEADS + "main", git.getRepository().getFullBranch());
            assertTrue(repository.getObjectsInRepository().stream().noneMatch(object -> "tagged.json".equals(object.getPath())));
            assertFalse(Files.exists(clone.resolve("tagged.json")));
        } finally {
            repository.destroy();
        }
    }
}
