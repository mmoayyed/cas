package org.apereo.cas.version;

import module java.base;
import org.apereo.cas.config.CasJaversAutoConfiguration;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.model.support.javers.JaversJdbcProperties;
import org.apereo.cas.configuration.support.JpaBeans;
import org.apereo.cas.services.DefaultRegisteredServiceProperty;
import org.apereo.cas.services.DenyAllAttributeReleasePolicy;
import org.apereo.cas.services.RegisteredService;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.services.ReturnAllowedAttributeReleasePolicy;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.util.junit.EnabledIfListeningOnPort;
import lombok.val;
import org.javers.common.exception.JaversException;
import org.javers.core.JaversBuilder;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.context.scope.refresh.RefreshScope;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.context.TestPropertySource;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Handles tests for the service history that {@link CasJaversAutoConfiguration} keeps in a SQL database.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Tag("JDBC")
@ExtendWith(CasTestExtension.class)
@SpringBootTest(classes = BaseEntityHistoryTests.SharedTestConfiguration.class)
@EnableConfigurationProperties(CasConfigurationProperties.class)
class EntityHistoryRepositoryJdbcTests {

    abstract static class BaseJdbcTests {
        @Autowired
        @Qualifier("objectVersionRepository")
        protected EntityHistoryRepository objectVersionRepository;

        @Autowired
        @Qualifier(ServicesManager.BEAN_NAME)
        protected ServicesManager servicesManager;

        @Test
        void verifyHistory() {
            val service = RegisteredServiceTestUtils.getRegisteredService(UUID.randomUUID().toString());
            service.setDescription("Original service");
            service.setAttributeReleasePolicy(new ReturnAllowedAttributeReleasePolicy(List.of("mail", "uid")));
            servicesManager.save(service);
            service.setDescription("Updated service");
            service.setAttributeReleasePolicy(new DenyAllAttributeReleasePolicy());
            servicesManager.save(service);

            val history = objectVersionRepository.getHistory(service);
            assertEquals(2, history.size());
            assertEquals(service, history.getFirst().entity());
            val original = assertInstanceOf(RegisteredService.class, history.getLast().entity());
            assertEquals("Original service", original.getDescription());
            val policy = assertInstanceOf(ReturnAllowedAttributeReleasePolicy.class, original.getAttributeReleasePolicy());
            assertEquals(List.of("mail", "uid"), policy.getAllowedAttributes());
            assertEquals(List.of(history.getFirst()), objectVersionRepository.getHistory(service, 1));
            assertTrue(objectVersionRepository.getChangelog(service).contains("Updated service"));
        }

        @Test
        void verifyDeletion() {
            val service = RegisteredServiceTestUtils.getRegisteredService(UUID.randomUUID().toString());
            service.setName("DeletedExample");
            servicesManager.save(service);
            service.setDescription("Before deleting");
            servicesManager.save(service);
            servicesManager.delete(service);

            val id = String.valueOf(service.getId());
            val deleted = objectVersionRepository.getDeletedVersion(id).orElseThrow();
            assertEquals("Before deleting", ((RegisteredService) deleted.entity()).getDescription());
            val changes = objectVersionRepository.getRecentChanges(20)
                .stream()
                .filter(change -> change.id().equals(id))
                .toList();
            assertEquals(List.of("deleted", "updated", "created"), changes.stream().map(EntityChange::action).toList());
            assertTrue(changes.stream().allMatch(change -> "DeletedExample".equals(change.name())));
        }

        /**
         * A change that cannot be recorded, here for a property whose name is too long for the history, leaves nothing
         * behind, gives its connection back, and does not get in the way of the next change to the same service. There
         * are more failures than connections in the pool.
         */
        @Test
        void verifyFailedChangeIsRolledBack() {
            val service = RegisteredServiceTestUtils.getRegisteredService(UUID.randomUUID().toString());
            service.setProperties(Map.of("x".repeat(300), new DefaultRegisteredServiceProperty("value")));
            for (var i = 0; i < 25; i++) {
                assertThrows(JaversException.class, () -> objectVersionRepository.save(service));
            }
            assertTrue(objectVersionRepository.getHistory(service).isEmpty());
            service.setProperties(Map.of("name", new DefaultRegisteredServiceProperty("value")));
            objectVersionRepository.save(service);
            assertEquals(1, objectVersionRepository.getHistory(service).size());
        }
    }

    @Nested
    @TestPropertySource(properties = {
        "cas.javers.jdbc.driver-class=org.h2.Driver",
        "cas.javers.jdbc.url=jdbc:h2:mem:javers;DB_CLOSE_DELAY=-1"
    })
    class H2Tests extends BaseJdbcTests {
        @Autowired
        @Qualifier("javersMongoDatabaseFactory")
        private MongoDatabaseFactory javersMongoDatabaseFactory;

