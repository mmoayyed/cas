package org.apereo.cas.ticket.registry;

import module java.base;
import org.apereo.cas.CasProtocolConstants;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.authentication.RememberMeCredential;
import org.apereo.cas.authentication.principal.Principal;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.authentication.principal.ServiceFactory;
import org.apereo.cas.authentication.principal.WebApplicationService;
import org.apereo.cas.config.CasRedisCoreAutoConfiguration;
import org.apereo.cas.config.CasRedisTicketRegistryAutoConfiguration;
import org.apereo.cas.redis.core.CasRedisTemplate;
import org.apereo.cas.redis.core.RedisModulesOperations;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.ticket.AuthenticationAwareTicket;
import org.apereo.cas.ticket.ProxyGrantingTicketImpl;
import org.apereo.cas.ticket.ServiceTicket;
import org.apereo.cas.ticket.Ticket;
import org.apereo.cas.ticket.TicketGrantingTicket;
import org.apereo.cas.ticket.TicketGrantingTicketImpl;
import org.apereo.cas.ticket.expiration.BaseDelegatingExpirationPolicy;
import org.apereo.cas.ticket.expiration.HardTimeoutExpirationPolicy;
import org.apereo.cas.ticket.expiration.NeverExpiresExpirationPolicy;
import org.apereo.cas.ticket.expiration.RememberMeDelegatingExpirationPolicy;
import org.apereo.cas.ticket.expiration.TicketGrantingTicketExpirationPolicy;
import org.apereo.cas.ticket.expiration.TimeoutExpirationPolicy;
import org.apereo.cas.ticket.proxy.ProxyGrantingTicket;
import org.apereo.cas.ticket.proxy.ProxyTicket;
import org.apereo.cas.ticket.registry.key.RedisKeyGenerator;
import org.apereo.cas.ticket.registry.key.RedisKeyGeneratorFactory;
import org.apereo.cas.ticket.tracking.TicketTrackingPolicy;
import org.apereo.cas.util.CompressionUtils;
import org.apereo.cas.util.LoggingUtils;
import org.apereo.cas.util.ProxyGrantingTicketIdGenerator;
import org.apereo.cas.util.ProxyTicketIdGenerator;
import org.apereo.cas.util.ServiceTicketIdGenerator;
import org.apereo.cas.util.TicketGrantingTicketIdGenerator;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.util.junit.EnabledIfListeningOnPort;
import org.apereo.cas.util.serialization.SerializationUtils;
import org.apereo.cas.util.thread.Cleanable;
import com.github.benmanes.caffeine.cache.Cache;
import com.google.common.collect.Iterators;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.LettuceFutures;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisFuture;
import io.lettuce.core.RedisURI;
import io.lettuce.core.ScanArgs;
import io.lettuce.core.ScanIterator;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.output.NestedMultiOutput;
import io.lettuce.core.protocol.CommandArgs;
import io.lettuce.core.protocol.ProtocolKeyword;
import io.lettuce.core.protocol.ProtocolVersion;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.commons.lang3.time.StopWatch;
import org.jooq.lambda.Unchecked;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junitpioneer.jupiter.RetryingTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.TestPropertySource;
import static org.awaitility.Awaitility.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit test for {@link RedisTicketRegistry}.
 *
 * @author Misagh Moayyed
 * @since 5.0.0
 */
@EnabledIfListeningOnPort(port = 6379)
@Tag("Redis")
@Slf4j
@SuppressWarnings("LongDoubleConversion")
class RedisServerTicketRegistryTests {

    @Nested
    @TestPropertySource(properties = {
        "cas.ticket.registry.redis.queue-identifier=cas-node-100",
        "cas.ticket.registry.redis.host=localhost",
        "cas.ticket.registry.redis.port=6379",
        "cas.ticket.registry.redis.database=3",
        "cas.ticket.registry.redis.cache.cache-size=0",
        "cas.ticket.registry.redis.enable-redis-search=false",
        "CasFeatureModule.TicketRegistry.redis-messaging.enabled=false",
        "cas.ticket.registry.redis.crypto.encryption.key=BXRiSBWJcRksTizjdaCoLw",
        "cas.ticket.registry.redis.crypto.signing.key=cAPyoHMrOMWrwydOXzBA-ufZQM-TilnLjbRgMQWlUlwFmy07bOtAgCIdNBma3c5P4ae_JV6n1OpOAYqSh2NkmQ"
    })
    @Tag("TicketRegistryTestWithEncryption")
    @ResourceLock("redisTicketRegistryDatabase3")
    class WithoutCachingTests extends BaseRedisSentinelTicketRegistryTests {
        @Override
        protected boolean isRegistryIsolated() {
            return true;
        }

        @RepeatedTest(2)
        void verifyTrackingUsersAndPrefixes() throws Throwable {
            getNewTicketRegistry().deleteAll();
            val authentication = CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString());
            val runnable = new Runnable() {
                @Override
                public void run() {
                    try {
                        val tgtId = new TicketGrantingTicketIdGenerator(10, StringUtils.EMPTY)
                            .getNewTicketId(TicketGrantingTicket.PREFIX);
                        val tgt = new TicketGrantingTicketImpl(tgtId, authentication, NeverExpiresExpirationPolicy.INSTANCE);
                        getNewTicketRegistry().addTicket(tgt);

                        val service = RegisteredServiceTestUtils.getService(UUID.randomUUID().toString());
                        val stId = new ServiceTicketIdGenerator(10, StringUtils.EMPTY)
                            .getNewTicketId(ServiceTicket.PREFIX);

                        val st = tgt.grantServiceTicket(stId, service, NeverExpiresExpirationPolicy.INSTANCE,
                            false, serviceTicketSessionTrackingPolicy);
                        getNewTicketRegistry().addTicket(st);
                        getNewTicketRegistry().updateTicket(tgt);

                        assertNotNull(getNewTicketRegistry().getTicket(tgtId));
                        assertNotNull(getNewTicketRegistry().getTicket(stId));
                    } catch (final Exception e) {
                        throw new RuntimeException(e);
                    }
                }
            };

            val totalThreads = 1;
            val threads = new Thread[totalThreads];
            for (var i = 0; i < threads.length; i++) {
                threads[i] = new Thread(runnable);
                threads[i].start();
            }
            for (val thread : threads) {
                try {
                    thread.join();
                } catch (final Exception e) {
                    throw new RuntimeException(e);
                }
            }

            val sessionCount = getNewTicketRegistry().sessionCount();
            assertEquals(totalThreads, sessionCount);

            val serviceTicketCount = getNewTicketRegistry().serviceTicketCount();
            assertEquals(totalThreads, serviceTicketCount);

            val countsByType = getNewTicketRegistry().countTicketsByType();
            assertEquals(Long.valueOf(totalThreads), countsByType.get(TicketGrantingTicket.PREFIX));
            assertEquals(Long.valueOf(totalThreads), countsByType.get(ServiceTicket.PREFIX));

            val sessions = getNewTicketRegistry().getSessionsFor(authentication.getPrincipal().getId()).toList();
            assertEquals(totalThreads, sessions.size());

            val firstTicket = sessions.getFirst();
            assertInstanceOf(TicketGrantingTicket.class, firstTicket);
            getNewTicketRegistry().deleteTicket(firstTicket);
            assertEquals(totalThreads - 1, getNewTicketRegistry().sessionCount());
            assertEquals(totalThreads - 1, getNewTicketRegistry().serviceTicketCount());
            val sessionsReduced = getNewTicketRegistry().getSessionsFor(authentication.getPrincipal().getId()).toList();
            assertEquals(totalThreads - 1, sessionsReduced.size());

