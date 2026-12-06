package org.apereo.cas.ticket.registry;

import module java.base;
import org.apereo.cas.config.CasRedisCoreAutoConfiguration;
import org.apereo.cas.config.CasRedisTicketRegistryAutoConfiguration;
import org.apereo.cas.redis.core.CasRedisTemplate;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.ticket.TicketGrantingTicket;
import org.apereo.cas.ticket.registry.key.RedisKeyGenerator;
import org.apereo.cas.util.TicketGrantingTicketIdGenerator;
import org.apereo.cas.util.junit.EnabledIfListeningOnPort;
import org.apereo.cas.util.lock.LockRepository;
import lombok.val;
import org.apache.commons.lang3.BooleanUtils;
import org.apache.commons.lang3.StringUtils;
import org.jooq.lambda.Unchecked;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for the lock repository of the Redis ticket registry.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@SpringBootTest(
    classes = {
        CasRedisCoreAutoConfiguration.class,
        CasRedisTicketRegistryAutoConfiguration.class,
        BaseTicketRegistryTests.SharedTestConfiguration.class
    }, properties = {
    "cas.ticket.registry.core.enable-locking=true",
    "cas.ticket.registry.redis.host=localhost",
    "cas.ticket.registry.redis.port=6379",
    "cas.ticket.registry.redis.database=13",
    "cas.ticket.registry.redis.enable-redis-search=false",
    "cas.ticket.registry.redis.crypto.enabled=true",
    "cas.ticket.registry.redis.crypto.encryption.key=BXRiSBWJcRksTizjdaCoLw",
    "cas.ticket.registry.redis.crypto.signing.key=cAPyoHMrOMWrwydOXzBA-ufZQM-TilnLjbRgMQWlUlwFmy07bOtAgCIdNBma3c5P4ae_JV6n1OpOAYqSh2NkmQ"
})
@ExtendWith(CasTestExtension.class)
@EnabledIfListeningOnPort(port = 6379)
@Tag("Redis")
class RedisTicketRegistryLockRepositoryTests {
    private static final String LOCK_REGISTRY_KEY = "cas-RedisLockRegistry";

    @Autowired
    @Qualifier(LockRepository.BEAN_NAME)
    private LockRepository lockRepository;

    @Autowired
    @Qualifier("ticketRedisTemplate")
    private CasRedisTemplate<String, RedisTicketDocument> ticketRedisTemplate;

    @Test
    void verifyLockKeepsNoTicketIdInRedis() {
        val ticketId = newTicketId();
        val clearLockKey = LOCK_REGISTRY_KEY + ':' + ticketId;
        val digestedLockKey = LOCK_REGISTRY_KEY + ':' + RedisKeyGenerator.digest(ticketId);
        val result = lockRepository.execute(ticketId, () -> {
            assertFalse(BooleanUtils.isTrue(ticketRedisTemplate.hasKey(clearLockKey)));
            assertTrue(BooleanUtils.isTrue(ticketRedisTemplate.hasKey(digestedLockKey)));
            return Boolean.TRUE;
        });
        assertTrue(result.orElseThrow());
        assertFalse(BooleanUtils.isTrue(ticketRedisTemplate.hasKey(digestedLockKey)));
    }

    @Test
    void verifyLockOnTicketIsExclusive() throws Exception {
        val ticketId = newTicketId();
        val otherTicketId = newTicketId();
        try (val executor = Executors.newSingleThreadExecutor()) {
            val result = lockRepository.execute(ticketId, Unchecked.supplier(() -> {
                val sameTicket = executor.submit(() -> lockRepository.execute(ticketId, () -> Boolean.TRUE)).get();
                val otherTicket = executor.submit(() -> lockRepository.execute(otherTicketId, () -> Boolean.TRUE)).get();
                assertTrue(sameTicket.isEmpty());
                assertTrue(otherTicket.orElseThrow());
                return Boolean.TRUE;
            }));
            assertTrue(result.orElseThrow());
        }
    }

    private static String newTicketId() {
        return new TicketGrantingTicketIdGenerator(10, StringUtils.EMPTY).getNewTicketId(TicketGrantingTicket.PREFIX);
    }
}
