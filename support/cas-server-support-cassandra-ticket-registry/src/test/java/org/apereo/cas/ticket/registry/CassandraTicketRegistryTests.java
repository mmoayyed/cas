package org.apereo.cas.ticket.registry;

import module java.base;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.cassandra.CassandraSessionFactory;
import org.apereo.cas.config.CassandraTicketRegistryAutoConfiguration;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.ticket.Ticket;
import org.apereo.cas.ticket.TicketGrantingTicketImpl;
import org.apereo.cas.ticket.expiration.NeverExpiresExpirationPolicy;
import org.apereo.cas.util.junit.EnabledIfListeningOnPort;
import lombok.Getter;
import lombok.val;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.test.context.TestPropertySource;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link CassandraTicketRegistryTests}.
 *
 * @author Misagh Moayyed
 * @since 6.1.0
 */
@EnableConfigurationProperties(CasConfigurationProperties.class)
@ImportAutoConfiguration(CassandraTicketRegistryAutoConfiguration.class)
@TestPropertySource(
    properties = {
        "cas.ticket.registry.cassandra.keyspace=cas",
        "cas.ticket.registry.cassandra.local-dc=datacenter1",
        "cas.ticket.registry.cassandra.drop-tables-on-startup=true",
        "cas.ticket.registry.cassandra.ssl-protocols=TLSv1.2",
        "cas.http-client.host-name-verifier=none"
    })
@Tag("Cassandra")
@Tag("TicketRegistryTestWithEncryption")
@Tag("SkipClearingTicketRegistry")
@EnabledIfListeningOnPort(port = 9042)
@Getter
class CassandraTicketRegistryTests extends BaseTicketRegistryTests {
    @Autowired
    @Qualifier(TicketRegistry.BEAN_NAME)
    private TicketRegistry newTicketRegistry;

    @Autowired
    private CasConfigurationProperties casConfigurationProperties;

    @Autowired
    @Qualifier("cassandraTicketRegistrySessionFactory")
    private CassandraSessionFactory cassandraTicketRegistrySessionFactory;

    @Override
    protected boolean isCipherExecutorOwnedByContext() {
        return true;
    }

    @Override
    protected boolean canTicketRegistryReportMissingTicketOnDelete() {
        return false;
    }

    @RepeatedTest(1)
    void verifyFails() {
        assertDoesNotThrow(() -> newTicketRegistry.addTicket((Ticket) null));
    }

    @RepeatedTest(1)
    void verifyTicketIsFoundByItsOwnIdentifier() throws Throwable {
        val first = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
            CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString()), NeverExpiresExpirationPolicy.INSTANCE);
        val second = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
            CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString()), NeverExpiresExpirationPolicy.INSTANCE);
        newTicketRegistry.addTicket(first);
        newTicketRegistry.addTicket(second);
        assertEquals(first.getId(), newTicketRegistry.getTicket(first.getId()).getId());
        assertEquals(second.getId(), newTicketRegistry.getTicket(second.getId()).getId());
        assertNull(newTicketRegistry.getTicket(TestTicketIdentifiers.generate().ticketGrantingTicketId()));
    }

    @RepeatedTest(1)
    void verifyAnotherNodeStartingKeepsTicketsQueryable() throws Throwable {
        val principal = UUID.randomUUID().toString();
        val ticket = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
            CoreAuthenticationTestUtils.getAuthentication(principal), NeverExpiresExpirationPolicy.INSTANCE);
        newTicketRegistry.addTicket(ticket);
        val cassandra = casConfigurationProperties.getTicket().getRegistry().getCassandra();
        cassandra.setDropTablesOnStartup(false);
        try {
            CassandraTicketRegistry.createTables(cassandraTicketRegistrySessionFactory, ticketCatalog, cassandra);
            CassandraTicketRegistry.createTables(cassandraTicketRegistrySessionFactory, ticketCatalog, cassandra);
        } finally {
            cassandra.setDropTablesOnStartup(true);
        }
        assertEquals(ticket.getId(), newTicketRegistry.getTicket(ticket.getId()).getId());
        assertEquals(1, newTicketRegistry.countSessionsFor(principal));
    }

    /**
     * The tables are created, and dropped first when configured to, once per application context by a singleton
     * that the refresh-scoped registry depends on, so rebuilding the registry on a configuration refresh drops nothing.
     */
    @RepeatedTest(1)
    void verifyTablesCreatedOncePerContext() {
        val beanFactory = applicationContext.getBeanFactory();
        assertTrue(beanFactory.getBeanDefinition("cassandraTicketRegistryInitializer").isSingleton());
        assertTrue(List.of(Objects.requireNonNull(beanFactory.getBeanDefinition(TicketRegistry.BEAN_NAME).getDependsOn()))
            .contains("cassandraTicketRegistryInitializer"));
    }
}
