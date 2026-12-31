package org.apereo.cas.util;

import module java.base;
import org.apereo.cas.util.http.HttpExecutionRequest;
import org.apereo.cas.util.http.HttpUtils;
import org.apereo.cas.util.http.SimpleHttpClientFactoryBean;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.ssl.DefaultHostnameVerifier;
import org.apache.hc.client5.http.ssl.NoopHostnameVerifier;
import org.apache.hc.core5.http.HttpEntityContainer;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.apache.logging.log4j.core.layout.PatternLayout;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link HttpUtilsTests}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@Tag("Utility")
class HttpUtilsTests {
    /**
     * These two tests assert that an unreachable endpoint produces an error response, so they need
     * ports that nothing is listening on. They cannot be any port in 4000-9999: that is the range
     * {@code MockWebServer} draws from, this category runs its tests in parallel, and a sibling
     * test's mock server landing on the chosen port turns "connection refused" into a real reply
     * and the assertion inverts. Ports 8080 and 8081, which these tests used to hardcode, are also
     * the two most likely things to be running on a developer's own machine.
     */
    private static final int UNREACHABLE_PROXY_PORT = 61080;

    private static final int UNREACHABLE_TARGET_PORT = 61081;

    /**
     * The request goes out with the method that was asked for, in any case, and with its body when the method carries one.
     */
    @ParameterizedTest
    @CsvSource({
        "PUT, PUT, 6", "put, PUT, 6", "POST, POST, 6", "post, POST, 6", "PATCH, PATCH, 6",
        "GET, GET,", "get, GET,", "'', GET,", "DELETE, DELETE,", "HEAD, HEAD,", "OPTIONS, OPTIONS,"
    })
    void verifyRequestMethod(final String method, final String expectedMethod, final String expectedLength) {
        val requestLines = new CopyOnWriteArrayList<String>();
        val headers = new ConcurrentHashMap<String, String>();
        try (val webServer = new MockWebServer(HttpStatus.OK)) {
            webServer.requestLineConsumer(requestLines::add);
            webServer.headersConsumer(headers::putAll);
            webServer.start();
            val execution = HttpExecutionRequest.builder()
                .method(HttpMethod.valueOf(method))
                .entity("entity")
                .url("http://localhost:%s/endpoint".formatted(webServer.getPort()))
                .build()
                .withoutRetry();
            assertEquals(HttpStatus.OK.value(), HttpUtils.execute(execution).getCode());
        }
        assertEquals(List.of(expectedMethod + " /endpoint HTTP/1.1"), requestLines);
        assertEquals(expectedLength, headers.get("Content-Length"));
    }

