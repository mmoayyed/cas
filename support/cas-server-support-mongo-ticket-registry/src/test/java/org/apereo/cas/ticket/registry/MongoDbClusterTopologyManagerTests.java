package org.apereo.cas.ticket.registry;

import module java.base;
import org.apereo.cas.config.CasMongoDbCoreAutoConfiguration;
import org.apereo.cas.config.CasMongoDbTicketRegistryAutoConfiguration;
import org.apereo.cas.configuration.model.support.consent.MongoDbConsentProperties;
import org.apereo.cas.configuration.model.support.mongo.serviceregistry.MongoDbServiceRegistryProperties;
import org.apereo.cas.ha.ClusterMember;
import org.apereo.cas.ha.ClusterTopologyManager;
import org.apereo.cas.mongo.MongoDbClientRegistry;
import org.apereo.cas.mongo.MongoDbClusterTopologyManager;
import org.apereo.cas.mongo.MongoDbConnectionFactory;
import org.apereo.cas.util.junit.EnabledIfListeningOnPort;
import lombok.val;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoOperations;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link MongoDbClusterTopologyManagerTests}.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@Tag("MongoDb")
class MongoDbClusterTopologyManagerTests {
    private static final String REPLICA_SET = "mongodb://root:secret@localhost:37017,localhost:37018,localhost:37019/cas?authSource=admin&replicaSet=rs0";

    private static List<ClusterMember> membersAt(final ClusterTopologyManager manager, final String address) throws Exception {
        return manager.discoverMembers()
            .stream()
            .filter(member -> address.equals(member.getAddress()))
            .map(ClusterMember.class::cast)
            .toList();
    }

    @Nested
    @SpringBootTest(
        classes = {
            CasMongoDbCoreAutoConfiguration.class,
            CasMongoDbTicketRegistryAutoConfiguration.class,
            BaseTicketRegistryTests.SharedTestConfiguration.class
        },
        properties = "cas.ticket.registry.mongo.client-uri=" + REPLICA_SET)
    @EnabledIfListeningOnPort(port = {37017, 37018, 37019})
    class ReplicaSetTests {
        @Autowired
        @Qualifier("mongoDbClusterTopologyManager")
        private ClusterTopologyManager mongoDbClusterTopologyManager;

        @Autowired
        @Qualifier("mongoDbTicketRegistryTemplate")
        private MongoOperations mongoDbTicketRegistryTemplate;

        @Test
        void verifyMembersOfEveryFeature() throws Exception {
            assertNotNull(mongoDbTicketRegistryTemplate);
            val properties = new MongoDbServiceRegistryProperties();
            properties.setClientUri("mongodb://root:secret@localhost:37018/cas?authSource=admin&replicaSet=rs0");
            try (val _ = new MongoDbConnectionFactory().buildMongoDbClient(properties)) {
                val members = mongoDbClusterTopologyManager.discoverMembers()
                    .stream()
                    .filter(member -> "rs0".equals(member.getAttributes().get("replicaSet")))
                    .toList();
                assertEquals(3, members.size());
                assertEquals(3, members.stream().map(ClusterMember::getAddress).distinct().count());
                members.forEach(member -> {
                    assertEquals("MongoDB", member.getOwner());
                    assertTrue(member.isStatus());
                    val usedBy = (Collection<?>) member.getAttributes().get("usedBy");
                    assertTrue(usedBy.containsAll(List.of("Ticket Registry", "Service Registry")));
                });
            }
        }
    }

    @Nested
    class UnreachableServerTests {
        @Test
        void verifyUnreachableDeployment() throws Exception {
            val properties = new MongoDbConsentProperties();
            properties.setClientUri("mongodb://localhost:1/cas?serverSelectionTimeoutMS=500&connectTimeoutMS=500");
            try (val _ = new MongoDbConnectionFactory().buildMongoDbClient(properties)) {
                val members = membersAt(new MongoDbClusterTopologyManager(), "localhost:1");
                assertEquals(1, members.size());
                val member = members.getFirst();
                assertFalse(member.isStatus());
                assertNotNull(member.getDescription());
                assertEquals(List.of("Consent"), member.getAttributes().get("usedBy"));
            }
        }

        @Test
        void verifyClosedClientIsLeftOut() throws Exception {
            val properties = new MongoDbConsentProperties();
            properties.setClientUri("mongodb://localhost:2/cas?serverSelectionTimeoutMS=500&connectTimeoutMS=500");
            val client = new MongoDbConnectionFactory().buildMongoDbClient(properties);
            assertTrue(MongoDbClientRegistry.registered().stream().anyMatch(registered -> client.equals(registered.client())));
            client.close();
            assertTrue(MongoDbClientRegistry.registered().stream().noneMatch(registered -> client.equals(registered.client())));
            assertTrue(membersAt(new MongoDbClusterTopologyManager(), "localhost:2").isEmpty());
        }
    }
}
