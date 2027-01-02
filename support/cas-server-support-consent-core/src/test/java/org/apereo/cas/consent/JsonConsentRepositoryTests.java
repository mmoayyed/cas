package org.apereo.cas.consent;

import module java.base;
import org.apereo.cas.test.CasTestExtension;
import lombok.Getter;
import lombok.val;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.FileSystemResource;
import static org.awaitility.Awaitility.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link JsonConsentRepositoryTests}.
 *
 * @author Misagh Moayyed
 * @since 5.3.0
 */
@SpringBootTest(classes = BaseConsentRepositoryTests.SharedTestConfiguration.class,
    properties = "cas.consent.json.location=file://${java.io.tmpdir}/ConsentRepository.json")
@Getter
@Tag("FileSystem")
@ExtendWith(CasTestExtension.class)
class JsonConsentRepositoryTests extends BaseConsentRepositoryTests {
    private static final Path JSON_FILE = Path.of(System.getProperty("java.io.tmpdir"), "ConsentRepository.json");

    @Autowired
    @Qualifier(ConsentRepository.BEAN_NAME)
    protected ConsentRepository repository;

    @BeforeAll
    public static void beforeAll() throws Exception {
        Files.deleteIfExists(JSON_FILE);
    }

    /**
     * The configured file is used even when it does not exist yet: CAS creates it with the first decision, rather than
     * keeping decisions in memory.
     *
     * @throws Throwable in case of failure
     */
    @Test
    void verifyDecisionsAreWrittenToNewFile() throws Throwable {
        val user = UUID.randomUUID().toString();
        repository.storeConsentDecision(BUILDER.build(SVC, REG_SVC, user, ATTR));
        assertTrue(readPrincipals(new FileSystemResource(JSON_FILE)).contains(user));
    }

    @Test
    void verifyConsentDecisionId() throws Throwable {
        val user = UUID.randomUUID().toString();
        val repo = getRepository();
        val decision = repo.storeConsentDecision(BUILDER.build(SVC, REG_SVC, user, ATTR));
        assertNotNull(decision);
        assertTrue(decision.getId() > 0);
        await().untilAsserted(() -> assertTrue(repo.findConsentDecisions(user)
            .stream().anyMatch(desc -> desc.getId() == decision.getId())));
    }

    @Test
    void verifyDisposedRepository() throws Throwable {
        val repo = new JsonConsentRepository(new FileSystemResource(Files.createTempFile("records", ".json").toFile()));
        assertNotNull(repo.getWatcherService());
        assertDoesNotThrow(repo::destroy);
    }

    @Test
    void verifyDecisionsAreReadBack() throws Throwable {
        val resource = new FileSystemResource(Files.createTempFile("consent", ".json").toFile());
        val principals = IntStream.range(0, 50).mapToObj(_ -> UUID.randomUUID().toString()).collect(Collectors.toSet());
        val repo = new JsonConsentRepository(resource);
        try {
            for (val principal : principals) {
                repo.storeConsentDecision(BUILDER.build(SVC, REG_SVC, principal, ATTR));
            }
            assertEquals(principals, readPrincipals(resource));
        } finally {
            repo.destroy();
        }
    }

    @Test
    void verifyDocumentedRecordIsRead() throws Throwable {
        val file = Files.createTempFile("consent", ".json");
        Files.writeString(file, """
            [{
               "id": 1000,
               "principal": "casuser",
               "service": "https://google.com",
               "createdDate": [ 2017, 7, 10, 14, 10, 17 ],
               "options": "ATTRIBUTE_NAME",
               "reminder": 14,
               "reminderTimeUnit": "DAYS",
               "attributes": "..."
            }]
            """);
        assertEquals(Set.of("casuser"), readPrincipals(new FileSystemResource(file.toFile())));
    }

    @Test
    void verifyDamagedFileIsReported() throws Throwable {
        val file = Files.createTempFile("consent", ".json");
        Files.writeString(file, "[{ damaged");
        val resource = new FileSystemResource(file.toFile());
        assertThrows(Exception.class, () -> new JsonConsentRepository(resource));
        assertEquals("[{ damaged", Files.readString(file));
    }

    @Test
    void verifyDecisionsOutliveDamagedFile() throws Throwable {
        val file = Files.createTempFile("consent", ".json");
        val resource = new FileSystemResource(file.toFile());
        val repo = new JsonConsentRepository(resource);
        try {
            val first = UUID.randomUUID().toString();
            val second = UUID.randomUUID().toString();
            repo.storeConsentDecision(BUILDER.build(SVC, REG_SVC, first, ATTR));
            Files.writeString(file, "}{ damaged", StandardOpenOption.APPEND);
            await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(5))
                .until(() -> repo.findConsentDecisions(first).size() == 1);
            repo.storeConsentDecision(BUILDER.build(SVC, REG_SVC, second, ATTR));
            await().untilAsserted(() -> assertEquals(Set.of(first, second), readPrincipals(resource)));
        } finally {
            repo.destroy();
        }
    }

    private static Set<String> readPrincipals(final FileSystemResource resource) {
        val repo = new JsonConsentRepository(resource);
        try {
            return repo.findConsentDecisions().stream().map(ConsentDecision::getPrincipal).collect(Collectors.toSet());
        } finally {
            repo.destroy();
        }
    }
}
