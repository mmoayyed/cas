package org.apereo.cas.ticket.registry;

import module java.base;
import org.apereo.cas.config.CasMongoDbCoreAutoConfiguration;
import org.apereo.cas.config.CasMongoDbTicketRegistryAutoConfiguration;
import org.apereo.cas.configuration.model.core.events.MongoDbEventsProperties;
import org.apereo.cas.configuration.model.support.consent.MongoDbConsentProperties;
import org.apereo.cas.configuration.model.support.mongo.serviceregistry.MongoDbServiceRegistryProperties;
import org.apereo.cas.ha.ClusterMember;
import org.apereo.cas.ha.ClusterTopologyManager;
import org.apereo.cas.mongo.MongoDbClientRegistry;
import org.apereo.cas.mongo.MongoDbClusterTopologyManager;
import org.apereo.cas.mongo.MongoDbConnectionFactory;
import org.apereo.cas.util.junit.EnabledIfListeningOnPort;
import lombok.val;
import org.bson.Document;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoOperations;
import static org.awaitility.Awaitility.*;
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

        @Test
        void verifyEveryClientOfDeploymentIsAsked() throws Exception {
            val username = "topology-" + UUID.randomUUID();
            mongoDbTicketRegistryTemplate.executeCommand(new Document("createUser", username)
                .append("pwd", "secret")
                .append("roles", List.of(new Document("role", "readWrite").append("db", "cas")))
                .append("writeConcern", new Document("w", 3).append("wtimeout", 10_000)));
            try {
                val restrictedProperties = new MongoDbEventsProperties();
                restrictedProperties.setClientUri("mongodb://%s:secret@localhost:37019/cas?authSource=cas&replicaSet=rs0".formatted(username));
                val rootProperties = new MongoDbConsentProperties();
                rootProperties.setClientUri("mongodb://root:secret@localhost:37019/cas?authSource=admin&replicaSet=rs0");
                val factory = new MongoDbConnectionFactory();
                try (val restricted = factory.buildMongoDbClient(restrictedProperties);
                     val root = factory.buildMongoDbClient(rootProperties)) {
                    val restrictedOnly = new MongoDbClusterTopologyManager(
                        () -> List.of(new MongoDbClientRegistry.RegisteredClient(restricted, "Events"))).discoverMembers();
                    assertEquals(3, restrictedOnly.size());
                    assertTrue(restrictedOnly.stream().anyMatch(ClusterMember::isStatus));
                    restrictedOnly.forEach(member -> {
                        assertFalse(member.getAttributes().containsKey("self"));
                        assertTrue(Set.of("PRIMARY", "SECONDARY", "UNKNOWN").contains(member.getAttributes().get("state")));
                        assertEquals(List.of("Events"), member.getAttributes().get("usedBy"));
                    });

                    val bothClients = new MongoDbClusterTopologyManager(() -> List.of(
                        new MongoDbClientRegistry.RegisteredClient(restricted, "Events"),
                        new MongoDbClientRegistry.RegisteredClient(root, "Consent"))).discoverMembers();
                    assertEquals(3, bothClients.size());
                    bothClients.forEach(member -> {
                        assertTrue(member.isStatus());
                        assertTrue(member.getAttributes().containsKey("self"));
                        assertEquals(List.of("Consent", "Events"), member.getAttributes().get("usedBy"));
                    });
                }
            } finally {
                mongoDbTicketRegistryTemplate.executeCommand(new Document("dropUser", username));
            }
        }
    }

    @Nested
    @EnabledIfListeningOnPort(port = 27017)
    class StandaloneServerTests {
        @Test
        void verifyStandaloneServerIsListed() throws Exception {
            val properties = new MongoDbConsentProperties();
            properties.setClientUri("mongodb://root:secret@localhost:27017/admin");
            try (val client = new MongoDbConnectionFactory().buildMongoDbClient(properties)) {
                val members = new MongoDbClusterTopologyManager(
                    () -> List.of(new MongoDbClientRegistry.RegisteredClient(client, "Consent"))).discoverMembers();
                assertEquals(1, members.size());
                val member = members.getFirst();
                assertEquals("MongoDB", member.getOwner());
                assertEquals("localhost:27017", member.getAddress());
                assertTrue(member.isStatus());
                assertEquals("STANDALONE", member.getAttributes().get("state"));
                assertFalse(member.getAttributes().containsKey("replicaSet"));
                assertEquals(List.of("Consent"), member.getAttributes().get("usedBy"));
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
                val members = membersAt(new MongoDbClusterTopologyManager(MongoDbClientRegistry::registered), "localhost:1");
                assertEquals(1, members.size());
                val member = members.getFirst();
                assertFalse(member.isStatus());
                assertNotNull(member.getDescription());
                assertEquals(List.of("Consent"), member.getAttributes().get("usedBy"));
            }
        }

        /**
         * A closed client is left out once its cluster reports the closing, which the driver delivers on its own thread
         * shortly after the client is closed.
         *
         * @throws Exception the exception
         */
        @Test
        void verifyClosedClientIsLeftOut() throws Exception {
            val properties = new MongoDbConsentProperties();
            properties.setClientUri("mongodb://localhost:2/cas?serverSelectionTimeoutMS=500&connectTimeoutMS=500");
            val client = new MongoDbConnectionFactory().buildMongoDbClient(properties);
            assertTrue(MongoDbClientRegistry.registered().stream().anyMatch(registered -> client.equals(registered.client())));
            client.close();
            await().atMost(Duration.ofSeconds(10))
                .until(() -> MongoDbClientRegistry.registered().stream().noneMatch(registered -> client.equals(registered.client())));
            assertTrue(membersAt(new MongoDbClusterTopologyManager(MongoDbClientRegistry::registered), "localhost:2").isEmpty());
        }
    }
}
