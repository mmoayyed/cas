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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.time.StopWatch;
import org.jooq.lambda.Unchecked;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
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
            assertTrue(toRedisKey(ticketGrantingTicket).length() <= 64);
            assertEquals("listpack", ticketRedisTemplate.execute((RedisCallback<String>) connection ->
                Objects.requireNonNull(connection.keyCommands().encodingOf(indexKey.getBytes(StandardCharsets.UTF_8))).raw()));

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
                val hash = readTicketHash(ticketRedisTemplate, ticketGrantingTicket);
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

        @RepeatedTest(2)
        void verifyRegularTicketWithRememberMeEnabledLivesByIdleTimeInRedis() throws Throwable {
            val expirationPolicy = new RememberMeDelegatingExpirationPolicy();
            expirationPolicy.addPolicy(RememberMeDelegatingExpirationPolicy.POLICY_NAME_REMEMBER_ME, new HardTimeoutExpirationPolicy(3600));
            expirationPolicy.addPolicy(BaseDelegatingExpirationPolicy.POLICY_NAME_DEFAULT, new TimeoutExpirationPolicy(60));
            val principalId = UUID.randomUUID().toString();
            val ticketGrantingTicket = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                CoreAuthenticationTestUtils.getAuthentication(principalId), expirationPolicy);
            getNewTicketRegistry().addTicket(ticketGrantingTicket);
            val expiresIn = ticketRedisTemplate.getExpire(toRedisKey(ticketGrantingTicket));
            assertTrue(expiresIn > 0 && expiresIn <= 60);
            assertEquals(1, getNewTicketRegistry().countSessionsFor(principalId));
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

            val cacheKey = RedisKeyGenerator.digest(tgt.getId());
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
                val cacheKey = RedisKeyGenerator.digest(tgt.getId());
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
                val cacheKey = RedisKeyGenerator.digest(tgt.getId());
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

        @RepeatedTest(1)
        void verifySessionsKeepTheirOrderWhenSomeAreCached() throws Throwable {
            val authentication = CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString());
            val principalId = authentication.getPrincipal().getId();
            val generator = new TicketGrantingTicketIdGenerator(10, StringUtils.EMPTY);
            val ticketIds = Stream.generate(() -> generator.getNewTicketId(TicketGrantingTicket.PREFIX))
                .limit(4)
                .toList();
            for (val ticketId : ticketIds) {
                getNewTicketRegistry().addTicket(new TicketGrantingTicketImpl(ticketId, authentication, NeverExpiresExpirationPolicy.INSTANCE));
            }
            try {
                ticketIds.forEach(ticketId -> redisTicketRegistryCache.invalidate(RedisKeyGenerator.digest(ticketId)));
                val uncachedOrder = getNewTicketRegistry().getSessionsFor(principalId).map(Ticket::getId).toList();
                assertEquals(ticketIds.size(), uncachedOrder.size());

                val lastSession = uncachedOrder.getLast();
                assertNotNull(getNewTicketRegistry().getTicket(lastSession));
                await().untilAsserted(() -> assertNotNull(redisTicketRegistryCache.getIfPresent(RedisKeyGenerator.digest(lastSession))));
                assertEquals(uncachedOrder, getNewTicketRegistry().getSessionsFor(principalId).map(Ticket::getId).toList());
            } finally {
                ticketIds.forEach(Unchecked.consumer(ticketId -> getNewTicketRegistry().deleteTicket(ticketId)));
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
        void verifyUndecodedQueryOfPrincipalReturnsOnlyItsTicketKeysOfType() throws Throwable {
            val authentication = CoreAuthenticationTestUtils.getAuthentication("CasUser-%s".formatted(UUID.randomUUID()));
            val ticketGrantingTicket = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                authentication, NeverExpiresExpirationPolicy.INSTANCE);
            getNewTicketRegistry().addTicket(ticketGrantingTicket);
            val serviceTicket = ticketGrantingTicket.grantServiceTicket(TestTicketIdentifiers.generate().serviceTicketId(),
                RegisteredServiceTestUtils.getService(), NeverExpiresExpirationPolicy.INSTANCE, false, serviceTicketSessionTrackingPolicy);
            getNewTicketRegistry().addTicket(serviceTicket);
            val otherServiceTicket = ticketGrantingTicket.grantServiceTicket(TestTicketIdentifiers.generate().serviceTicketId(),
                RegisteredServiceTestUtils.getService(), NeverExpiresExpirationPolicy.INSTANCE, false, serviceTicketSessionTrackingPolicy);
            getNewTicketRegistry().addTicket(otherServiceTicket);
            getNewTicketRegistry().updateTicket(ticketGrantingTicket);
            val otherAuthentication = CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString());
            val otherTicketGrantingTicket = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                otherAuthentication, NeverExpiresExpirationPolicy.INSTANCE);
            getNewTicketRegistry().addTicket(otherTicketGrantingTicket);
            val strangerServiceTicket = otherTicketGrantingTicket.grantServiceTicket(TestTicketIdentifiers.generate().serviceTicketId(),
                RegisteredServiceTestUtils.getService(), NeverExpiresExpirationPolicy.INSTANCE, false, serviceTicketSessionTrackingPolicy);
            getNewTicketRegistry().addTicket(strangerServiceTicket);
            try {
                val principal = authentication.getPrincipal().getId().toUpperCase(Locale.ROOT);
                val criteria = new TicketRegistryQueryCriteria().setDecode(Boolean.FALSE).setType(ServiceTicket.PREFIX).setPrincipal(principal);
                assertEquals(Set.of(toRedisKey(serviceTicket), toRedisKey(otherServiceTicket)), Set.copyOf(getNewTicketRegistry().query(criteria)));
                assertEquals(1, getNewTicketRegistry().query(criteria.withCount(1L)).size());
                assertEquals(List.of(toRedisKey(ticketGrantingTicket)), getNewTicketRegistry().query(criteria.withType(TicketGrantingTicket.PREFIX)));

                assertEquals(List.of(toRedisKey(serviceTicket)), getNewTicketRegistry().query(criteria.withId(serviceTicket.getId())));
                assertEquals(List.of(), getNewTicketRegistry().query(criteria.withId(strangerServiceTicket.getId())));
                assertEquals(List.of(), getNewTicketRegistry().query(criteria.withId(serviceTicket.getId())
                    .withPrincipal(otherAuthentication.getPrincipal().getId())));

                ticketRedisTemplate.delete(toRedisKey(otherServiceTicket));
                assertEquals(List.of(toRedisKey(serviceTicket)), getNewTicketRegistry().query(criteria));
                assertEquals(List.of(), getNewTicketRegistry().query(criteria.withId(otherServiceTicket.getId())));
            } finally {
                getNewTicketRegistry().deleteTicket(ticketGrantingTicket);
                getNewTicketRegistry().deleteTicket(otherTicketGrantingTicket);
            }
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
                    + RedisKeyGenerator.digest(serviceTicket.getId());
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
            val otherSpelling = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                CoreAuthenticationTestUtils.getAuthentication(principalId.toLowerCase(Locale.ROOT)), NeverExpiresExpirationPolicy.INSTANCE);
            getNewTicketRegistry().addTicket(otherSpelling);
            try (val sessions = getNewTicketRegistry().getSessionsFor(principalId)) {
                assertEquals(List.of(ticketGrantingTicket.getId()), sessions.map(Ticket::getId).toList());
            }
            assertEquals(2, getNewTicketRegistry().countSessionsFor(principalId.toLowerCase(Locale.ROOT)));
            assertEquals(2, getNewTicketRegistry().deleteTicketsFor(principalId.toUpperCase(Locale.ROOT)));
            assertNull(getNewTicketRegistry().getTicket(otherSpelling.getId()));
            assertNull(getNewTicketRegistry().getTicket(ticketGrantingTicket.getId()));
            assertEquals(0, getNewTicketRegistry().countSessionsFor(principalId));
        }

        @RepeatedTest(1)
        void verifyTicketIsStoredAsDeflatedJson() throws Throwable {
            val ticketGrantingTicket = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString(),
                    Map.of("cn", List.of("casuser"), "sid", List.of(UUID.randomUUID().toString()))),
                NeverExpiresExpirationPolicy.INSTANCE);
            getNewTicketRegistry().addTicket(ticketGrantingTicket);
            val serviceTicket = ticketGrantingTicket.grantServiceTicket(TestTicketIdentifiers.generate().serviceTicketId(),
                RegisteredServiceTestUtils.getService(), NeverExpiresExpirationPolicy.INSTANCE, false, serviceTicketSessionTrackingPolicy);
            getNewTicketRegistry().addTicket(serviceTicket);
            try {
                val hash = readTicketHash(ticketRedisTemplate, serviceTicket);
                assertTrue(hash.keySet().containsAll(List.of(RedisTicketDocument.FIELD_NAME_BODY, RedisTicketDocument.FIELD_NAME_TYPE,
                    RedisTicketDocument.FIELD_NAME_PREFIX, RedisTicketDocument.FIELD_NAME_SERVICE)));
                assertTrue(RedisTicketDocument.FIELD_NAMES.containsAll(hash.keySet()));
                assertFalse(hash.containsKey(RedisTicketDocument.FIELD_NAME_ATTRIBUTES));
                assertTrue(readTicketHash(ticketRedisTemplate, ticketGrantingTicket)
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
        void verifyTicketAddedAgainDropsFieldsItNoLongerHas() throws Throwable {
            val principal = UUID.randomUUID().toString();
            val ticketGrantingTicketId = TestTicketIdentifiers.generate().ticketGrantingTicketId();
            val withSessionId = new TicketGrantingTicketImpl(ticketGrantingTicketId,
                CoreAuthenticationTestUtils.getAuthentication(principal, Map.of("sid", List.of(UUID.randomUUID().toString()))),
                NeverExpiresExpirationPolicy.INSTANCE);
            getNewTicketRegistry().addTicket(withSessionId);
            try {
                assertTrue(readTicketHash(ticketRedisTemplate, withSessionId).containsKey(RedisTicketDocument.FIELD_NAME_ATTRIBUTES));
                val withoutSessionId = new TicketGrantingTicketImpl(ticketGrantingTicketId,
                    CoreAuthenticationTestUtils.getAuthentication(principal), NeverExpiresExpirationPolicy.INSTANCE);
                getNewTicketRegistry().addTicket(withoutSessionId);
                assertFalse(readTicketHash(ticketRedisTemplate, withoutSessionId).containsKey(RedisTicketDocument.FIELD_NAME_ATTRIBUTES));

                val newTicket = new TicketGrantingTicketImpl(TestTicketIdentifiers.generate().ticketGrantingTicketId(),
                    CoreAuthenticationTestUtils.getAuthentication(principal), NeverExpiresExpirationPolicy.INSTANCE);
                getNewTicketRegistry().addTicket(newTicket);
                assertEquals(Set.of(RedisTicketDocument.FIELD_NAME_BODY, RedisTicketDocument.FIELD_NAME_TYPE, RedisTicketDocument.FIELD_NAME_PREFIX),
                    readTicketHash(ticketRedisTemplate, newTicket).keySet());
            } finally {
                getNewTicketRegistry().deleteTicketsFor(principal);
            }
        }

        @RepeatedTest(1)
        void verifySearchMatchesWholeServiceAndAttributeValues() throws Throwable {
            val id = UUID.randomUUID().toString();
            val sessionIndex = "_%s,session;index=1".formatted(id);
            val group = "cn=%s,ou=Groups, dc=example".formatted(id);
            val authentication = CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString(),
                Map.of("sessionindex", List.of(sessionIndex, "everyone"), "memberOf", List.of(group)));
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
                    Map.of("sessionindex", List.of(sessionIndex.toUpperCase(Locale.ENGLISH))))) {
                    assertEquals(List.of(ticketGrantingTicket.getId()), sessions.map(Ticket::getId).toList());
                }
                try (val sessions = getNewTicketRegistry().getSessionsWithAttributes(Map.of("sessionindex", List.of("_" + id)))) {
                    assertEquals(0, sessions.count());
                }
                val tags = new String(readTicketHash(ticketRedisTemplate, ticketGrantingTicket)
                    .get(RedisTicketDocument.FIELD_NAME_ATTRIBUTES), StandardCharsets.UTF_8);
                assertEquals(Set.of("sessionindex=" + sessionIndex, "sessionindex=everyone"), Set.of(StringUtils.split(tags, (char) 0x1F)));
                try (val sessions = getNewTicketRegistry().getSessionsWithAttributes(Map.of("memberOf", List.of(group.toUpperCase(Locale.ENGLISH))))) {
                    assertEquals(List.of(ticketGrantingTicket.getId()), sessions.map(Ticket::getId).toList());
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

    private static String toRedisKey(final Ticket ticket) {
        return RedisKeyGenerator.REDIS_NAMESPACE_TICKETS + ':' + ticket.getPrefix() + ':' + RedisKeyGenerator.digest(ticket.getId());
    }

    private static Map<String, byte[]> readTicketHash(final CasRedisTemplate<String, RedisTicketDocument> template, final Ticket ticket) {
        val redisKey = toRedisKey(ticket);
        val hash = template.execute((RedisCallback<Map<byte[], byte[]>>) connection ->
            connection.hashCommands().hGetAll(redisKey.getBytes(StandardCharsets.UTF_8)));
        val fields = new HashMap<String, byte[]>();
        Objects.requireNonNull(hash).forEach((name, value) -> fields.put(new String(name, StandardCharsets.UTF_8), value));
        return fields;
    }
}
