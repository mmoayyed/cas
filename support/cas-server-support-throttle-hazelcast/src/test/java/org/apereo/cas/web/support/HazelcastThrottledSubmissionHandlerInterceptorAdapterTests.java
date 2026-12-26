package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.config.CasHazelcastThrottlingAutoConfiguration;
import org.apereo.cas.config.CasHazelcastTicketRegistryAutoConfiguration;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.throttle.DefaultThrottledSubmissionHandlerInterceptorAdapter;
import org.apereo.cas.throttle.ThrottledRequestFilter;
import com.hazelcast.config.IndexConfig;
import com.hazelcast.config.IndexType;
import com.hazelcast.config.MapConfig;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.query.LocalIndexStats;
import lombok.Getter;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link HazelcastThrottledSubmissionHandlerInterceptorAdapterTests}, for authentication throttling that keeps
 * its records in a Hazelcast map through {@link HazelcastMapThrottledSubmissionsStore}, on an embedded member that
 * stays alone.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Tag("Hazelcast")
@ExtendWith(CasTestExtension.class)
@SpringBootTest(classes = {
    CasHazelcastTicketRegistryAutoConfiguration.class,
    CasHazelcastThrottlingAutoConfiguration.class,
    BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class
},
    properties = {
        "cas.ticket.registry.hazelcast.cluster.network.tcpip-enabled=false",
        "cas.ticket.registry.hazelcast.cluster.core.instance-name=throttle-interceptor-tests",
        "cas.authn.throttle.hazelcast.cluster.network.tcpip-enabled=false",
        "cas.authn.throttle.hazelcast.map-name=interceptorThrottledSubmissions",
        "cas.authn.throttle.core.username-parameter=username",
        "cas.authn.throttle.failure.range-seconds=3",
        "cas.authn.throttle.failure.threshold=3"
    })
@Getter
class HazelcastThrottledSubmissionHandlerInterceptorAdapterTests extends BaseThrottledSubmissionHandlerInterceptorAdapterTests {

    @Autowired
    @Qualifier(ThrottledSubmissionHandlerInterceptor.BEAN_NAME)
    private ThrottledSubmissionHandlerInterceptor throttle;

    @Autowired
    @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
    private ThrottledSubmissionsStore<ThrottledSubmission> throttleSubmissionStore;

    @Autowired
    @Qualifier("casTicketRegistryHazelcastInstance")
    private HazelcastInstance casTicketRegistryHazelcastInstance;

    @Autowired
    private CasConfigurationProperties casProperties;

    @Test
    void verifyThrottleKeepsRecordsInHazelcast() throws Throwable {
        assertInstanceOf(DefaultThrottledSubmissionHandlerInterceptorAdapter.class, throttle);
        assertInstanceOf(HazelcastMapThrottledSubmissionsStore.class, throttleSubmissionStore);
        verifyStoreKeepsFailuresAndLocks(throttleSubmissionStore);
    }

    /**
     * Locked records are counted by a query on the end of their lock, which leaves out records never locked and
     * records whose lock has closed. A username's records are found by the username as throttling compares usernames,
     * an address's by the address, and both together by the two, through the map's indexes on those fields.
     */
    @Test
    void verifyLockedRecordsCountedAndRecordsFoundThroughIndexes() {
        val mapName = "throttledSubmissions-" + UUID.randomUUID();
        casTicketRegistryHazelcastInstance.getConfig().addMapConfig(new MapConfig(mapName)
            .addIndexConfig(new IndexConfig(IndexType.HASH, HazelcastMapThrottledSubmissionsStore.FIELD_USERNAME_KEY))
            .addIndexConfig(new IndexConfig(IndexType.HASH, HazelcastMapThrottledSubmissionsStore.FIELD_CLIENT_IP_ADDRESS)));
        val map = casTicketRegistryHazelcastInstance.<String, ThrottledSubmission>getMap(mapName);
        try {
            val store = new HazelcastMapThrottledSubmissionsStore<>(map, casProperties);
            val now = ZonedDateTime.now(ZoneOffset.UTC);
            val username = "Indexed-" + UUID.randomUUID();
            store.put(newRecord("locked-here", username, "10.80.0.1").withExpiration(now.plusMinutes(5)));
            store.put(newRecord("locked-there", username, "10.80.0.2").withExpiration(now.plusMinutes(5)));
            store.put(newRecord("closed", "someone-" + username, "10.80.0.1").withExpiration(now.minusSeconds(5)));
            store.put(newRecord("failed", "someone-" + username, "10.80.0.3"));
            assertEquals(4, store.count());
            assertEquals(2, store.countLocked());

            val usernameKey = ThrottledRequestFilter.usernameKey(' ' + username.toUpperCase(Locale.ROOT) + ' ');
            assertEquals(Set.of("locked-here", "locked-there"), keysOf(store.find(usernameKey, null)));
            assertEquals(Set.of("locked-here", "closed"), keysOf(store.find(null, "10.80.0.1")));
            assertEquals(Set.of("locked-there"), keysOf(store.find(usernameKey, "10.80.0.2")));
            assertTrue(keysOf(store.find(usernameKey, "10.80.0.3")).isEmpty());
            val indexQueries = map.getLocalMapStats().getIndexStats().values().stream().mapToLong(LocalIndexStats::getQueryCount).sum();
            assertTrue(indexQueries > 0, () -> "Index queries: " + map.getLocalMapStats().getIndexStats());
            assertEquals(2, store.removeAll(usernameKey, null));
            assertEquals(2, store.count());
        } finally {
            map.destroy();
        }
    }

    private static ThrottledSubmission newRecord(final String key, final String username, final String address) {
        return ThrottledSubmission.builder()
            .id(UUID.randomUUID().toString())
            .key(key)
            .username(username)
            .clientIpAddress(address)
            .failures(1)
            .value(ZonedDateTime.now(ZoneOffset.UTC).plusMinutes(1))
            .build();
    }

    private static Set<String> keysOf(final Stream<ThrottledSubmission> submissions) {
        return submissions.map(ThrottledSubmission::getKey).collect(Collectors.toSet());
    }
}
