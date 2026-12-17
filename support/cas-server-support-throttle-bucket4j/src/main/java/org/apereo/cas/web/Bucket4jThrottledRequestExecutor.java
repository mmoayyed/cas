package org.apereo.cas.web;

import module java.base;
import org.apereo.cas.bucket4j.consumer.BucketConsumer;
import org.apereo.cas.throttle.ThrottledRequestExecutor;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.springframework.http.HttpHeaders;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link Bucket4jThrottledRequestExecutor}.
 *
 * @author Misagh Moayyed
 * @since 6.0.0
 */
@RequiredArgsConstructor
public class Bucket4jThrottledRequestExecutor implements ThrottledRequestExecutor {
    private final BucketConsumer bucketConsumer;

    /**
     * Take a token from the bucket of the client address. A request that finds the bucket empty is throttled, and the
     * response tells in its {@code Retry-After} header how many seconds to wait for the next token, at least one.
     *
     * @param request  the request
     * @param response the response
     * @return true if the request is throttled
     */
    @Override
    public boolean throttle(final HttpServletRequest request,
                            final HttpServletResponse response) {
        val clientInfo = ClientInfoHolder.getClientInfo();
        if (clientInfo != null) {
            val remoteAddress = clientInfo.getClientIpAddress();
            val result = bucketConsumer.consume(remoteAddress);
            result.getHeaders().forEach(response::addHeader);
            if (!result.isConsumed()) {
                response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(Math.max(1L, result.getRetryAfterSeconds())));
            }
            return !result.isConsumed();
        }
        return false;
    }
}