        @Autowired
        @Qualifier("mongoTemplate")
        private MongoTemplate mongoTemplate;

        /**
         * The MongoDb factory that the Javers and Spring Boot MongoDb auto-configurations need connects to nothing:
         * Spring Boot builds its template from it, and any use of a database is refused.
         */
        @Test
        void verifyMongoDbIsNotUsed() {
            assertInstanceOf(UnavailableMongoDatabaseFactory.class, javersMongoDatabaseFactory);
            assertSame(javersMongoDatabaseFactory, mongoTemplate.getMongoDatabaseFactory());
            assertNotNull(javersMongoDatabaseFactory.getExceptionTranslator());
            assertThrows(DataAccessResourceFailureException.class, javersMongoDatabaseFactory::getMongoDatabase);
        }

        @Test
        void verifyUnsupportedDatabase() throws Throwable {
            val properties = new JaversJdbcProperties();
            val dataSource = JpaBeans.newDataSource(properties);
            try {
                val error = assertThrows(IllegalArgumentException.class, () -> JaversJdbcFactory.newJavers(JaversBuilder.javers(),
                    dataSource, new DataSourceTransactionManager(dataSource), properties));
                assertTrue(error.getMessage().contains("HSQL"));
            } finally {
                dataSource.destroy();
            }
        }

        @Test
        void verifySchemaIsLeftAlone() throws Throwable {
            val properties = new JaversJdbcProperties();
            properties.setDriverClass("org.h2.Driver")
                .setUrl("jdbc:h2:mem:%s;DB_CLOSE_DELAY=-1".formatted(UUID.randomUUID()))
                .setDdlAuto("none");
            val service = RegisteredServiceTestUtils.getRegisteredService(UUID.randomUUID().toString());
            val dataSource = JpaBeans.newDataSource(properties);
            try {
                val javers = JaversJdbcFactory.newJavers(JaversBuilder.javers(), dataSource,
                    new DataSourceTransactionManager(dataSource), properties);
                assertThrows(JaversException.class, () -> javers.commit("casuser", service));
            } finally {
                dataSource.destroy();
            }
        }
    }

    @Nested
    @Tag("Postgres")
    @EnabledIfListeningOnPort(port = 5432)
    @TestPropertySource(properties = {
        "cas.javers.jdbc.user=postgres",
        "cas.javers.jdbc.password=password",
        "cas.javers.jdbc.driver-class=org.postgresql.Driver",
        "cas.javers.jdbc.url=jdbc:postgresql://localhost:5432/services"
    })
    class PostgresTests extends BaseJdbcTests {
    }

    @Nested
    @Tag("MySQL")
    @EnabledIfListeningOnPort(port = 3306)
    @TestPropertySource(properties = {
        "cas.javers.jdbc.user=root",
        "cas.javers.jdbc.password=password",
        "cas.javers.jdbc.driver-class=com.mysql.cj.jdbc.Driver",
        "cas.javers.jdbc.url=jdbc:mysql://localhost:3306/cas?allowPublicKeyRetrieval=true&characterEncoding=UTF-8&useSSL=FALSE"
    })
    class MySQLTests extends BaseJdbcTests {
    }

    /**
     * A refresh closes the connections of the repository it replaces: later changes go to the new one, and the history
     * recorded before the refresh is still there. The MongoDb storage may also be switched off explicitly.
     */
    @Nested
    @TestPropertySource(properties = {
        "CasFeatureModule.Audit.javers-mongo.enabled=false",
        "cas.javers.jdbc.driver-class=org.h2.Driver",
        "cas.javers.jdbc.url=jdbc:h2:mem:javers-refresh;DB_CLOSE_DELAY=-1"
    })
    class RefreshTests {
        @Autowired
        @Qualifier("refreshScope")
        private RefreshScope refreshScope;

        @Autowired
        @Qualifier("objectVersionRepository")
        private ObjectProvider<EntityHistoryRepository> objectVersionRepository;

        @Autowired
        @Qualifier(ServicesManager.BEAN_NAME)
        private ObjectProvider<ServicesManager> servicesManager;

        @Test
        void verifyRefresh() {
            val repository = objectVersionRepository.getObject();
            val service = RegisteredServiceTestUtils.getRegisteredService(UUID.randomUUID().toString());
            servicesManager.getObject().save(service);
            refreshScope.refreshAll();
            assertNotSame(repository, objectVersionRepository.getObject());
            service.setDescription("Changed after the refresh");
            servicesManager.getObject().save(service);
            assertEquals(2, objectVersionRepository.getObject().getHistory(service).size());
        }
    }
}
