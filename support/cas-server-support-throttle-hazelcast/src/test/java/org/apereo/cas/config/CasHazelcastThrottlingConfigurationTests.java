package org.apereo.cas.config;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.throttle.ConcurrentThrottledSubmissionsStore;
import org.apereo.cas.util.spring.boot.SpringBootTestAutoConfigurations;
import org.apereo.cas.web.support.BaseThrottledSubmissionHandlerInterceptorAdapterTests;
import org.apereo.cas.web.support.HazelcastMapThrottledSubmissionsStore;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import com.hazelcast.config.Config;
import com.hazelcast.config.MapConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import lombok.val;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.NestedTestConfiguration;
import static org.awaitility.Awaitility.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link CasHazelcastThrottlingConfigurationTests}.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@SpringBootTestAutoConfigurations
@SpringBootTest(classes = {
    CasHazelcastTicketRegistryAutoConfiguration.class,
    CasCoreWebAutoConfiguration.class,
    CasCoreAutoConfiguration.class,
    CasCoreLogoutAutoConfiguration.class,
    CasCoreAuthenticationAutoConfiguration.class,
    CasCoreServicesAutoConfiguration.class,
    CasCoreUtilAutoConfiguration.class,
    CasCoreNotificationsAutoConfiguration.class,
    CasCoreTicketsAutoConfiguration.class,
    CasHazelcastThrottlingAutoConfiguration.class
},
    properties = {
        "cas.authn.throttle.hazelcast.cluster.network.port=5710",
        "cas.authn.throttle.hazelcast.cluster.network.tcpip-enabled=false",
        "cas.ticket.registry.hazelcast.cluster.network.tcpip-enabled=false",
        "cas.authn.throttle.hazelcast.cluster.core.instance-name=throttlehzstore",
        "cas.authn.throttle.hazelcast.map-name=casThrottledSubmissions",
        "cas.authn.throttle.failure.threshold=3",
        "cas.authn.throttle.failure.range-seconds=60"
    })
@Tag("Hazelcast")
@ExtendWith(CasTestExtension.class)
class CasHazelcastThrottlingConfigurationTests {

    @Autowired
    @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
    private ThrottledSubmissionsStore<ThrottledSubmission> throttleSubmissionStore;

    @Autowired
    private CasConfigurationProperties casProperties;

    @Autowired
    @Qualifier("casTicketRegistryHazelcastInstance")
    private HazelcastInstance casTicketRegistryHazelcastInstance;

    /**
     * An entry lasts through its whole lock window rather than the time the map keeps idle entries, and an entry that
     * changes after cleanup evaluated it is not removed on the strength of its old value. Failed attempts are kept in
     * the map the configuration names.
     */
    @Test
    void verifyLockOutlivesIdleTimeAndCleanup() {
        assertTrue(casTicketRegistryHazelcastInstance.getConfig().getMapConfigs().containsKey("casThrottledSubmissions"));
        assertEquals(0, casTicketRegistryHazelcastInstance.getConfig().getMapConfig("casThrottledSubmissions").getMaxIdleSeconds());
        val stored = ThrottledSubmission.builder().key(UUID.randomUUID().toString()).build();
        throttleSubmissionStore.put(stored);
        assertTrue(casTicketRegistryHazelcastInstance.getMap("casThrottledSubmissions").containsKey(stored.getKey()));
        throttleSubmissionStore.remove(stored.getKey());
        val mapName = "ipMap-" + UUID.randomUUID();
        casTicketRegistryHazelcastInstance.getConfig().addMapConfig(new MapConfig(mapName).setMaxIdleSeconds(30));
        val map = casTicketRegistryHazelcastInstance.<String, ThrottledSubmission>getMap(mapName);
        val store = new HazelcastMapThrottledSubmissionsStore<>(map, casProperties);
        val key = UUID.randomUUID().toString();
        store.put(ThrottledSubmission.builder()
            .key(key)
            .expiration(ZonedDateTime.now(ZoneOffset.UTC).plusMinutes(10))
            .build());
        assertTrue(map.getEntryView(key).getTtl() > Duration.ofMinutes(9).toMillis());
        assertTrue(map.getEntryView(key).getMaxIdle() > Duration.ofMinutes(9).toMillis());

        val renewed = ThrottledSubmission.builder().key(key).expiration(ZonedDateTime.now(ZoneOffset.UTC).plusMinutes(20)).build();
        store.removeIf(entry -> {
            if (entry.getKey().equals(key)) {
                store.put(renewed);
                return true;
            }
            return false;
        });
        assertEquals(renewed, store.get(key));
        map.destroy();
    }

    /**
     * Cleanup leaves the map alone, since every entry expires on its own once it can no longer throttle anyone: a
     * failure is not removed by cleanup but at the end of the failure range.
     */
    @Test
    void verifyEntriesExpireWithoutCleanup() {
        val map = casTicketRegistryHazelcastInstance.<String, ThrottledSubmission>getMap("ipMap-" + UUID.randomUUID());
        try {
            val store = new HazelcastMapThrottledSubmissionsStore<>(map, casProperties);
            val range = casProperties.getAuthn().getThrottle().getFailure().getRangeSeconds();
            val key = UUID.randomUUID().toString();
            store.put(ThrottledSubmission.builder()
                .key(key)
                .value(ZonedDateTime.now(ZoneOffset.UTC).minusSeconds(range - 10))
                .build());
            store.release();
            assertNotNull(store.get(key));
            await().atMost(Duration.ofSeconds(30)).until(() -> store.get(key) == null);
        } finally {
            map.destroy();
        }
    }

