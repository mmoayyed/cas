package org.apereo.cas.bucket4j.consumer;

import module java.base;
import lombok.Builder;

/**
 * This is {@link BucketConsumptionResult}.
 *
 * @author Misagh Moayyed
 * @param consumed whether the bucket had a token to take
 * @param tokensRemaining the tokens left in the bucket
 * @param retryAfterSeconds the seconds to wait before trying again
 * @param headers the response headers; none when left out
 * @since 6.5.0
 */
@Builder
public record BucketConsumptionResult(boolean consumed, long tokensRemaining, long retryAfterSeconds,
    Map<String, String> headers) implements Serializable {
    @Serial
    private static final long serialVersionUID = -3289639572775949915L;

    public BucketConsumptionResult {
        headers = Objects.requireNonNullElseGet(headers, LinkedHashMap::new);
    }
}
