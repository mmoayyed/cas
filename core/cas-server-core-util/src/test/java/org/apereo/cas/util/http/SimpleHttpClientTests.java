package org.apereo.cas.util.http;

import module java.base;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.MockWebServer;
import org.apereo.cas.util.junit.EnabledIfListeningOnPort;
import org.apereo.cas.web.HttpMessage;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.hc.client5.http.ssl.NoopHostnameVerifier;
import org.apache.hc.client5.http.ssl.SSLConnectionSocketFactory;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatus;
import java.security.cert.X509Certificate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Test cases for {@link SimpleHttpClient}.
 *
 * @author Scott Battaglia
 * @since 3.1
 */
@Tag("Web")
class SimpleHttpClientTests {
    private static SimpleHttpClient getHttpClient() {
        return new SimpleHttpClientFactoryBean().getObject();
    }

    private static SSLConnectionSocketFactory getFriendlyToAllSSLSocketFactory() throws Exception {
        val trm = new X509TrustManager() {
            @Override
            public void checkClientTrusted(final X509Certificate[] certs, final String authType) {
            }

            @Override
            public void checkServerTrusted(final X509Certificate[] certs, final String authType) {
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return null;
            }
        };
        val sc = SSLContext.getInstance("SSL");
        sc.init(null, new TrustManager[]{trm}, null);
        return new SSLConnectionSocketFactory(sc, new NoopHostnameVerifier());
    }

    @Nested
    class DefaultTests {
        @Test
        void verifyMessageRejected() {
            val msg = mock(HttpMessage.class);
            when(msg.getUrl()).thenThrow(RejectedExecutionException.class);
            val result = getHttpClient().sendMessageToEndPoint(msg);
            assertFalse(result);
        }

        @Test
        void verifyMessageFail() {
            val msg = mock(HttpMessage.class);
            when(msg.getUrl()).thenThrow(RuntimeException.class);
            val result = getHttpClient().sendMessageToEndPoint(msg);
            assertFalse(result);
        }

        @Test
        void verifyMessageSent() throws Throwable {
            try (val webServer = new MockWebServer(
                new ByteArrayResource(StringUtils.EMPTY.getBytes(StandardCharsets.UTF_8), "Output"), HttpStatus.OK)) {
                webServer.start();
                val result = getHttpClient().sendMessageToEndPoint(
                    new URI("http://localhost:%s".formatted(webServer.getPort())).toURL());
                assertNotNull(result);
            }
        }

        @Test
        void verifyMessageRefused() throws Throwable {
            try (val webServer = new MockWebServer(
                new ByteArrayResource(StringUtils.EMPTY.getBytes(StandardCharsets.UTF_8), "Output"), HttpStatus.INTERNAL_SERVER_ERROR)) {
                webServer.start();
                val result = getHttpClient().sendMessageToEndPoint(
                    new URI("http://localhost:%s".formatted(webServer.getPort())).toURL());
                assertNull(result);
            }
        }

        @Test
        void verifyMessageNotSent() throws Throwable {
            val result = getHttpClient().sendMessageToEndPoint(new URI("http://localhost:1234").toURL());
            assertNull(result);
        }

        @Test
        void verifyBadUrl() {
            assertFalse(getHttpClient().isValidEndPoint("https://www.whateverabc1234.org"));
        }

        /**
         * Verify the default client rejects a local server whose self-signed certificate
         * is not trusted and does not match the requested host.
         */
        @Test
        void verifyInvalidHttpsUrl() {
            val client = getHttpClient();
            try (val webServer = new MockWebServer(true)) {
                webServer.start();
                assertFalse(client.isValidEndPoint("https://127.0.0.1:%s".formatted(webServer.getPort())));
            }
            assertFalse(client.isValidEndPoint("xyz"));
        }

        /**
         * Verify a client that trusts all certificates and skips host name verification accepts
         * a local server whose self-signed certificate is issued for {@code localhost} and is
         * reached by its address, rather than a public test site whose outages fail the test.
         *
         * @throws Throwable the throwable
         */
        @Test
        void verifyBypassedInvalidHttpsUrl() throws Throwable {
            val clientFactory = new SimpleHttpClientFactoryBean();
            clientFactory.setSslSocketFactory(getFriendlyToAllSSLSocketFactory());
            clientFactory.setHostnameVerifier(new NoopHostnameVerifier());
            clientFactory.setAcceptableCodes(CollectionUtils.wrapList(200, 403));
            val client = clientFactory.getObject();
            assertNotNull(client);
            try (val webServer = new MockWebServer(true)) {
                webServer.start();
                assertTrue(client.isValidEndPoint("https://127.0.0.1:%s".formatted(webServer.getPort())));
            }
        }

        @Test
        void verifyOkayUrl() {
            assertTrue(getHttpClient().isValidEndPoint("https://www.google.com"));
        }

        @Test
        void verifyValidRejected() throws Throwable {
            try (val webServer = new MockWebServer(
                new ByteArrayResource(StringUtils.EMPTY.getBytes(StandardCharsets.UTF_8), "Output"), HttpStatus.INTERNAL_SERVER_ERROR)) {
                webServer.start();
                val result = getHttpClient().isValidEndPoint(
                    new URI("http://localhost:%s".formatted(webServer.getPort())).toURL());
                assertFalse(result);
            }
        }

    }

    @Nested
    @EnabledIfListeningOnPort(port = 9859)
    class HttpBinTests {
        @Test
        void verifyMessage() throws Throwable {
            val clientFactory = new SimpleHttpClientFactoryBean();
            clientFactory.setSslSocketFactory(getFriendlyToAllSSLSocketFactory());
            clientFactory.setHostnameVerifier(new NoopHostnameVerifier());
            clientFactory.setAcceptableCodes(CollectionUtils.wrapList(200, 403));
            val client = clientFactory.getObject();
            val msg = new HttpMessage(new URI("https://localhost:9859/post").toURL(), "{'name' : 'value'}", false);
            val result = client.sendMessageToEndPoint(msg);
            assertTrue(result);
        }
    }
}
