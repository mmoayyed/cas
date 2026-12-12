package org.apereo.cas.bucket4j.producer;

import module java.base;
import org.apereo.cas.bucket4j.consumer.BucketConsumer;
import org.apereo.cas.bucket4j.consumer.DefaultBucketConsumer;
import org.apereo.cas.configuration.model.support.bucket4j.Bucket4jBandwidthLimitProperties;
import org.apereo.cas.configuration.model.support.throttle.Bucket4jThrottleProperties;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import static org.awaitility.Awaitility.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link BucketProducerTests}.
 *
 * @author Misagh Moayyed
 * @since 6.5.0
 */
@Tag("AuthenticationThrottling")
class BucketProducerTests {

    @Test
    void verifyOperation() {
        val limit1 = new Bucket4jBandwidthLimitProperties()
            .setDuration("PT15S")
            .setInitialTokens(100)
            .setRefillStrategy(Bucket4jBandwidthLimitProperties.BandwidthRefillStrategies.GREEDY);
        val limit2 = new Bucket4jBandwidthLimitProperties()
            .setRefillDuration("PT10S")
            .setRefillCount(50)
            .setRefillStrategy(Bucket4jBandwidthLimitProperties.BandwidthRefillStrategies.INTERVALLY);
        val props = new Bucket4jThrottleProperties().setBandwidth(List.of(limit1, limit2));
        val producer = new DefaultBucketConsumer(new InMemoryBucketStore(props), props);
        assertTrue(producer.consume(UUID.randomUUID().toString()).isConsumed());
    }

    @Test
    void verifyNoBucket() {
        val limit1 = new Bucket4jBandwidthLimitProperties()
            .setDuration("PT15S")
            .setInitialTokens(100)
            .setRefillStrategy(Bucket4jBandwidthLimitProperties.BandwidthRefillStrategies.GREEDY);
        val props = new Bucket4jThrottleProperties().setBandwidth(List.of(limit1));
        val store = mock(BucketStore.class);
        when(store.obtainBucket(anyString())).thenReturn(null);
        val producer = new DefaultBucketConsumer(store, props);
        assertFalse(producer.consume(UUID.randomUUID().toString()).isConsumed());
    }

    /**
     * A bucket kept for requests that wait for capacity outlives the longest wait, since it may owe tokens until then.
     */
    @Test
    void verifyBlockingBucketsOutliveWaits() {
        val limit = new Bucket4jBandwidthLimitProperties().setCapacity(1).setDuration("PT1S");
        val props = new Bucket4jThrottleProperties().setBandwidth(List.of(limit));
        assertEquals(Duration.ofSeconds(1), expiration(new InMemoryBucketStore(props)));
        props.setBlocking(true);
        assertEquals(Duration.ofSeconds(1).plusNanos(BucketConsumer.MAX_WAIT_NANOS), expiration(new InMemoryBucketStore(props)));
    }

    /**
     * A bucket left alone until it would be full again is dropped, and the key then gets a new one.
     */
    @Test
    void verifyIdleBucketsExpire() {
        val limit = new Bucket4jBandwidthLimitProperties().setCapacity(1).setDuration("PT1S");
        val props = new Bucket4jThrottleProperties().setBandwidth(List.of(limit));
        val store = new InMemoryBucketStore(props);
        val key = UUID.randomUUID().toString();
        val bucket = store.obtainBucket(key);
        assertSame(bucket, store.obtainBucket(key));
        await().atMost(Duration.ofSeconds(10)).until(() -> store.getBuckets().policy().getIfPresentQuietly(key) == null);
        assertNotSame(bucket, store.obtainBucket(key));
    }

    private static Duration expiration(final InMemoryBucketStore store) {
        return store.getBuckets().policy().expireAfterAccess().orElseThrow().getExpiresAfter();
    }
}