    @Test
    void verifyPerRequestResponseSizeLimit() throws Exception {
        val body = "1234567890123456";
        try (val webServer = new MockWebServer(HttpStatus.OK, body)) {
            webServer.start();
            val execution = HttpExecutionRequest.builder()
                .method(HttpMethod.GET)
                .url("http://localhost:%s".formatted(webServer.getPort()))
                .maximumResponseSize(body.length() - 1)
                .build().withoutRetry();
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE.value(), HttpUtils.execute(execution).getCode());
            val response = HttpUtils.execute(execution.withMaximumResponseSize(body.length()));
            assertEquals(HttpStatus.OK.value(), response.getCode());
            assertEquals(body, EntityUtils.toString(((HttpEntityContainer) response).getEntity()));
            assertEquals(HttpStatus.OK.value(), HttpUtils.execute(execution.withMaximumResponseSize(0)).getCode());
            assertEquals(3, webServer.getRequestCount());
        }
    }

    @Test
    void verifyDecompressedResponseSizeLimit() throws Exception {
        val body = "metadata".repeat(128);
        val output = new ByteArrayOutputStream();
        try (val gzip = new GZIPOutputStream(output)) {
            gzip.write(body.getBytes(StandardCharsets.UTF_8));
        }
        assertTrue(output.size() < 64);
        try (val webServer = new MockWebServer(new ByteArrayResource(output.toByteArray()))) {
            webServer.headers(Map.of("Content-Encoding", "gzip"));
            webServer.start();
            val execution = HttpExecutionRequest.builder()
                .method(HttpMethod.GET)
                .url("http://localhost:%s".formatted(webServer.getPort()))
                .maximumResponseSize(64)
                .build().withoutRetry();
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE.value(), HttpUtils.execute(execution).getCode());
            val response = HttpUtils.execute(execution.withMaximumResponseSize(body.length()));
            assertEquals(HttpStatus.OK.value(), response.getCode());
            assertEquals(body, EntityUtils.toString(((HttpEntityContainer) response).getEntity()));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void verifyOversizedResponseIsNotDrained(final boolean chunked) throws Exception {
        try (val executor = Executors.newVirtualThreadPerTaskExecutor();
             val server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            val disconnected = executor.submit(() -> {
                try (val socket = server.accept()) {
                    socket.setSoTimeout(5000);
                    val input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                    var line = StringUtils.EMPTY;
                    do {
                        line = input.readLine();
                    } while (StringUtils.isNotEmpty(line));
                    
                    val response = chunked
                        ? "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n11\r\n12345678901234567\r\n"
                        : "HTTP/1.1 200 OK\r\nContent-Length: 1000000\r\n\r\n";
                    socket.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
                    socket.getOutputStream().flush();
                    return input.read();
                }
            });
            val execution = HttpExecutionRequest.builder()
                .method(HttpMethod.GET)
                .url(new URI("http", null, server.getInetAddress().getHostAddress(), server.getLocalPort(),
                    null, null, null).toASCIIString())
                .maximumResponseSize(16)
                .build().withoutRetry();
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE.value(), HttpUtils.execute(execution).getCode());
            assertEquals(-1, disconnected.get(10, TimeUnit.SECONDS));
        }
    }


    @Test
    void verifyClientReuseAcrossRequests() throws Throwable {
        try (val webServer = new MockWebServer(HttpStatus.OK)) {
            webServer.start();
            val url = "http://localhost:%s".formatted(webServer.getPort());

            for (var i = 0; i < 25; i++) {
                val exec = HttpExecutionRequest.builder()
                    .method(HttpMethod.GET)
                    .url(url)
                    .build();
                val response = HttpUtils.execute(exec);
                assertNotNull(response);
                assertEquals(HttpStatus.OK.value(), response.getCode());
            }

            val failures = new ConcurrentLinkedQueue<String>();
            val futures = new ArrayList<Future<?>>();
            try (val executor = Executors.newVirtualThreadPerTaskExecutor()) {
                for (var i = 0; i < 20; i++) {
                    futures.add(executor.submit(() -> {
                        val exec = HttpExecutionRequest.builder()
                            .method(HttpMethod.GET)
                            .url(url)
                            .build();
                        val response = HttpUtils.execute(exec);
                        if (response == null || response.getCode() != HttpStatus.OK.value()) {
                            failures.add("Unexpected response " + response);
                        }
                        return null;
                    }));
                }
                for (val future : futures) {
                    future.get();
                }
            }
            assertTrue(failures.isEmpty(), () -> String.join("; ", failures));
        }
    }

    @Test
    void verifyRetryOnErrors() {
        try (val webServer = new MockWebServer(HttpStatus.BAD_REQUEST)) {
            webServer.start();
            val exec = HttpExecutionRequest.builder()
                .basicAuthPassword("password")
                .basicAuthUsername("user")
                .method(HttpMethod.GET)
                .entity("entity")
                .url("http://localhost:%s".formatted(webServer.getPort()))
                .build();
            assertNotNull(HttpUtils.execute(exec));
        }
    }

    @Test
    void verifyResponseTimeout() throws Exception {
        try (val server = new ServerSocket(0)) {
            val exec = HttpExecutionRequest.builder()
                .method(HttpMethod.GET)
                .url("http://localhost:%s".formatted(server.getLocalPort()))
                .maximumRetryAttempts(0)
                .responseTimeout(Duration.ofMillis(500))
                .build();
            val started = System.nanoTime();
            val response = HttpUtils.execute(exec);
            val elapsed = Duration.ofNanos(System.nanoTime() - started);
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE.value(), response.getCode());
            assertTrue(elapsed.compareTo(Duration.ofSeconds(4)) < 0, () -> "Request took " + elapsed);
        }
    }

    @Test
    void verifyExecWithExistingClient() {
        try (val webServer = new MockWebServer(HttpStatus.OK)) {
            webServer.start();
            val exec = HttpExecutionRequest.builder()
                .basicAuthPassword("password")
                .basicAuthUsername("user")
                .method(HttpMethod.GET)
                .entity("entity")
                .url("http://localhost:%s".formatted(webServer.getPort()))
                .httpClient(new SimpleHttpClientFactoryBean().getObject())
                .build()
                .withoutRetry();
            assertNotNull(HttpUtils.execute(exec));
        }
    }

    @Test
    void verifyExecWithPinnedAddress() throws Exception {
        try (val webServer = new MockWebServer(HttpStatus.OK)) {
            webServer.start();
            val exec = HttpExecutionRequest.builder()
                .method(HttpMethod.GET)
                .url("http://sector.example.org:%s".formatted(webServer.getPort()))
                .resolvedAddresses(Map.of("sector.example.org", new InetAddress[]{InetAddress.getLoopbackAddress()}))
                .build()
                .withoutRetry();
            val response = HttpUtils.execute(exec);
            assertEquals(HttpStatus.OK.value(), response.getCode());
            assertEquals(1, webServer.getRequestCount());
        }
    }

    /**
     * A request pinned to resolved addresses connects over TLS to the pinned address and still verifies the server
     * certificate for the host of its URL, as client key sets fetched over {@code https} are. The URL names a host that
     * does not resolve ({@code .invalid}), so only the pinned loopback address can reach the server: with host name
     * verification off it is answered, and with the default verifier the same certificate, issued to {@code localhost},
     * is refused for that host after the handshake reached the server. The test certificate has expired, so the trust
     * manager accepts exactly that certificate instead of validating a certification path; each client gets its own SSL
     * context, so no TLS session is resumed between them, and the default proxy selector is replaced with a direct one,
     * since a pinned request refuses any proxy the build environment may configure.
     */
    @Test
    void verifyPinnedAddressOverTls() throws Exception {
        val keystore = KeyStore.getInstance("JKS");
        try (val input = new ClassPathResource("localhost.keystore").getInputStream()) {
            keystore.load(input, "changeit".toCharArray());
        }
        val certificate = (X509Certificate) keystore.getCertificate("cas");
        val body = "{\"keys\":[]}";
        val direct = ProxySelector.of(null);
        try (val webServer = new MockWebServer(true, body);
             val selectors = mockStatic(ProxySelector.class)) {
            selectors.when(ProxySelector::getDefault).thenReturn(direct);
            webServer.start();
            val host = "jwks.example.invalid";
            val execution = HttpExecutionRequest.builder()
                .method(HttpMethod.GET)
                .url("https://%s:%s/jwks".formatted(host, webServer.getPort()))
                .resolvedAddresses(Map.of(host, new InetAddress[]{InetAddress.getLoopbackAddress()}))
                .redirectsEnabled(false)
                .build()
                .withoutRetry();

            val trusting = new ServerCertificateTrustManager(certificate);
            val withoutHostNameVerification = newHttpClientFactory(trusting, NoopHostnameVerifier.INSTANCE);
            try {
                val response = HttpUtils.execute(execution.withHttpClient(withoutHostNameVerification.getObject()));
                assertEquals(HttpStatus.OK.value(), response.getCode());
                assertEquals(body, EntityUtils.toString(((HttpEntityContainer) response).getEntity()));
            } finally {
                withoutHostNameVerification.destroy();
            }
            assertEquals(1, webServer.getRequestCount());
            assertTrue(trusting.getHandshakes().get() > 0);

            val verifying = new ServerCertificateTrustManager(certificate);
            val withHostNameVerification = newHttpClientFactory(verifying, new DefaultHostnameVerifier());
            try {
                val response = HttpUtils.execute(execution.withHttpClient(withHostNameVerification.getObject()));
                assertTrue(HttpStatus.valueOf(response.getCode()).isError());
            } finally {
                withHostNameVerification.destroy();
            }
            assertTrue(verifying.getHandshakes().get() > 0);
        }
    }

    private static SimpleHttpClientFactoryBean newHttpClientFactory(final TrustManager trustManager,
                                                                    final HostnameVerifier hostnameVerifier)
            throws Exception {
        val sslContext = SSLContext.getInstance("TLS");
        sslContext.init(null, new TrustManager[]{trustManager}, null);
        val factory = new SimpleHttpClientFactoryBean();
        factory.setSslContext(sslContext);
        factory.setHostnameVerifier(hostnameVerifier);
        return factory;
    }

    @Test
    void verifyPinnedRequestRefusesProxyRoute() throws Exception {
        try (val server = new MockWebServer(HttpStatus.OK)) {
            server.start();
            val proxyUrl = "http://localhost:%s".formatted(server.getPort());
            val execution = HttpExecutionRequest.builder()
                .method(HttpMethod.GET)
                .url(proxyUrl + "/jwks")
                .resolvedAddresses(Map.of("localhost", new InetAddress[]{InetAddress.getLoopbackAddress()}))
                .build().withoutRetry();
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE.value(), HttpUtils.execute(execution.withProxyUrl(proxyUrl)).getCode());
            val selector = ProxySelector.of(new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getPort()));
            try (val selectors = mockStatic(ProxySelector.class)) {
                selectors.when(ProxySelector::getDefault).thenReturn(selector);
                assertEquals(HttpStatus.SERVICE_UNAVAILABLE.value(), HttpUtils.execute(execution).getCode());
            }
            assertEquals(0, server.getRequestCount());
        }
    }

    @Test
    void verifyExecWithoutRedirects() {
        try (val targetServer = new MockWebServer(HttpStatus.OK);
             val redirectServer = new MockWebServer(HttpStatus.FOUND)) {
            targetServer.start();
            redirectServer.headers(Map.of("Location", "http://localhost:%s".formatted(targetServer.getPort())));
            redirectServer.start();

            val exec = HttpExecutionRequest.builder()
                .method(HttpMethod.GET)
                .url("http://localhost:%s".formatted(redirectServer.getPort()))
                .redirectsEnabled(false)
                .build()
                .withoutRetry();
            val response = HttpUtils.execute(exec);
            assertEquals(HttpStatus.FOUND.value(), response.getCode());
            assertEquals(1, redirectServer.getRequestCount());
            assertEquals(0, targetServer.getRequestCount());
        }
    }

    @Test
    void verifyExec() {
        val exec = HttpExecutionRequest.builder()
            .basicAuthPassword("password")
            .basicAuthUsername("user")
            .method(HttpMethod.GET)
            .entity("entity")
            .url("http://localhost:%s".formatted(UNREACHABLE_TARGET_PORT))
            .proxyUrl("http://localhost:%s".formatted(UNREACHABLE_PROXY_PORT))
            .build()
            .withoutRetry();
        val result = HttpUtils.execute(exec);
        assertNotNull(result);
        assertTrue(HttpStatus.resolve(result.getCode()).isError());
    }

    @Test
    void verifyBearerToken() {
        val exec = HttpExecutionRequest.builder()
            .bearerToken(UUID.randomUUID().toString())
            .method(HttpMethod.GET)
            .entity("entity")
            .url("http://localhost:%s".formatted(UNREACHABLE_TARGET_PORT))
            .proxyUrl("http://localhost:%s".formatted(UNREACHABLE_PROXY_PORT))
            .build()
            .withoutRetry();

        val result = HttpUtils.execute(exec);
        assertNotNull(result);
        assertTrue(HttpStatus.resolve(result.getCode()).isError());
    }

    @Test
    void verifyClose() {
        assertDoesNotThrow(() -> {
            HttpUtils.close(null);
            val response = mock(CloseableHttpResponse.class);
            doThrow(new RuntimeException()).when(response).close();
            HttpUtils.close(response);
        });
    }

    /**
     * A request to a server whose certificate is not trusted is answered with the URL of the server, without its query.
     * What {@link HttpUtils} logs is captured and shown when the test fails, since the build does not print the output
     * of passing or failing tests; the error logged is the request's own, not the message of the retry template.
     * The request is sent several times: the mock server must keep answering after a client refused its handshake.
     */
    @Test
    void verifyBadSSLLogging() throws Exception {
        val context = LoggerContext.getContext(false);
        val configuration = context.getConfiguration();
        val appender = new InMemoryLogAppender("HttpUtilsTestsAppender");
        appender.start();
        val loggerConfig = new LoggerConfig(HttpUtils.class.getName(), Level.ERROR, true);
        loggerConfig.addAppender(appender, Level.ERROR, null);
        configuration.addLogger(loggerConfig.getName(), loggerConfig);
        context.updateLoggers();
        try (val server = new MockWebServer(true)) {
            server.start();
            val endpoint = "https://localhost:%s/endpoint".formatted(server.getPort());
            val exec = HttpExecutionRequest.builder()
                .method(HttpMethod.GET)
                .url(endpoint + "?secret=sensitiveinfo")
                .build()
                .withoutRetry();
            for (var attempt = 0; attempt < 5; attempt++) {
                val response = HttpUtils.execute(exec);
                assertNotNull(response);
                Supplier<String> outcome = () -> response.getCode() + " " + response.getReasonPhrase() + ", logged: " + appender.getMessages();
                assertTrue(HttpStatus.valueOf(response.getCode()).is5xxServerError(), outcome);
                assertTrue(response.getReasonPhrase().contains(endpoint), outcome);
                assertFalse(response.getReasonPhrase().contains("sensitiveinfo"));
                assertTrue(appender.getMessages().stream().noneMatch(message -> message.contains("Retry policy")), outcome);
            }
        } finally {
            configuration.removeLogger(loggerConfig.getName());
            appender.stop();
            context.updateLoggers();
        }
    }

    private static final class InMemoryLogAppender extends AbstractAppender {
        private final List<String> messages = new CopyOnWriteArrayList<>();

        private InMemoryLogAppender(final String name) {
            super(name, null, PatternLayout.createDefaultLayout(), true, Property.EMPTY_ARRAY);
        }

        @Override
        public void append(final LogEvent event) {
            messages.add(event.getMessage().getFormattedMessage());
        }

        List<String> getMessages() {
            return List.copyOf(messages);
        }
    }

    @RequiredArgsConstructor
    @Getter
    private static final class ServerCertificateTrustManager implements X509TrustManager {
        private final AtomicInteger handshakes = new AtomicInteger();

        private final X509Certificate certificate;

        @Override
        public void checkClientTrusted(final X509Certificate[] chain, final String authType) throws CertificateException {
            throw new CertificateException("Client certificates are not expected");
        }

        @Override
        public void checkServerTrusted(final X509Certificate[] chain, final String authType) throws CertificateException {
            handshakes.incrementAndGet();
            if (chain.length == 0 || !certificate.equals(chain[0])) {
                throw new CertificateException("The server did not present the expected certificate");
            }
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[]{certificate};
        }
    }
}
