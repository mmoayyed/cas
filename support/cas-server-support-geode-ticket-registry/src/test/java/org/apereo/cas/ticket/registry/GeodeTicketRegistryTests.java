package org.apereo.cas.ticket.registry;

import module java.base;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.config.CasGeodeTicketRegistryAutoConfiguration;
import org.apereo.cas.ha.ClusterTopologyManager;
import org.apereo.cas.ticket.TicketGrantingTicket;
import org.apereo.cas.ticket.TicketGrantingTicketImpl;
import org.apereo.cas.ticket.expiration.NeverExpiresExpirationPolicy;
import org.apereo.cas.util.TicketGrantingTicketIdGenerator;
import lombok.Getter;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.test.context.TestPropertySource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit test for {@link GeodeTicketRegistry}.
 *
 * @author Misagh Moayyed
 * @since 7.3.0
 */
@Tag("Tickets")
@ImportAutoConfiguration(CasGeodeTicketRegistryAutoConfiguration.class)
@TestPropertySource(properties = "cas.ticket.registry.geode.locators=none")
@Getter
@ResourceLock("ticketRegistry:geode")
class GeodeTicketRegistryTests extends BaseTicketRegistryTests {
    @Autowired
    @Qualifier(TicketRegistry.BEAN_NAME)
    private TicketRegistry newTicketRegistry;

    @Autowired
    @Qualifier("geodeClusterTopologyManager")
    private ClusterTopologyManager geodeClusterTopologyManager;

    @RepeatedTest(1)
    void verifyOperation() throws Exception {
        val results = geodeClusterTopologyManager.discoverMembers();
        assertFalse(results.isEmpty());
    }

    /**
     * A query of one ticket type with a filter is answered from that type's own storage, read until the number asked for
     * match: the registry is never streamed as a whole, which reads and decodes every ticket of every type.
     *
     * @throws Throwable in case of failure
     */
    @RepeatedTest(1)
    void verifyTypedFilteredQueryReadsOnlyThatType() throws Throwable {
        val principal = UUID.randomUUID().toString();
        val ids = new HashSet<String>();
        for (var i = 0; i < 3; i++) {
            val ticketGrantingTicketId = new TicketGrantingTicketIdGenerator(10, StringUtils.EMPTY).getNewTicketId(TicketGrantingTicket.PREFIX);
            ids.add(ticketGrantingTicketId);
            getNewTicketRegistry().addTicket(new TicketGrantingTicketImpl(ticketGrantingTicketId,
                CoreAuthenticationTestUtils.getAuthentication(principal), NeverExpiresExpirationPolicy.INSTANCE));
        }
        val registry = spy(getNewTicketRegistry());
        val criteria = new TicketRegistryQueryCriteria()
            .setType(TicketGrantingTicket.PREFIX)
            .setCount(2)
            .setFilter(ticket -> ids.contains(ticket.getId()));
        val results = registry.query(criteria);
        assertEquals(2, results.size());
        assertTrue(results.stream().map(TicketGrantingTicket.class::cast).allMatch(ticket -> ids.contains(ticket.getId())));
        verify(registry, never()).stream(any());
        assertEquals(3, registry.query(criteria.withCount(0)).size());
    }
}