    @Test
    void verifyFailuresAndLocksDoNotUndoEachOther() throws Throwable {
        BaseThrottledSubmissionHandlerInterceptorAdapterTests.verifyStoreKeepsFailuresAndLocks(throttleSubmissionStore);
    }

    @Test
    void verifyOperation() {
        assertNotNull(throttleSubmissionStore);
        assertTrue(throttleSubmissionStore.isExpiringOnItsOwn());
        val submission = ThrottledSubmission.builder().key(UUID.randomUUID().toString()).build();
        throttleSubmissionStore.put(submission);
        assertNotNull(throttleSubmissionStore.get(submission.getKey()));
        assertNotEquals(0, throttleSubmissionStore.entries().count());
        throttleSubmissionStore.removeIf(entry -> entry.getKey().equals(submission.getKey()));
        throttleSubmissionStore.remove(submission.getKey());
        assertEquals(0, throttleSubmissionStore.entries().filter(entry -> entry.getKey().equals(submission.getKey())).count());
    }

    @Test
    void verifyRemovalWithEntriesOnOtherMembers() {
        val clusterName = UUID.randomUUID().toString();
        val first = Hazelcast.newHazelcastInstance(newMemberConfig(clusterName, null));
        val address = first.getCluster().getLocalMember().getAddress();
        val second = Hazelcast.newHazelcastInstance(newMemberConfig(clusterName, address.getHost() + ':' + address.getPort()));
        try {
            await().atMost(Duration.ofSeconds(30)).until(() -> first.getCluster().getMembers().size() == 2);
            val store = new HazelcastMapThrottledSubmissionsStore<ThrottledSubmission>(first.getMap("ipMap"), casProperties);
            val submissions = IntStream.range(0, 50)
                .<ThrottledSubmission>mapToObj(_ -> ThrottledSubmission.builder().key(UUID.randomUUID().toString()).build())
                .toList();
            submissions.forEach(store::put);
            val removed = submissions.getFirst().getKey();
            store.removeIf(entry -> entry.getKey().equals(removed));
            assertNull(store.get(removed));
            assertEquals(49, store.entries().count());
        } finally {
            second.shutdown();
            first.shutdown();
        }
    }

    /**
     * A store the deployment defines under the store's bean name is kept: the Hazelcast store steps aside for it, as the
     * other stores do, rather than replacing it.
     */
    @Nested
    @NestedTestConfiguration(NestedTestConfiguration.EnclosingConfiguration.OVERRIDE)
    @SpringBootTest(classes = {DeployerStoreConfiguration.class, DeployerStoreApplication.class}, properties = {
        "cas.ticket.registry.hazelcast.cluster.network.tcpip-enabled=false",
        "cas.ticket.registry.hazelcast.cluster.core.instance-name=throttle-deployer-store",
        "cas.authn.throttle.hazelcast.cluster.network.tcpip-enabled=false",
        "cas.authn.throttle.failure.threshold=3",
        "cas.authn.throttle.failure.range-seconds=60"
    })
    @ExtendWith(CasTestExtension.class)
    class DeployerStoreTests {
        @Autowired
        @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
        private ThrottledSubmissionsStore<ThrottledSubmission> throttleSubmissionStore;

        @Test
        void verifyDeployerStoreIsKept() {
            assertInstanceOf(ConcurrentThrottledSubmissionsStore.class, throttleSubmissionStore);
        }
    }

    /**
     * The application of a deployment that defines its own store, with the Hazelcast store among its
     * auto-configurations, which are processed after the deployment's own configuration as in a running CAS.
     */
    @SpringBootTestAutoConfigurations
    @ImportAutoConfiguration({
        CasHazelcastTicketRegistryAutoConfiguration.class,
        CasCoreWebAutoConfiguration.class,
        CasCoreAutoConfiguration.class,
        CasCoreLogoutAutoConfiguration.class,
        CasCoreAuthenticationAutoConfiguration.class,
        CasCoreServicesAutoConfiguration.class,
        CasCoreUtilAutoConfiguration.class,
        CasCoreNotificationsAutoConfiguration.class,
        CasCoreTicketsAutoConfiguration.class,
        CasHazelcastThrottlingAutoConfiguration.class
    })
    @SpringBootConfiguration(proxyBeanMethods = false)
    static class DeployerStoreApplication {
    }

    @TestConfiguration(value = "DeployerStoreConfiguration", proxyBeanMethods = false)
    static class DeployerStoreConfiguration {
        @Bean
        public ThrottledSubmissionsStore<ThrottledSubmission> throttleSubmissionStore(final CasConfigurationProperties casProperties) {
            return new ConcurrentThrottledSubmissionsStore(casProperties);
        }
    }

    private static Config newMemberConfig(final String clusterName, final String member) {
        val config = new Config().setClusterName(clusterName).setInstanceName(clusterName + '-' + UUID.randomUUID());
        config.getNetworkConfig().setPort(5730).setPortAutoIncrement(true);
        val join = config.getNetworkConfig().getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(true).addMember(Objects.requireNonNullElse(member, "127.0.0.1"));
        return config;
    }
}