            sessionsReduced.forEach(Unchecked.consumer(ticket -> {
                assertInstanceOf(TicketGrantingTicket.class, ticket);
                getNewTicketRegistry().deleteTicket(ticket);
            }));
            assertEquals(0, getNewTicketRegistry().getSessionsFor(authentication.getPrincipal().getId()).count());
            assertEquals(0, getNewTicketRegistry().sessionCount());
            assertEquals(0, getNewTicketRegistry().serviceTicketCount());
        }
    }

    @Nested
    @TestPropertySource(properties = {
        "cas.ticket.registry.redis.queue-identifier=cas-node-100",
        "cas.ticket.registry.redis.host=localhost",
        "cas.ticket.registry.redis.port=6379",
        "cas.ticket.registry.redis.database=4",
        "cas.ticket.registry.redis.enable-redis-search=false",
        "CasFeatureModule.TicketRegistry.redis-messaging.enabled=false",
        "cas.ticket.registry.redis.crypto.encryption.key=BXRiSBWJcRksTizjdaCoLw",
        "cas.ticket.registry.redis.crypto.signing.key=cAPyoHMrOMWrwydOXzBA-ufZQM-TilnLjbRgMQWlUlwFmy07bOtAgCIdNBma3c5P4ae_JV6n1OpOAYqSh2NkmQ"
    })
    @Tag("TicketRegistryTestWithEncryption")
    @ResourceLock("redisTicketRegistryDatabase4")
    class WithoutRedisModulesTests extends BaseRedisSentinelTicketRegistryTests {
        @Override
        protected boolean isRegistryIsolated() {
            return true;
        }

        @RepeatedTest(2)
        void verifyPrincipalTicketIndexExpiresAndIsEmptiedOnDelete() throws Throwable {
            val authentication = CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString());
            val ticketGrantingTicket = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                authentication, NeverExpiresExpirationPolicy.INSTANCE);
            getNewTicketRegistry().addTicket(ticketGrantingTicket);
            val serviceTicket = ticketGrantingTicket.grantServiceTicket(TestTicketIdentifiers.generate().serviceTicketId(),
                RegisteredServiceTestUtils.getService(), NeverExpiresExpirationPolicy.INSTANCE, false, serviceTicketSessionTrackingPolicy);
            getNewTicketRegistry().addTicket(serviceTicket);
            getNewTicketRegistry().updateTicket(ticketGrantingTicket);

            val principalId = authentication.getPrincipal().getId();
            val indexKey = RedisKeyGenerator.forPrincipalTickets(getNewTicketRegistry().digestIdentifier(principalId));
            assertEquals(2, ticketRedisTemplate.opsForZSet().zCard(indexKey));
            assertTrue(ticketRedisTemplate.getExpire(indexKey) > 0);

            assertEquals(2, getNewTicketRegistry().deleteTicketsFor(principalId));
            assertFalse(ticketRedisTemplate.hasKey(indexKey));
            assertNull(getNewTicketRegistry().getTicket(ticketGrantingTicket.getId()));
            assertNull(getNewTicketRegistry().getTicket(serviceTicket.getId()));
        }

        @RepeatedTest(2)
        void verifyPrincipalTicketIndexIsEmptiedOnSingleDeletes() throws Throwable {
            val authentication = CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString());
            val ticketGrantingTicket = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                authentication, NeverExpiresExpirationPolicy.INSTANCE);
            getNewTicketRegistry().addTicket(ticketGrantingTicket);
            val firstServiceTicket = ticketGrantingTicket.grantServiceTicket(TestTicketIdentifiers.generate().serviceTicketId(),
                RegisteredServiceTestUtils.getService(), NeverExpiresExpirationPolicy.INSTANCE, false, serviceTicketSessionTrackingPolicy);
            getNewTicketRegistry().addTicket(firstServiceTicket);
            val secondServiceTicket = ticketGrantingTicket.grantServiceTicket(TestTicketIdentifiers.generate().serviceTicketId(),
                RegisteredServiceTestUtils.getService(UUID.randomUUID().toString()), NeverExpiresExpirationPolicy.INSTANCE,
                false, serviceTicketSessionTrackingPolicy);
            getNewTicketRegistry().addTicket(secondServiceTicket);
            getNewTicketRegistry().updateTicket(ticketGrantingTicket);

            val principalId = authentication.getPrincipal().getId();
            val indexKey = RedisKeyGenerator.forPrincipalTickets(getNewTicketRegistry().digestIdentifier(principalId));
            assertEquals(3, ticketRedisTemplate.opsForZSet().zCard(indexKey));
            assertEquals(1, getNewTicketRegistry().deleteTicket(firstServiceTicket));
            assertEquals(2, ticketRedisTemplate.opsForZSet().zCard(indexKey));
            assertTrue(getNewTicketRegistry().deleteTicket(ticketGrantingTicket) > 0);
            assertFalse(ticketRedisTemplate.hasKey(indexKey));
            assertNull(getNewTicketRegistry().getTicket(secondServiceTicket.getId()));
            assertEquals(0, getNewTicketRegistry().countSessionsFor(principalId));
        }

        @RepeatedTest(1)
        void verifyEncryptedTicketIsStoredAsCompressedCiphertext() throws Throwable {
            val ticketGrantingTicket = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString()), NeverExpiresExpirationPolicy.INSTANCE);
            getNewTicketRegistry().addTicket(ticketGrantingTicket);
            try {
                val hash = readTicketHash(ticketRedisTemplate, getNewTicketRegistry(), ticketGrantingTicket);
                assertEquals(Set.of(RedisTicketDocument.FIELD_NAME_BODY), hash.keySet());
                val body = hash.get(RedisTicketDocument.FIELD_NAME_BODY);
                assertTrue(body.length < SerializationUtils.serialize(ticketGrantingTicket).length);
                assertFalse(new String(body, StandardCharsets.UTF_8).contains(ticketGrantingTicket.getId()));
                assertEquals(ticketGrantingTicket.getId(), getNewTicketRegistry().getTicket(ticketGrantingTicket.getId()).getId());
            } finally {
                getNewTicketRegistry().deleteTicket(ticketGrantingTicket);
            }
        }

        @RepeatedTest(2)
        void verifyTicketDoesNotOutliveItsPolicyInRedis() throws Throwable {
            val ticketGrantingTicket = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString()), new TicketGrantingTicketExpirationPolicy(3600, 600));
            ticketGrantingTicket.setCreationTime(ZonedDateTime.now(Clock.systemUTC()).minusSeconds(3570));
            getNewTicketRegistry().addTicket(ticketGrantingTicket);
            getNewTicketRegistry().updateTicket(ticketGrantingTicket);
            val expiresIn = ticketRedisTemplate.getExpire(toRedisKey(ticketGrantingTicket));
            assertTrue(expiresIn > 0 && expiresIn <= 30);
            assertEquals(1, getNewTicketRegistry().deleteTicket(ticketGrantingTicket));
        }

        @RepeatedTest(2)
        void verifyRememberMeTicketLivesByItsOwnPolicyInRedis() throws Throwable {
            val expirationPolicy = new RememberMeDelegatingExpirationPolicy();
            expirationPolicy.addPolicy(RememberMeDelegatingExpirationPolicy.POLICY_NAME_REMEMBER_ME, new HardTimeoutExpirationPolicy(3600));
            expirationPolicy.addPolicy(BaseDelegatingExpirationPolicy.POLICY_NAME_DEFAULT, new HardTimeoutExpirationPolicy(60));
            val authentication = CoreAuthenticationTestUtils.getAuthentication(
                CoreAuthenticationTestUtils.getPrincipal(UUID.randomUUID().toString()),
                Map.of(RememberMeCredential.AUTHENTICATION_ATTRIBUTE_REMEMBER_ME, List.of(true)));
            val ticketGrantingTicket = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                authentication, expirationPolicy);
            getNewTicketRegistry().addTicket(ticketGrantingTicket);
            val expiresIn = ticketRedisTemplate.getExpire(toRedisKey(ticketGrantingTicket));
            assertTrue(expiresIn > 60 && expiresIn <= 3600);
            assertEquals(1, getNewTicketRegistry().deleteTicket(ticketGrantingTicket));
        }

        @RepeatedTest(1)
        void verifyTicketsAreReadInBatches() throws Throwable {
            getNewTicketRegistry().deleteAll();
            val authentication = CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString());
            val tickets = Stream.generate(() -> new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                    authentication, NeverExpiresExpirationPolicy.INSTANCE))
                .limit(2_050)
                .toList();
            getNewTicketRegistry().addTicket(tickets.stream());
            val ticketIds = tickets.stream().map(Ticket::getId).collect(Collectors.toSet());
            try (val stream = getNewTicketRegistry().stream()) {
                assertEquals(ticketIds, stream.map(Ticket::getId).collect(Collectors.toSet()));
            }
            assertEquals(ticketIds.size(), getNewTicketRegistry().sessionCount());
            assertEquals(ticketIds.size(), getNewTicketRegistry().countTickets());
            val sessionsKey = RedisKeyGenerator.REDIS_NAMESPACE_PRINCIPALS + ':'
                + getNewTicketRegistry().digestIdentifier(authentication.getPrincipal().getId());
            assertTrue(ticketRedisTemplate.hasKey(sessionsKey));
            assertEquals(ticketIds.size(), getNewTicketRegistry().deleteAll());
            assertFalse(ticketRedisTemplate.hasKey(sessionsKey));
        }

        @RepeatedTest(2)
        void verifyExpiryCandidatesAreNotRead() throws Throwable {
            val ticketGrantingTicket = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString()), new HardTimeoutExpirationPolicy(60));
            getNewTicketRegistry().addTicket(ticketGrantingTicket);
            try {
                val now = ZonedDateTime.now(Clock.systemUTC());
                try (val tickets = getNewTicketRegistry().stream(TicketRegistryStreamCriteria.builder().expiringBefore(now).build())) {
                    assertEquals(0, tickets.count());
                }
                val later = TicketRegistryStreamCriteria.builder().expiringBefore(now.plusMinutes(5)).build();
                try (val tickets = getNewTicketRegistry().stream(later)) {
                    assertTrue(tickets.map(Ticket::getId).anyMatch(ticketGrantingTicket.getId()::equals));
                }
                try (val tickets = getNewTicketRegistry().stream(TicketRegistryStreamCriteria.builder().build())) {
                    assertTrue(tickets.map(Ticket::getId).anyMatch(ticketGrantingTicket.getId()::equals));
                }
            } finally {
                getNewTicketRegistry().deleteTicket(ticketGrantingTicket);
            }
        }

        private String toRedisKey(final Ticket ticket) {
            return RedisKeyGenerator.REDIS_NAMESPACE_TICKETS + ':' + ticket.getPrefix() + ':'
                + getNewTicketRegistry().digestIdentifier(ticket.getId());
        }
    }

    @Nested
    @TestPropertySource(properties = {
        "cas.ticket.registry.redis.protocol-version=RESP2",
        "cas.ticket.registry.redis.queue-identifier=cas-node-1",
        "cas.ticket.registry.redis.host=localhost",
        "cas.ticket.registry.redis.port=6379",
        "cas.ticket.registry.redis.pool.max-active=20",
        "cas.ticket.registry.redis.pool.enabled=true",
        "cas.ticket.registry.redis.crypto.enabled=true",
        "cas.ticket.registry.redis.crypto.encryption.key=BXRiSBWJcRksTizjdaCoLw",
        "cas.ticket.registry.redis.crypto.signing.key=cAPyoHMrOMWrwydOXzBA-ufZQM-TilnLjbRgMQWlUlwFmy07bOtAgCIdNBma3c5P4ae_JV6n1OpOAYqSh2NkmQ"
    })
    @Tag("TicketRegistryTestWithEncryption")
    class DefaultTests extends BaseRedisSentinelTicketRegistryTests {

        private static final int COUNT = 50;

        @Autowired
        @Qualifier("redisTicketRegistryCache")
        private Cache<String, Ticket> redisTicketRegistryCache;
        
        @RepeatedTest(1)
        @Tag("TicketRegistryTestWithEncryption")
        void verifyDeleteTicketsForWithCacheAndListener() throws Throwable {
            val authentication = CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString());
            val tgtId = new TicketGrantingTicketIdGenerator(10, StringUtils.EMPTY)
                .getNewTicketId(TicketGrantingTicket.PREFIX);
            val tgt = new TicketGrantingTicketImpl(tgtId, authentication, NeverExpiresExpirationPolicy.INSTANCE);
            getNewTicketRegistry().addTicket(tgt);

            val cacheKey = getNewTicketRegistry().digestIdentifier(tgt.getId());
            await().untilAsserted(() -> {
                assertNotNull(getNewTicketRegistry().getTicket(tgt.getId()));
                assertNotNull(redisTicketRegistryCache.getIfPresent(cacheKey));
            });

            val deleted = getNewTicketRegistry().deleteTicketsFor(authentication.getPrincipal().getId());
            assertTrue(deleted > 0);
            assertNull(redisTicketRegistryCache.getIfPresent(cacheKey));
            assertNull(getNewTicketRegistry().getTicket(tgt.getId()));
        }

        @RepeatedTest(1)
        void verifyCountsThroughSearchIndex() throws Throwable {
            val ticketGrantingTicket = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString()), NeverExpiresExpirationPolicy.INSTANCE);
            getNewTicketRegistry().addTicket(ticketGrantingTicket);
            val serviceTicket = ticketGrantingTicket.grantServiceTicket(TestTicketIdentifiers.generate().serviceTicketId(),
                RegisteredServiceTestUtils.getService(), NeverExpiresExpirationPolicy.INSTANCE, false, serviceTicketSessionTrackingPolicy);
            getNewTicketRegistry().addTicket(serviceTicket);
            getNewTicketRegistry().updateTicket(ticketGrantingTicket);
            try {
                assertTrue(getNewTicketRegistry().sessionCount() > 0);
                assertTrue(getNewTicketRegistry().serviceTicketCount() > 0);
                assertTrue(getNewTicketRegistry().countTickets() > 1);
            } finally {
                getNewTicketRegistry().deleteTicket(ticketGrantingTicket);
            }
        }

        @RepeatedTest(1)
        void verifyCachedTicketExpiresWithinLimitAfterReads() throws Throwable {
            val authentication = CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString());
            val tgtId = new TicketGrantingTicketIdGenerator(10, StringUtils.EMPTY)
                .getNewTicketId(TicketGrantingTicket.PREFIX);
            val tgt = new TicketGrantingTicketImpl(tgtId, authentication, NeverExpiresExpirationPolicy.INSTANCE);
            getNewTicketRegistry().addTicket(tgt);
            try {
                assertNotNull(getNewTicketRegistry().getTicket(tgt.getId()));
                assertNotNull(getNewTicketRegistry().getTicket(tgt.getId()));
                val cacheKey = getNewTicketRegistry().digestIdentifier(tgt.getId());
                val expiresAfter = redisTicketRegistryCache.policy().expireVariably().orElseThrow()
                    .getExpiresAfter(cacheKey).orElseThrow();
                assertTrue(expiresAfter.compareTo(Duration.ofSeconds(30)) <= 0);
            } finally {
                getNewTicketRegistry().deleteTicket(tgt.getId());
            }
        }

        @RepeatedTest(1)
        void verifyScansDoNotFillCache() throws Throwable {
            val authentication = CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString());
            val tgtId = new TicketGrantingTicketIdGenerator(10, StringUtils.EMPTY)
                .getNewTicketId(TicketGrantingTicket.PREFIX);
            val tgt = new TicketGrantingTicketImpl(tgtId, authentication, NeverExpiresExpirationPolicy.INSTANCE);
            getNewTicketRegistry().addTicket(tgt);
            try {
                val cacheKey = getNewTicketRegistry().digestIdentifier(tgt.getId());
                redisTicketRegistryCache.invalidate(cacheKey);
                try (val tickets = getNewTicketRegistry().stream()) {
                    assertTrue(tickets.anyMatch(ticket -> ticket.getId().equals(tgt.getId())));
                }
                val criteria = new TicketRegistryQueryCriteria()
                    .setDecode(Boolean.TRUE)
                    .setType(TicketGrantingTicket.PREFIX)
                    .setPrincipal(authentication.getPrincipal().getId());
                assertEquals(1, getNewTicketRegistry().query(criteria).size());
                assertNull(redisTicketRegistryCache.getIfPresent(cacheKey));
            } finally {
                getNewTicketRegistry().deleteTicket(tgt.getId());
            }
        }

        @RepeatedTest(2)
        void verifyLargeDataset() {
            LOGGER.info("Current repetition: [{}]", useEncryption ? "Encrypted" : "Plain");
            val authentication = CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString());
            val ticketGrantingTicketToAdd = Stream.generate(() -> {
                    val tgtId = new TicketGrantingTicketIdGenerator(10, StringUtils.EMPTY)
                        .getNewTicketId(TicketGrantingTicket.PREFIX);
                    return new TicketGrantingTicketImpl(tgtId, authentication, NeverExpiresExpirationPolicy.INSTANCE);
                })
                .limit(COUNT)
                .toList();
            val ticketIds = ticketGrantingTicketToAdd.stream().map(Ticket::getId).collect(Collectors.toSet());
            executedTimedOperation("Adding tickets in bulk",
                Unchecked.consumer(_ -> getNewTicketRegistry().addTicket(ticketGrantingTicketToAdd.stream())));
            executedTimedOperation("Getting tickets",
                Unchecked.consumer(_ -> {
                    val tickets = getNewTicketRegistry().getTickets();
                    assertFalse(tickets.isEmpty());
                }));
            val ticketStream = executedTimedOperation("Getting tickets in bulk",
                Unchecked.supplier(() -> getNewTicketRegistry().stream()
                    .filter(ticket -> ticketIds.contains(ticket.getId()))
                    .toList()));
            assertEquals(COUNT, ticketStream.size());
            executedTimedOperation("Getting tickets individually",
                Unchecked.consumer(_ -> ticketStream.forEach(ticket -> assertNotNull(getNewTicketRegistry().getTicket(ticket.getId())))));

            executedTimedOperation("Counting all SSO sessions",
                Unchecked.consumer(_ -> getNewTicketRegistry().sessionCount()));
            executedTimedOperation("Counting all application sessions",
                Unchecked.consumer(_ -> getNewTicketRegistry().serviceTicketCount()));
            executedTimedOperation("Counting all user sessions",
                Unchecked.consumer(_ -> getNewTicketRegistry().countSessionsFor(authentication.getPrincipal().getId())));
        }

        @RepeatedTest(2)
        void verifyRegistryQuery() {
            LOGGER.info("Current repetition: [{}]", useEncryption ? "Encrypted" : "Plain");
            val authentication = CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString());
            val ticketGrantingTicketToAdd = Stream.generate(() -> {
                    val tgtId = new TicketGrantingTicketIdGenerator(10, StringUtils.EMPTY)
                        .getNewTicketId(TicketGrantingTicket.PREFIX);
                    return new TicketGrantingTicketImpl(tgtId, authentication, NeverExpiresExpirationPolicy.INSTANCE);
                })
                .limit(5);
            getNewTicketRegistry().addTicket(ticketGrantingTicketToAdd);

            val criteria1 = new TicketRegistryQueryCriteria()
                .setCount(5L)
                .setDecode(Boolean.FALSE)
                .setType(TicketGrantingTicket.PREFIX);
            for (var i = 0; i < 25; i++) {
                assertEquals(criteria1.getCount(), getNewTicketRegistry().query(criteria1).size());
            }
            val decodedCriteria = new TicketRegistryQueryCriteria()
                .setCount(3L)
                .setDecode(Boolean.TRUE)
                .setType(TicketGrantingTicket.PREFIX)
                .setPrincipal(authentication.getPrincipal().getId());
            assertEquals(decodedCriteria.getCount(), getNewTicketRegistry().query(decodedCriteria).size());

            val otherAuthentication = CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString());
            getNewTicketRegistry().addTicket(Stream.generate(() -> new TicketGrantingTicketImpl(
                    new TicketGrantingTicketIdGenerator(10, StringUtils.EMPTY).getNewTicketId(TicketGrantingTicket.PREFIX),
                    otherAuthentication, NeverExpiresExpirationPolicy.INSTANCE))
                .limit(3));

            ((Cleanable) getNewTicketRegistry()).clean();
            val criteria2 = new TicketRegistryQueryCriteria()
                .setDecode(Boolean.TRUE)
                .setType(TicketGrantingTicket.PREFIX)
                .setPrincipal(authentication.getPrincipal().getId());
            val queryResults = getNewTicketRegistry().query(criteria2);
            assertEquals(5, queryResults.size());
            assertTrue(queryResults.stream().allMatch(ticket -> ((AuthenticationAwareTicket) ticket).getAuthentication()
                .getPrincipal().getId().equals(authentication.getPrincipal().getId())));
            val otherResults = getNewTicketRegistry().query(new TicketRegistryQueryCriteria()
                .setDecode(Boolean.TRUE)
                .setType(TicketGrantingTicket.PREFIX)
                .setPrincipal(otherAuthentication.getPrincipal().getId()));
            assertEquals(3, otherResults.size());
        }

        @RepeatedTest(2)
        void verifyQueryOfPrincipalReturnsOnlyItsTicketsOfType() throws Throwable {
            val authentication = CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString());
            val ticketGrantingTicket = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                authentication, NeverExpiresExpirationPolicy.INSTANCE);
            getNewTicketRegistry().addTicket(ticketGrantingTicket);
            val serviceTicket = ticketGrantingTicket.grantServiceTicket(TestTicketIdentifiers.generate().serviceTicketId(),
                RegisteredServiceTestUtils.getService(), NeverExpiresExpirationPolicy.INSTANCE, false, serviceTicketSessionTrackingPolicy);
            getNewTicketRegistry().addTicket(serviceTicket);
            val results = getNewTicketRegistry().query(new TicketRegistryQueryCriteria()
                .setDecode(Boolean.TRUE)
                .setType(ServiceTicket.PREFIX)
                .setPrincipal(authentication.getPrincipal().getId().toUpperCase(Locale.ROOT)));
            assertEquals(List.of(serviceTicket.getId()), results.stream().map(ticket -> ((Ticket) ticket).getId()).toList());
        }

        @RepeatedTest(2)
        void verifyQueryOfTypeReturnsOnlyTicketsOfType() throws Throwable {
            val ticketGrantingTicket = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString()), NeverExpiresExpirationPolicy.INSTANCE);
            getNewTicketRegistry().addTicket(ticketGrantingTicket);
            val serviceTicket = ticketGrantingTicket.grantServiceTicket(TestTicketIdentifiers.generate().serviceTicketId(),
                RegisteredServiceTestUtils.getService(), NeverExpiresExpirationPolicy.INSTANCE, false, serviceTicketSessionTrackingPolicy);
            getNewTicketRegistry().addTicket(serviceTicket);
            try {
                val tickets = getNewTicketRegistry().query(new TicketRegistryQueryCriteria().setDecode(Boolean.TRUE).setType(ServiceTicket.PREFIX));
                assertTrue(tickets.stream().allMatch(ServiceTicket.class::isInstance));
                assertTrue(tickets.stream().map(ticket -> ((Ticket) ticket).getId()).anyMatch(serviceTicket.getId()::equals));

                val serviceTicketKey = RedisKeyGenerator.REDIS_NAMESPACE_TICKETS + ':' + ServiceTicket.PREFIX + ':'
                    + getNewTicketRegistry().digestIdentifier(serviceTicket.getId());
                val keys = getNewTicketRegistry().query(new TicketRegistryQueryCriteria().setDecode(Boolean.FALSE).setType(ServiceTicket.PREFIX));
                assertTrue(keys.stream().map(Object::toString).allMatch(key -> key.startsWith(RedisKeyGenerator.REDIS_NAMESPACE_TICKETS
                    + ':' + ServiceTicket.PREFIX + ':')));
                assertTrue(keys.contains(serviceTicketKey));
            } finally {
                getNewTicketRegistry().deleteTicket(ticketGrantingTicket);
            }
        }

        @RepeatedTest(2)
        void verifyRegistryCount() {
            LOGGER.info("Current repetition: [{}]", useEncryption ? "Encrypted" : "Plain");
            val authentication = CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString());
            val ticketGrantingTicketToAdd = Stream.generate(() -> {
                val tgtId = new TicketGrantingTicketIdGenerator(10, StringUtils.EMPTY)
                    .getNewTicketId(TicketGrantingTicket.PREFIX);
                return new TicketGrantingTicketImpl(tgtId, authentication, NeverExpiresExpirationPolicy.INSTANCE);
            }).limit(5);
            getNewTicketRegistry().addTicket(ticketGrantingTicketToAdd);
            val totalCount = getNewTicketRegistry().countTickets();
            assertTrue(totalCount > 0);
        }

        private static <T> T executedTimedOperation(final String name, final Supplier<T> operation) {
            val stopwatch = new StopWatch();
            stopwatch.start();
            val result = operation.get();
            stopwatch.stop();
            val time = stopwatch.getTime(TimeUnit.MILLISECONDS);
            LOGGER.info("[{}]: [{}]ms", name, time);
            assertTrue(time <= 8000);
            return result;
        }

        private static void executedTimedOperation(final String name, final Consumer operation) {
            val stopwatch = new StopWatch();
            stopwatch.start();
            operation.accept(null);
            stopwatch.stop();
            val time = stopwatch.getTime(TimeUnit.MILLISECONDS);
            LOGGER.info("[{}]: [{}]ms", name, time);
            assertTrue(time <= 6000);
        }

        @RepeatedTest(2)
        void verifyHealthOperation() {
            val health = redisHealthIndicator.health();
            val section = (Map) health.getDetails().get("redisTicketConnectionFactory");
            assertTrue(section.containsKey("server"));
            assertTrue(section.containsKey("memory"));
            assertTrue(section.containsKey("cpu"));
            assertTrue(section.containsKey("keyspace"));
            assertTrue(section.containsKey("stats"));
        }

        @RepeatedTest(1)
        void verifyFailure() throws Throwable {
            val ticketGrantingTicketId = TestTicketIdentifiers.generate().ticketGrantingTicketId();
            val originalAuthn = CoreAuthenticationTestUtils.getAuthentication();
            getNewTicketRegistry().addTicket(new TicketGrantingTicketImpl(ticketGrantingTicketId,
                originalAuthn, NeverExpiresExpirationPolicy.INSTANCE));
            assertNull(getNewTicketRegistry().getTicket(ticketGrantingTicketId, _ -> {
                throw new IllegalArgumentException();
            }));
            assertDoesNotThrow(() -> {
                getNewTicketRegistry().addTicket((Ticket) null);
                getNewTicketRegistry().updateTicket(null);
            });
        }
    }

    @Nested
    @TestPropertySource(properties = {
        "cas.ticket.registry.redis.protocol-version=RESP2",
        "cas.ticket.registry.redis.queue-identifier=cas-node-1",
        "cas.ticket.registry.redis.pool.max-active=20",
        "cas.ticket.registry.redis.pool.max-wait=PT10S",
        "cas.ticket.registry.redis.pool.enabled=true",
        "cas.ticket.registry.redis.host=localhost",
        "cas.ticket.registry.redis.port=16389",
        "cas.ticket.registry.redis.crypto.enabled=false",
        "CasFeatureModule.TicketRegistry.redis-messaging.enabled=false"
    })
    @Tag("TicketRegistryTestWithoutEncryption")
    @EnabledIfListeningOnPort(port = 16389)
    class NoMessagingTests extends BaseRedisSentinelTicketRegistryTests {

        @RepeatedTest(2)
        void verifyTicketWithIdleTimeout() throws Throwable {
            val originalAuthn = CoreAuthenticationTestUtils.getAuthentication();
            val ticketGrantingTicketId = TestTicketIdentifiers.generate().ticketGrantingTicketId();
            val addedTicket = getNewTicketRegistry().addTicket(new TicketGrantingTicketImpl(ticketGrantingTicketId,
                originalAuthn, new TimeoutExpirationPolicy(2)));
            val tgt = getNewTicketRegistry().getTicket(addedTicket.getId(), TicketGrantingTicket.class);
            assertNotNull(tgt);
            val authentication = tgt.getAuthentication();
            assertNotNull(authentication);
            await().atMost(3, TimeUnit.SECONDS).untilAsserted(() -> assertNull(getNewTicketRegistry().getTicket(ticketGrantingTicketId)));
        }

        @RepeatedTest(2)
        void verifyDeleteTicketsForPrincipalWithSimilarPrincipal() throws Throwable {
            val id = UUID.randomUUID().toString();
            val authentication = CoreAuthenticationTestUtils.getAuthentication("casuser@%s.example.org".formatted(id));
            val similarAuthentication = CoreAuthenticationTestUtils.getAuthentication("casuser.%s.example.org".formatted(id));
            val ticketGrantingTicket = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                authentication, NeverExpiresExpirationPolicy.INSTANCE);
            val similarTicketGrantingTicket = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                similarAuthentication, NeverExpiresExpirationPolicy.INSTANCE);
            getNewTicketRegistry().addTicket(ticketGrantingTicket);
            getNewTicketRegistry().addTicket(similarTicketGrantingTicket);
            val serviceTicket = ticketGrantingTicket.grantServiceTicket(TestTicketIdentifiers.generate().serviceTicketId(),
                RegisteredServiceTestUtils.getService(), NeverExpiresExpirationPolicy.INSTANCE, false, serviceTicketSessionTrackingPolicy);
            getNewTicketRegistry().updateTicket(ticketGrantingTicket);
            getNewTicketRegistry().addTicket(serviceTicket);

            assertEquals(2, getNewTicketRegistry().deleteTicketsFor(authentication.getPrincipal().getId()));
            assertNull(getNewTicketRegistry().getTicket(ticketGrantingTicket.getId()));
            assertNull(getNewTicketRegistry().getTicket(serviceTicket.getId()));
            assertNotNull(getNewTicketRegistry().getTicket(similarTicketGrantingTicket.getId()));
        }

        @RepeatedTest(1)
        void verifyDeleteTicketsForPrincipalIgnoringCase() throws Throwable {
            val principalId = "CasUser-%s".formatted(UUID.randomUUID());
            val ticketGrantingTicket = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                CoreAuthenticationTestUtils.getAuthentication(principalId), NeverExpiresExpirationPolicy.INSTANCE);
            getNewTicketRegistry().addTicket(ticketGrantingTicket);
            assertEquals(1, getNewTicketRegistry().countSessionsFor(principalId.toLowerCase(Locale.ROOT)));
            assertEquals(1, getNewTicketRegistry().deleteTicketsFor(principalId.toUpperCase(Locale.ROOT)));
            assertNull(getNewTicketRegistry().getTicket(ticketGrantingTicket.getId()));
            assertEquals(0, getNewTicketRegistry().countSessionsFor(principalId));
        }

        @RepeatedTest(1)
        void verifyTicketIsStoredAsDeflatedJson() throws Throwable {
            val ticketGrantingTicket = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString(), Map.of("cn", List.of("casuser"))),
                NeverExpiresExpirationPolicy.INSTANCE);
            getNewTicketRegistry().addTicket(ticketGrantingTicket);
            val serviceTicket = ticketGrantingTicket.grantServiceTicket(TestTicketIdentifiers.generate().serviceTicketId(),
                RegisteredServiceTestUtils.getService(), NeverExpiresExpirationPolicy.INSTANCE, false, serviceTicketSessionTrackingPolicy);
            getNewTicketRegistry().addTicket(serviceTicket);
            try {
                val hash = readTicketHash(ticketRedisTemplate, getNewTicketRegistry(), serviceTicket);
                assertTrue(hash.keySet().containsAll(List.of(RedisTicketDocument.FIELD_NAME_BODY, RedisTicketDocument.FIELD_NAME_TYPE,
                    RedisTicketDocument.FIELD_NAME_PREFIX, RedisTicketDocument.FIELD_NAME_SERVICE)));
                assertTrue(RedisTicketDocument.FIELD_NAMES.containsAll(hash.keySet()));
                assertFalse(hash.containsKey(RedisTicketDocument.FIELD_NAME_ATTRIBUTES));
                assertTrue(readTicketHash(ticketRedisTemplate, getNewTicketRegistry(), ticketGrantingTicket)
                    .containsKey(RedisTicketDocument.FIELD_NAME_ATTRIBUTES));
                assertEquals(serviceTicket.getClass().getName(),
                    new String(hash.get(RedisTicketDocument.FIELD_NAME_TYPE), StandardCharsets.UTF_8));
                val json = new String(CompressionUtils.inflate(hash.get(RedisTicketDocument.FIELD_NAME_BODY), 0, false), StandardCharsets.UTF_8);
                assertTrue(json.contains(serviceTicket.getId()));
                assertEquals(serviceTicket.getId(), getNewTicketRegistry().getTicket(serviceTicket.getId()).getId());
            } finally {
                getNewTicketRegistry().deleteTicket(serviceTicket);
                getNewTicketRegistry().deleteTicket(ticketGrantingTicket);
            }
        }

        @RepeatedTest(1)
        void verifySearchMatchesWholeServiceAndAttributeValues() throws Throwable {
            val id = UUID.randomUUID().toString();
            val group = "cn=%s,ou=Groups, dc=example".formatted(id);
            val authentication = CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString(),
                Map.of("memberOf", List.of(group, "cn=everyone")));
            val ticketGrantingTicket = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                authentication, NeverExpiresExpirationPolicy.INSTANCE);
            getNewTicketRegistry().addTicket(ticketGrantingTicket);
            val service = RegisteredServiceTestUtils.getService("https://%s.example.org/app;v=1?a=1,2&b=c:d".formatted(id));
            val serviceOnSameHost = RegisteredServiceTestUtils.getService("https://%s.example.org/other".formatted(id));
            val serviceTicket = ticketGrantingTicket.grantServiceTicket(TestTicketIdentifiers.generate().serviceTicketId(),
                service, NeverExpiresExpirationPolicy.INSTANCE, false, serviceTicketSessionTrackingPolicy);
            getNewTicketRegistry().addTicket(serviceTicket);
            getNewTicketRegistry().updateTicket(ticketGrantingTicket);
            try {
                try (val tickets = getNewTicketRegistry().getTicketsFor(service)) {
                    assertEquals(List.of(serviceTicket.getId()), tickets.map(Ticket::getId).toList());
                }
                assertEquals(1, getNewTicketRegistry().countTicketsFor(service));
                assertEquals(0, getNewTicketRegistry().countTicketsFor(serviceOnSameHost));
                try (val sessions = getNewTicketRegistry().getSessionsWithAttributes(
                    Map.of("memberOf", List.of(group.toUpperCase(Locale.ENGLISH))))) {
                    assertEquals(List.of(ticketGrantingTicket.getId()), sessions.map(Ticket::getId).toList());
                }
                try (val sessions = getNewTicketRegistry().getSessionsWithAttributes(Map.of("memberOf", List.of("cn=" + id)))) {
                    assertEquals(0, sessions.count());
                }
                try (val sessions = getNewTicketRegistry().getSessionsWithAttributes(Map.of())) {
                    assertEquals(0, sessions.count());
                }
            } finally {
                getNewTicketRegistry().deleteTicket(ticketGrantingTicket);
            }
        }
    }

    @Nested
    @SpringBootTest(
        classes = {
            CasRedisCoreAutoConfiguration.class,
            CasRedisTicketRegistryAutoConfiguration.class,
            BaseTicketRegistryTests.SharedTestConfiguration.class
        }, properties = {
        "cas.ticket.tgt.core.service-tracking-policy=MOST_RECENT",
        "cas.ticket.registry.redis.host=localhost",
        "cas.ticket.registry.redis.port=6379",
        "cas.ticket.registry.redis.database=8",
        "cas.ticket.registry.redis.enable-redis-search=false",
        "cas.ticket.registry.redis.pool.max-active=20",
        "cas.ticket.registry.redis.pool.enabled=true",
        "cas.ticket.registry.redis.crypto.enabled=true",
        "cas.ticket.registry.redis.crypto.encryption.key=BXRiSBWJcRksTizjdaCoLw",
        "cas.ticket.registry.redis.crypto.signing.key=cAPyoHMrOMWrwydOXzBA-ufZQM-TilnLjbRgMQWlUlwFmy07bOtAgCIdNBma3c5P4ae_JV6n1OpOAYqSh2NkmQ"
    })
    @ExtendWith(CasTestExtension.class)
    class RecentSessionsTests {
        @Autowired
        @Qualifier(TicketRegistry.BEAN_NAME)
        private TicketRegistry ticketRegistry;

        @RetryingTest(2)
        void verifyDifferentLoginSamePrincipal() throws Throwable {
            val principalId = UUID.randomUUID().toString();
            val authentication = CoreAuthenticationTestUtils.getAuthentication(principalId);
            val ticketGrantingTickets = new ArrayList<TicketGrantingTicket>();
            for (var i = 0; i < 20; i++) {
                val tgtId = new TicketGrantingTicketIdGenerator(10, StringUtils.EMPTY)
                    .getNewTicketId(TicketGrantingTicket.PREFIX);
                val ticketGrantingTicket = new TicketGrantingTicketImpl(tgtId, authentication, NeverExpiresExpirationPolicy.INSTANCE);
                ticketRegistry.addTicket(ticketGrantingTicket);
                ticketGrantingTickets.add(ticketGrantingTicket);
            }
            assertEquals(20, ticketRegistry.countSessionsFor(principalId));
            try (val sessions = ticketRegistry.getSessionsFor(principalId)) {
                assertEquals(20, sessions.count());
            }

            ticketRegistry.deleteTicket(ticketGrantingTickets.getLast());
            assertEquals(19, ticketRegistry.countSessionsFor(principalId));

            val serviceTicket = ticketGrantingTickets.getFirst().grantServiceTicket(
                new ServiceTicketIdGenerator(10, StringUtils.EMPTY).getNewTicketId(ServiceTicket.PREFIX),
                RegisteredServiceTestUtils.getService(), NeverExpiresExpirationPolicy.INSTANCE, false, TicketTrackingPolicy.noOp());
            ticketRegistry.addTicket(serviceTicket);
            assertEquals(19, ticketRegistry.countSessionsFor(principalId));
            assertEquals(20, ticketRegistry.deleteTicketsFor(principalId));
            assertEquals(0, ticketRegistry.countSessionsFor(principalId));
        }
    }

    @Nested
    @SpringBootTest(
        classes = {
            CasRedisCoreAutoConfiguration.class,
            CasRedisTicketRegistryAutoConfiguration.class,
            BaseTicketRegistryTests.SharedTestConfiguration.class
        }, properties = {
        "cas.ticket.tgt.core.service-tracking-policy=ALL",
        "cas.ticket.registry.redis.host=localhost",
        "cas.ticket.registry.redis.port=6379",
        "cas.ticket.registry.redis.database=9",
        "cas.ticket.registry.redis.enable-redis-search=false",
        "cas.ticket.registry.redis.crypto.enabled=false"
    })
    @ExtendWith(CasTestExtension.class)
    class TrackAllSessionsTests {
        @Autowired
        @Qualifier(TicketRegistry.BEAN_NAME)
        private TicketRegistry ticketRegistry;

        @Autowired
        @Qualifier("ticketRedisTemplate")
        private CasRedisTemplate<String, RedisTicketDocument> ticketRedisTemplate;

        @Autowired
        @Qualifier(RedisKeyGeneratorFactory.BEAN_NAME)
        private RedisKeyGeneratorFactory redisKeyGeneratorFactory;

        @Test
        void verifySessionsLastAsLongAsLongestLogin() throws Throwable {
            val principalId = UUID.randomUUID().toString();
            val authentication = CoreAuthenticationTestUtils.getAuthentication(principalId);
            val longLived = new TicketGrantingTicketImpl(new TicketGrantingTicketIdGenerator(10, StringUtils.EMPTY)
                .getNewTicketId(TicketGrantingTicket.PREFIX), authentication, new HardTimeoutExpirationPolicy(3600));
            ticketRegistry.addTicket(longLived);
            val shortLived = new TicketGrantingTicketImpl(new TicketGrantingTicketIdGenerator(10, StringUtils.EMPTY)
                .getNewTicketId(TicketGrantingTicket.PREFIX), authentication, new HardTimeoutExpirationPolicy(1));
            ticketRegistry.addTicket(shortLived);

            val keyGenerator = redisKeyGeneratorFactory.getRedisKeyGenerator(Principal.class.getName()).orElseThrow();
            val key = keyGenerator.forId(principalId);
            assertEquals(2, ticketRedisTemplate.boundZSetOps(key).size());
            assertTrue(ticketRedisTemplate.getExpire(key) > 3000);

            await().untilAsserted(() -> assertEquals(1, ticketRegistry.countSessionsFor(principalId)));
            try (val sessions = ticketRegistry.getSessionsFor(principalId)) {
                assertEquals(List.of(longLived.getId()), sessions.map(Ticket::getId).toList());
            }
            assertTrue(ticketRedisTemplate.getExpire(key) > 3000);
            ticketRegistry.deleteTicket(longLived);
            assertEquals(0, ticketRegistry.countSessionsFor(principalId));
        }
    }

    @Nested
    @SpringBootTest(
        classes = {
            CasRedisCoreAutoConfiguration.class,
            CasRedisTicketRegistryAutoConfiguration.class,
            BaseTicketRegistryTests.SharedTestConfiguration.class
        }, properties = {
        "cas.ticket.tgt.core.service-tracking-policy=MOST_RECENT",
        "cas.ticket.registry.redis.host=localhost",
        "cas.ticket.registry.redis.port=6379",
        "cas.ticket.registry.redis.database=5",
        "cas.ticket.registry.redis.enable-redis-search=false"
    })
    @ExtendWith(CasTestExtension.class)
    class ConcurrentAddTicketGrantingTicketTests {
        @Autowired
        @Qualifier(TicketRegistry.BEAN_NAME)
        private TicketRegistry ticketRegistry;

        @Test
        void verifyConcurrentAddTicket() {
            val principalId = UUID.randomUUID().toString();
            val testHasFailed = new AtomicBoolean();
            val threads = new ArrayList<Thread>();
            for (var i = 1; i <= 100; i++) {
                val runnable = new RunnableAddTicketGrantingTicket(ticketRegistry, principalId, 100);
                val thread = Thread.ofVirtual();
                thread.name("Thread-" + i);
                thread.uncaughtExceptionHandler((t, e) -> {
                    LoggingUtils.error(LOGGER, e);
                    testHasFailed.set(true);
                });
                threads.add(thread.start(runnable));
            }
            for (val thread : threads) {
                try {
                    thread.join();
                } catch (final Throwable e) {
                    fail(e);
                }
            }
            if (testHasFailed.get()) {
                fail("Test failed");
            }
        }

        @RequiredArgsConstructor
        private static final class RunnableAddTicketGrantingTicket implements Runnable {
            private final TicketRegistry ticketRegistry;
            private final String principalId;
            private final int max;

            @Override
            public void run() {
                val authentication = CoreAuthenticationTestUtils.getAuthentication(principalId);
                val ticketGenerator = new TicketGrantingTicketIdGenerator(10, StringUtils.EMPTY);
                for (var i = 0; i < max; i++) {
                    val tgtId = ticketGenerator.getNewTicketId(TicketGrantingTicket.PREFIX);
                    val tgt = new TicketGrantingTicketImpl(tgtId, authentication, NeverExpiresExpirationPolicy.INSTANCE);
                    FunctionUtils.doUnchecked(_ -> ticketRegistry.addTicket(tgt));
                }
            }
        }
    }

    @Nested
    @SpringBootTest(
        classes = {
            CasRedisCoreAutoConfiguration.class,
            CasRedisTicketRegistryAutoConfiguration.class,
            BaseTicketRegistryTests.SharedTestConfiguration.class
        }, properties = {
        "cas.ticket.tgt.core.service-tracking-policy=ALL",
        "cas.ticket.registry.redis.host=localhost",
        "cas.ticket.registry.redis.port=6379",
        "cas.ticket.registry.redis.database=6",
        "cas.ticket.registry.redis.enable-redis-search=false"
    })
    @ExtendWith(CasTestExtension.class)
    class ConcurrentAddProxyTicketTests {
        @Autowired
        @Qualifier(TicketRegistry.BEAN_NAME)
        private TicketRegistry ticketRegistry;

        @Autowired
        @Qualifier(TicketTrackingPolicy.BEAN_NAME_SERVICE_TICKET_TRACKING)
        private TicketTrackingPolicy serviceTicketSessionTrackingPolicy;

        @Autowired
        @Qualifier(WebApplicationService.BEAN_NAME_FACTORY)
        private ServiceFactory<WebApplicationService> webApplicationServiceFactory;


        @Test
        void verifyConcurrentAddTicket() throws Throwable {
            val principalId = UUID.randomUUID().toString();
            val authentication = CoreAuthenticationTestUtils.getAuthentication(principalId);
            val tgtGenerator = new ProxyGrantingTicketIdGenerator(10, StringUtils.EMPTY);
            val pgt = new ProxyGrantingTicketImpl(tgtGenerator.getNewTicketId(TicketGrantingTicket.PREFIX),
                authentication, NeverExpiresExpirationPolicy.INSTANCE);
            ticketRegistry.addTicket(pgt);

            val request = new MockHttpServletRequest();
            request.setParameter(CasProtocolConstants.PARAMETER_SERVICE, "http://foo.com");
            val service = webApplicationServiceFactory.createService(request);

            val testHasFailed = new AtomicBoolean();
            val threads = new ArrayList<Thread>();
            for (var i = 1; i <= 3; i++) {
                val runnable = new RunnableAddProxyTicket(ticketRegistry, pgt, service, serviceTicketSessionTrackingPolicy, 100);
                val thread = new Thread(runnable);
                thread.setName("Thread-" + i);
                thread.setUncaughtExceptionHandler((t, e) -> {
                    LoggingUtils.error(LOGGER, e);
                    testHasFailed.set(true);
                });
                threads.add(thread);
                thread.start();
            }
            for (val thread : threads) {
                try {
                    thread.join();
                } catch (final Throwable e) {
                    fail(e);
                }
            }
            if (testHasFailed.get()) {
                fail("Test failed");
            }
        }

        @RequiredArgsConstructor
        private static final class RunnableAddProxyTicket implements Runnable {
            private final TicketRegistry ticketRegistry;
            private final ProxyGrantingTicket proxyGrantingTicket;
            private final Service service;
            private final TicketTrackingPolicy serviceTicketSessionTrackingPolicy;
            private final int max;

            @Override
            public void run() {
                val ptGenerator = new ProxyTicketIdGenerator(10, StringUtils.EMPTY);
                for (var i = 0; i < max; i++) {
                    val proxyTicket = proxyGrantingTicket.grantProxyTicket(ptGenerator.getNewTicketId(ProxyTicket.PREFIX),
                        service, new HardTimeoutExpirationPolicy(20), serviceTicketSessionTrackingPolicy);
                    FunctionUtils.doUnchecked(_ -> ticketRegistry.addTicket(proxyTicket));
                }
            }
        }
    }
    
    @Nested
    @SpringBootTest(
        classes = {
            CasRedisCoreAutoConfiguration.class,
            CasRedisTicketRegistryAutoConfiguration.class,
            BaseTicketRegistryTests.SharedTestConfiguration.class
        },
        properties = {
            "cas.ticket.tgt.core.service-tracking-policy=MOST_RECENT",
            "cas.ticket.registry.redis.host=localhost",
            "cas.ticket.registry.redis.port=6379",
            "cas.ticket.registry.redis.database=10",
            "cas.ticket.registry.redis.enable-redis-search=false",
            "cas.slo.disabled=true",
            "cas.ticket.registry.redis.crypto.encryption.key=BXRiSBWJcRksTizjdaCoLw",
            "cas.ticket.registry.redis.crypto.signing.key=cAPyoHMrOMWrwydOXzBA-ufZQM-TilnLjbRgMQWlUlwFmy07bOtAgCIdNBma3c5P4ae_JV6n1OpOAYqSh2NkmQ"
        })
    @ExtendWith(CasTestExtension.class)
    class DisabledSloTests {
        @Autowired
        @Qualifier(TicketRegistry.BEAN_NAME)
        private TicketRegistry ticketRegistry;

        @Autowired
        @Qualifier(TicketTrackingPolicy.BEAN_NAME_SERVICE_TICKET_TRACKING)
        private TicketTrackingPolicy serviceTicketSessionTrackingPolicy;
        
        @Test
        void verifyServicesUntrackedWithSloOff() throws Exception {
            val authn = CoreAuthenticationTestUtils.getAuthentication(
                Map.of("cn", List.of("cn1", "cn2"), "givenName", List.of("g1", "g2"),
                    "authn-context", List.of("mfa-example")));
            val ticketGrantingTicket = new TicketGrantingTicketImpl(
                BaseTicketRegistryTests.TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                authn, NeverExpiresExpirationPolicy.INSTANCE);
            ticketRegistry.addTicket(ticketGrantingTicket);
            val st = ticketGrantingTicket.grantServiceTicket(
                BaseTicketRegistryTests.TestTicketIdentifiers.generate().serviceTicketId(),
                RegisteredServiceTestUtils.getService(),
                NeverExpiresExpirationPolicy.INSTANCE, false,
                serviceTicketSessionTrackingPolicy);
            ticketRegistry.addTicket(st);
            assertEquals(1, ticketGrantingTicket.getServices().size());
            ticketRegistry.updateTicket(ticketGrantingTicket);

            val ticket = ticketRegistry.getTicket(ticketGrantingTicket.getId(), TicketGrantingTicket.class);
            assertNotNull(ticket);
            assertTrue(ticket.getServices().isEmpty());
        }

    }

    /**
     * Temporary measurement, to be removed once the handling of attribute values in the search index is decided: what the
     * attribute values of single sign-on sessions cost Redis. Runs only with {@code REDIS_ATTRIBUTE_MEASUREMENT=true},
     * against database 0 with the search index, and empties the registry before and after.
     */
    @Nested
    @EnabledIfEnvironmentVariable(named = "REDIS_ATTRIBUTE_MEASUREMENT", matches = "true")
    @TestPropertySource(properties = {
        "cas.ticket.registry.redis.protocol-version=RESP2",
        "cas.ticket.registry.redis.host=localhost",
        "cas.ticket.registry.redis.port=6379",
        "cas.ticket.registry.redis.pool.max-active=64",
        "cas.ticket.registry.redis.pool.enabled=true",
        "CasFeatureModule.TicketRegistry.redis-messaging.enabled=false",
        "cas.ticket.registry.redis.crypto.enabled=false"
    })
    @Tag("TicketRegistryTestWithoutEncryption")
    class AttributeIndexMeasurementPlainTests extends BaseRedisSentinelTicketRegistryTests {
        @Autowired
        @Qualifier(RedisModulesOperations.BEAN_NAME)
        private RedisModulesOperations redisModulesOperations;

        @RepeatedTest(1)
        void measureAttributeIndex() throws Throwable {
            new AttributeIndexMeasurement(getNewTicketRegistry(), redisModulesOperations, "off").run();
        }
    }

    /**
     * Temporary measurement, to be removed with {@link AttributeIndexMeasurementPlainTests}, with tickets encrypted.
     */
    @Nested
    @EnabledIfEnvironmentVariable(named = "REDIS_ATTRIBUTE_MEASUREMENT", matches = "true")
    @TestPropertySource(properties = {
        "cas.ticket.registry.redis.protocol-version=RESP2",
        "cas.ticket.registry.redis.host=localhost",
        "cas.ticket.registry.redis.port=6379",
        "cas.ticket.registry.redis.pool.max-active=64",
        "cas.ticket.registry.redis.pool.enabled=true",
        "CasFeatureModule.TicketRegistry.redis-messaging.enabled=false",
        "cas.ticket.registry.redis.crypto.enabled=true",
        "cas.ticket.registry.redis.crypto.encryption.key=BXRiSBWJcRksTizjdaCoLw",
        "cas.ticket.registry.redis.crypto.signing.key=cAPyoHMrOMWrwydOXzBA-ufZQM-TilnLjbRgMQWlUlwFmy07bOtAgCIdNBma3c5P4ae_JV6n1OpOAYqSh2NkmQ"
    })
    @Tag("TicketRegistryTestWithEncryption")
    class AttributeIndexMeasurementEncryptedTests extends BaseRedisSentinelTicketRegistryTests {
        @Autowired
        @Qualifier(RedisModulesOperations.BEAN_NAME)
        private RedisModulesOperations redisModulesOperations;

        @RepeatedTest(1)
        void measureAttributeIndex() throws Throwable {
            new AttributeIndexMeasurement(getNewTicketRegistry(), redisModulesOperations, "on").run();
        }
    }

    /**
     * Adds single sign-on sessions whose principal and authentication carry a directory-like set of attributes, then
     * measures Redis memory, the size of the search index, the sizes of a session's hash and the time Redis spends
     * writing a session again, which includes indexing it: first with the attribute values as the registry stores them,
     * then with each value replaced by a fixed-size hash of its name and lower-cased value, then with no attribute values.
     * The search index is built again from the stored sessions before each measurement, so that its size does not
     * include entries that a background collection has not yet reclaimed.
     *
     * @param ticketRegistry          the ticket registry
     * @param redisModulesOperations  the search index operations
     * @param crypto                  whether tickets are encrypted, for the report
     */
    private record AttributeIndexMeasurement(TicketRegistry ticketRegistry, RedisModulesOperations redisModulesOperations, String crypto) {
        private static final String INDEX_NAME = RedisTicketDocument.class.getSimpleName() + "TagIndex";

        private static final String TAG_SEPARATOR = String.valueOf((char) 0x1F);

        private static final String SESSION_KEYS = RedisKeyGenerator.REDIS_NAMESPACE_TICKETS + ':' + TicketGrantingTicket.PREFIX + ":*";

        private static final int BATCH_SIZE = 1000;

        private static final int GROUPS = 500;

        private static final TicketGrantingTicketIdGenerator ID_GENERATOR = new TicketGrantingTicketIdGenerator(10, StringUtils.EMPTY);

        private static final ProtocolKeyword INDEX_INFO = new ProtocolKeyword() {
            private final byte[] bytes = toString().getBytes(StandardCharsets.US_ASCII);

            @Override
            public byte[] getBytes() {
                return bytes.clone();
            }

            @Override
            public String toString() {
                return "FT.INFO";
            }
        };

        void run() throws Exception {
            val sessions = Integer.parseInt(StringUtils.defaultIfBlank(System.getenv("REDIS_ATTRIBUTE_MEASUREMENT_SESSIONS"), "100000"));
            val groups = Math.min(GROUPS, Integer.parseInt(StringUtils.defaultIfBlank(System.getenv("REDIS_ATTRIBUTE_MEASUREMENT_GROUPS"), "20")));
            val client = RedisClient.create(RedisURI.create("localhost", 6379));
            client.setOptions(ClientOptions.builder().protocolVersion(ProtocolVersion.RESP2).build());
            try (val connection = client.connect(ByteArrayCodec.INSTANCE)) {
                val commands = connection.sync();
                ticketRegistry.deleteAll();
                rebuildIndex(commands);
                val baseline = usedMemory(commands);
                val stopWatch = StopWatch.createStarted();
                IntStream.range(0, sessions).parallel().forEach(Unchecked.intConsumer(index -> ticketRegistry.addTicket(newSession(index, groups))));
                LOGGER.info("[crypto: [{}]] Added [{}] sessions with [{}] groups each in [{}] ms", crypto, sessions, groups, stopWatch.getTime());

                val rows = new ArrayList<String>();
                rows.add(measure(commands, "as stored today", sessions, baseline));
                rewriteAttributes(connection, true);
                rebuildIndex(commands);
                rows.add(measure(commands, "fixed-size hashes", sessions, baseline));
                rewriteAttributes(connection, false);
                rebuildIndex(commands);
                rows.add(measure(commands, "not indexed", sessions, baseline));

                val report = String.join("\n", rows) + "\n";
                LOGGER.info("Attribute values in the search index, [{}] sessions with [{}] groups:\n[{}]", sessions, groups, report);
                Files.writeString(Path.of("build", "redis-attribute-measurement.md"), report, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } finally {
                ticketRegistry.deleteAll();
                client.shutdown();
            }
        }

        private static Ticket newSession(final int index, final int groups) {
            val user = "user-" + index;
            val principalAttributes = new LinkedHashMap<String, List<Object>>();
            principalAttributes.put("uid", List.of(user));
            principalAttributes.put("cn", List.of("User Number " + index));
            principalAttributes.put("displayName", List.of("User Number " + index));
            principalAttributes.put("givenName", List.of("User"));
            principalAttributes.put("sn", List.of("Number-" + index));
            principalAttributes.put("mail", List.of(user + "@example.org"));
            principalAttributes.put("eduPersonPrincipalName", List.of(user + "@example.org"));
            principalAttributes.put("employeeNumber", List.of(String.valueOf(100_000 + index)));
            principalAttributes.put("department", List.of("Department " + (index % 50)));
            principalAttributes.put("title", List.of("Title " + (index % 20)));
            principalAttributes.put("eduPersonAffiliation", List.of("member", "staff", "employee"));
            principalAttributes.put("memberOf", ThreadLocalRandom.current().ints(0, GROUPS).distinct().limit(groups)
                .mapToObj(group -> (Object) "cn=group-%d,ou=groups,dc=example,dc=org".formatted(group))
                .toList());
            val authenticationAttributes = new LinkedHashMap<String, List<Object>>();
            authenticationAttributes.put("credentialType", List.of("UsernamePasswordCredential"));
            authenticationAttributes.put("authenticationMethod", List.of("LdapAuthenticationHandler"));
            authenticationAttributes.put("successfulAuthenticationHandlers", List.of("LdapAuthenticationHandler"));
            authenticationAttributes.put("isFromNewLogin", List.of(Boolean.TRUE));
            authenticationAttributes.put("longTermAuthenticationRequestTokenUsed", List.of(Boolean.FALSE));
            authenticationAttributes.put("clientIpAddress", List.of("10.%d.%d.%d".formatted((index >> 16) & 0xFF, (index >> 8) & 0xFF, index & 0xFF)));
            authenticationAttributes.put("serverIpAddress", List.of("10.0.0.1"));
            authenticationAttributes.put("userAgent", List.of("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"));
            val authentication = CoreAuthenticationTestUtils.getAuthentication(
                CoreAuthenticationTestUtils.getPrincipal(user, principalAttributes), authenticationAttributes);
            return new TicketGrantingTicketImpl(ID_GENERATOR.getNewTicketId(TicketGrantingTicket.PREFIX), authentication,
                new HardTimeoutExpirationPolicy(28_800));
        }

        private String measure(final RedisCommands<byte[], byte[]> commands, final String attributeValues,
                               final int sessions, final long baseline) {
            val info = indexInfo(commands);
            val keys = Iterators.partition(ScanIterator.scan(commands, ScanArgs.Builder.matches(SESSION_KEYS).limit(BATCH_SIZE)), BATCH_SIZE).next();
            val attributesField = toBytes(RedisTicketDocument.FIELD_NAME_ATTRIBUTES);
            val bodyField = toBytes(RedisTicketDocument.FIELD_NAME_BODY);
            var hashMemory = 0L;
            var attributesSize = 0L;
            var bodySize = 0L;
            var keyLength = 0L;
            var values = 0L;
            for (val key : keys) {
                hashMemory += Objects.requireNonNullElse(commands.memoryUsage(key), 0L);
                attributesSize += commands.hstrlen(key, attributesField);
                bodySize += commands.hstrlen(key, bodyField);
                keyLength += key.length;
                values += Optional.ofNullable(commands.hget(key, attributesField))
                    .map(tags -> StringUtils.split(new String(tags, StandardCharsets.UTF_8), TAG_SEPARATOR).length)
                    .orElse(0);
            }
            var userIndexMemory = 0L;
            var sessionsMemory = 0L;
            for (var index = 0; index < keys.size(); index++) {
                val principal = ticketRegistry.digestIdentifier(("user-" + index).toLowerCase(Locale.ROOT));
                userIndexMemory += Objects.requireNonNullElse(commands.memoryUsage(toBytes(RedisKeyGenerator.forPrincipalTickets(principal))), 0L);
                sessionsMemory += Objects.requireNonNullElse(commands.memoryUsage(
                    toBytes(RedisKeyGenerator.REDIS_NAMESPACE_PRINCIPALS + ':' + principal)), 0L);
            }
            commands.configResetstat();
            keys.forEach(key -> commands.hset(key, commands.hgetall(key)));
            val hsetMicros = Arrays.stream(StringUtils.split(commands.info("commandstats"), "\r\n"))
                .filter(line -> line.startsWith("cmdstat_hset:"))
                .flatMap(line -> Arrays.stream(StringUtils.split(StringUtils.substringAfter(line, ':'), ',')))
                .filter(entry -> entry.startsWith("usec_per_call="))
                .map(entry -> StringUtils.substringAfter(entry, '='))
                .findFirst()
                .orElse("n/a");
            val count = keys.size();
            val row = "| %s | %s | %,d | %s | %s | %s | %,d | %,d | %,d | %.1f | %,d | %,d | %,d | %s |".formatted(
                crypto, attributeValues, (usedMemory(commands) - baseline) / sessions,
                info.getOrDefault("total_index_memory_sz_mb", "n/a"), info.getOrDefault("tag_overhead_sz_mb", "n/a"),
                info.getOrDefault("inverted_sz_mb", "n/a"), hashMemory / count, attributesSize / count, bodySize / count,
                (double) values / count, keyLength / count, userIndexMemory / count, sessionsMemory / count, hsetMicros);
            LOGGER.info("[crypto: [{}]] [{}]; index statistics [{}]", crypto, row, info);
            return row;
        }

        /**
         * Rewrite the attribute values of every session: each value replaced by the URL-safe Base64 of the SHA-256 of
         * its lower-cased name and value, or the field removed.
         *
         * @param connection the connection
         * @param hashed     whether to hash the values rather than remove them
         */
        private static void rewriteAttributes(final StatefulRedisConnection<byte[], byte[]> connection, final boolean hashed) throws Exception {
            val commands = connection.async();
            val field = toBytes(RedisTicketDocument.FIELD_NAME_ATTRIBUTES);
            val batches = Iterators.partition(ScanIterator.scan(connection.sync(), ScanArgs.Builder.matches(SESSION_KEYS).limit(BATCH_SIZE)), BATCH_SIZE);
            while (batches.hasNext()) {
                val keys = batches.next();
                val writes = new ArrayList<RedisFuture<?>>();
                if (hashed) {
                    val reads = keys.stream().map(key -> commands.hget(key, field)).toList();
                    LettuceFutures.awaitAll(Duration.ofMinutes(1), reads.toArray(Future[]::new));
                    for (var index = 0; index < keys.size(); index++) {
                        val tags = reads.get(index).get();
                        if (tags != null) {
                            writes.add(commands.hset(keys.get(index), field, toBytes(toHashedTags(new String(tags, StandardCharsets.UTF_8)))));
                        }
                    }
                } else {
                    keys.forEach(key -> writes.add(commands.hdel(key, field)));
                }
                LettuceFutures.awaitAll(Duration.ofMinutes(1), writes.toArray(Future[]::new));
            }
        }

        private static String toHashedTags(final String tags) throws Exception {
            val digest = MessageDigest.getInstance("SHA-256");
            return Arrays.stream(StringUtils.split(tags, TAG_SEPARATOR))
                .map(tag -> Base64.getUrlEncoder().withoutPadding().encodeToString(digest.digest(toBytes(tag.toLowerCase(Locale.ROOT)))))
                .collect(Collectors.joining(TAG_SEPARATOR));
        }

        private void rebuildIndex(final RedisCommands<byte[], byte[]> commands) {
            redisModulesOperations.dropIndex(INDEX_NAME);
            redisModulesOperations.createIndexes(INDEX_NAME, RedisKeyGenerator.REDIS_NAMESPACE_TICKETS + ':', List.of(
                new RedisModulesOperations.TagField(RedisTicketDocument.FIELD_NAME_PREFIX, TAG_SEPARATOR, true),
                new RedisModulesOperations.TagField(RedisTicketDocument.FIELD_NAME_SERVICE, TAG_SEPARATOR, true),
                new RedisModulesOperations.TagField(RedisTicketDocument.FIELD_NAME_ATTRIBUTES, TAG_SEPARATOR, false)));
            await().atMost(Duration.ofHours(1)).pollInterval(Duration.ofSeconds(1)).until(() -> {
                val info = indexInfo(commands);
                return "0".equals(info.get("indexing")) && Strings.CS.startsWith(info.get("percent_indexed"), "1");
            });
        }

        private static Map<String, String> indexInfo(final RedisCommands<byte[], byte[]> commands) {
            val reply = commands.dispatch(INDEX_INFO, new NestedMultiOutput<>(ByteArrayCodec.INSTANCE),
                new CommandArgs<>(ByteArrayCodec.INSTANCE).add(INDEX_NAME));
            val info = new LinkedHashMap<String, String>();
            for (var index = 0; index + 1 < reply.size(); index += 2) {
                info.put(toText(reply.get(index)), toText(reply.get(index + 1)));
            }
            return info;
        }

        private static long usedMemory(final RedisCommands<byte[], byte[]> commands) {
            return Arrays.stream(StringUtils.split(commands.info("memory"), "\r\n"))
                .filter(line -> line.startsWith("used_memory:"))
                .map(line -> Long.parseLong(StringUtils.substringAfter(line, ':')))
                .findFirst()
                .orElseThrow();
        }

        private static String toText(final Object value) {
            return value instanceof final byte[] bytes ? new String(bytes, StandardCharsets.UTF_8) : String.valueOf(value);
        }

        private static byte[] toBytes(final String value) {
            return value.getBytes(StandardCharsets.UTF_8);
        }
    }

    private static Map<String, byte[]> readTicketHash(final CasRedisTemplate<String, RedisTicketDocument> template,
                                                      final TicketRegistry ticketRegistry, final Ticket ticket) {
        val redisKey = RedisKeyGenerator.REDIS_NAMESPACE_TICKETS + ':' + ticket.getPrefix() + ':' + ticketRegistry.digestIdentifier(ticket.getId());
        val hash = template.execute((RedisCallback<Map<byte[], byte[]>>) connection ->
            connection.hashCommands().hGetAll(redisKey.getBytes(StandardCharsets.UTF_8)));
        val fields = new HashMap<String, byte[]>();
        Objects.requireNonNull(hash).forEach((name, value) -> fields.put(new String(name, StandardCharsets.UTF_8), value));
        return fields;
    }
}
