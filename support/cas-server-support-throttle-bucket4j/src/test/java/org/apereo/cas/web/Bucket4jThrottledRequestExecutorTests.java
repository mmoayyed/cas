package org.apereo.cas.web;

import module java.base;
import org.apereo.cas.bucket4j.consumer.BucketConsumer;
import org.apereo.cas.config.CasBucket4jThrottlingAutoConfiguration;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.throttle.ThrottledRequestExecutor;
import org.apereo.cas.util.spring.boot.SpringBootTestAutoConfigurations;
import lombok.val;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link Bucket4jThrottledRequestExecutorTests}.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@Tag("AuthenticationThrottling")
class Bucket4jThrottledRequestExecutorTests {

    @TestPropertySource(properties = {
        "cas.authn.throttle.bucket4j.bandwidth[0].capacity=2",
        "cas.authn.throttle.bucket4j.blocking=true"
    })
    @Nested
    class BlockingTests extends BaseBucket4jThrottledRequestTests {
    }

    @TestPropertySource(properties = {
        "cas.authn.throttle.bucket4j.bandwidth[0].capacity=2",
        "cas.authn.throttle.bucket4j.blocking=false"
    })
    @Nested
    class NonBlockingTests extends BaseBucket4jThrottledRequestTests {
        /**
         * A request that finds its bucket empty is throttled at once and told how many seconds to wait, at least one.
         */
        @Test
        void verifyEmptyBucketTellsRetryAfter() {
            val request = new MockHttpServletRequest();
            request.setRemoteAddr("223.456.789.102");
            ClientInfoHolder.setClientInfo(ClientInfo.from(request));
            assertFalse(throttledRequestExecutor.throttle(request, new MockHttpServletResponse()));
            assertFalse(throttledRequestExecutor.throttle(request, new MockHttpServletResponse()));
            val response = new MockHttpServletResponse();
            assertTrue(throttledRequestExecutor.throttle(request, response));
            assertTrue(Long.parseLong(Objects.requireNonNull(response.getHeader(HttpHeaders.RETRY_AFTER))) >= 1);
            assertNotNull(response.getHeader(BucketConsumer.HEADER_NAME_X_RATE_LIMIT_RETRY_AFTER_SECONDS));
        }
    }

    /**
     * Without a bandwidth there is nothing to limit: capacity throttling is off rather than failing every request.
     */
    @Nested
    @SpringBootTestAutoConfigurations
    @SpringBootTest(classes = CasBucket4jThrottlingAutoConfiguration.class)
    @ExtendWith(CasTestExtension.class)
    class NoBandwidthTests {
        @Autowired
        @Qualifier(ThrottledRequestExecutor.DEFAULT_BEAN_NAME)
        private ThrottledRequestExecutor throttledRequestExecutor;

        @Test
        void verifyCapacityThrottlingIsOff() {
            val request = new MockHttpServletRequest();
            request.setRemoteAddr("223.456.789.101");
            val previous = ClientInfoHolder.getClientInfo();
            try {
                ClientInfoHolder.setClientInfo(ClientInfo.from(request));
                assertFalse(throttledRequestExecutor.throttle(request, new MockHttpServletResponse()));
            } finally {
                ClientInfoHolder.setClientInfo(previous);
            }
        }
    }
}
