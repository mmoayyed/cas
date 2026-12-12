package org.apereo.cas.bucket4j.consumer;

import module java.base;
import org.apereo.cas.bucket4j.producer.InMemoryBucketStore;
import org.apereo.cas.configuration.model.support.bucket4j.Bucket4jBandwidthLimitProperties;
import org.apereo.cas.configuration.model.support.throttle.Bucket4jThrottleProperties;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import static org.awaitility.Awaitility.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link DefaultBucketConsumerTests}.
 *
 * @author Misagh Moayyed
 * @since 6.5.0
 */
@Tag("AuthenticationThrottling")
class DefaultBucketConsumerTests {

    @Test
    void verifyFailureAsync() {
        val props = new Bucket4jThrottleProperties();
        assertFalse(props.isBlocking());
        props.getBandwidth().add(new Bucket4jBandwidthLimitProperties().setCapacity(1).setRefillDuration("PT1S"));
        val producer = new DefaultBucketConsumer(new InMemoryBucketStore(props), props);
        val key = UUID.randomUUID().toString();
        var result = producer.consume(key);
        assertTrue(result.isConsumed());
        result = producer.consume(key);
        assertFalse(result.isConsumed());
        assertTrue(result.getHeaders().containsKey(BucketConsumer.HEADER_NAME_X_RATE_LIMIT_RETRY_AFTER_SECONDS));
    }

    /**
     * A caller that blocks on its own empty bucket must not hold up the callers of other keys. The first caller
     * drains its bucket and parks on the second consumption until the refill; only once it is seen parked does
     * another key consume, which must be answered at once rather than after the parked caller's wait.
     *
     * @throws Exception in case the tasks cannot be started or joined
     */
    @Test
    void verifyBlockingParksOnlyItsOwnKey() throws Exception {
        val props = new Bucket4jThrottleProperties();
        props.setBlocking(true);
        props.getBandwidth().add(new Bucket4jBandwidthLimitProperties().setCapacity(1).setDuration("PT5S"));
        val consumer = new DefaultBucketConsumer(new InMemoryBucketStore(props), props);
        val drained = UUID.randomUUID().toString();
        assertTrue(consumer.consume(drained).isConsumed());
        val parked = new AtomicReference<Thread>();
        try (val executor = Executors.newVirtualThreadPerTaskExecutor()) {
            val waiting = executor.submit(() -> {
                parked.set(Thread.currentThread());
                return consumer.consume(drained);
            });
            await().atMost(Duration.ofSeconds(10)).until(() -> parked.get() != null
                && parked.get().getState() == Thread.State.TIMED_WAITING);
            val other = assertTimeout(Duration.ofSeconds(1), () -> consumer.consume(UUID.randomUUID().toString()));
            assertNotNull(other);
            assertTrue(other.isConsumed());
            assertTrue(waiting.get(10, TimeUnit.SECONDS).isConsumed());
        }
    }
}
