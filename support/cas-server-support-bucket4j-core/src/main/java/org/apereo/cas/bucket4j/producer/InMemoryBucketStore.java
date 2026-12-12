package org.apereo.cas.bucket4j.producer;

import module java.base;
import org.apereo.cas.bucket4j.consumer.BucketConsumer;
import org.apereo.cas.configuration.model.support.bucket4j.BaseBucket4jProperties;
import org.apereo.cas.configuration.model.support.bucket4j.Bucket4jBandwidthLimitProperties;
import org.apereo.cas.configuration.support.Beans;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.AbstractBucket;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.Refill;
import io.github.bucket4j.local.LocalBucketBuilder;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.val;

/**
 * This is {@link InMemoryBucketStore}.
 *
 * @author Misagh Moayyed
 * @since 6.6.0
 */
@RequiredArgsConstructor
public class InMemoryBucketStore implements BucketStore {
    private final BaseBucket4jProperties properties;

    @Getter(value = AccessLevel.PACKAGE, lazy = true)
    private final Cache<String, AbstractBucket> buckets = buildBucketCache();

    @Override
    public AbstractBucket obtainBucket(final String key) {
        return getBuckets().get(key, _ -> (AbstractBucket) getBucketLimits().build());
    }

    /**
     * Build the cache of buckets, one per key. A bucket left alone for as long as its slowest bandwidth takes to
     * refill completely is full again, so it is dropped then: the key gets a new bucket, which starts with no more
     * tokens than the dropped one would have had, and buckets of keys that are never seen again do not accumulate.
     * When requests wait for capacity, a bucket can owe tokens to waiting requests for as long as the longest wait,
     * so it is kept for that much longer.
     *
     * @return the cache
     */
    private Cache<String, AbstractBucket> buildBucketCache() {
        val fullRefill = properties.getBandwidth()
            .stream()
            .map(InMemoryBucketStore::getFullRefillDuration)
            .max(Comparator.naturalOrder())
            .filter(duration -> duration.compareTo(Duration.ofSeconds(1)) > 0)
            .orElseGet(() -> Duration.ofSeconds(1));
        val expiration = properties.isBlocking() ? fullRefill.plusNanos(BucketConsumer.MAX_WAIT_NANOS) : fullRefill;
        return Caffeine.newBuilder().expireAfterAccess(expiration).build();
    }

    private static Duration getFullRefillDuration(final Bucket4jBandwidthLimitProperties bandwidth) {
        return switch (bandwidth.getRefillStrategy()) {
            case INTERVALLY -> {
                val refillCount = Math.max(1, bandwidth.getRefillCount());
                val refills = (bandwidth.getCapacity() + refillCount - 1) / refillCount;
                yield Beans.newDuration(bandwidth.getRefillDuration()).multipliedBy(Math.max(1, refills));
            }
            case GREEDY -> Beans.newDuration(bandwidth.getDuration());
        };
    }

    private LocalBucketBuilder getBucketLimits() {
        val builder = Bucket.builder().withNanosecondPrecision();
        properties.getBandwidth()
            .stream()
            .map(bandwidth -> {
                var limit = switch (bandwidth.getRefillStrategy()) {
                    case INTERVALLY -> Bandwidth.classic(bandwidth.getCapacity(), Refill.intervally(bandwidth.getRefillCount(),
                        Beans.newDuration(bandwidth.getRefillDuration())));
                    case GREEDY -> Bandwidth.simple(bandwidth.getCapacity(), Beans.newDuration(bandwidth.getDuration()))
                        .withInitialTokens(bandwidth.getInitialTokens() <= 0 ? bandwidth.getCapacity() : bandwidth.getInitialTokens());
                };
                limit = limit.withInitialTokens(bandwidth.getInitialTokens() <= 0
                    ? bandwidth.getCapacity() : bandwidth.getInitialTokens());
                return limit;
            })
            .forEach(builder::addLimit);
        return builder;
    }
}
