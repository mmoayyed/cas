package org.apereo.cas.throttle;

import module java.base;
import lombok.Getter;
import lombok.val;
import org.apache.hc.core5.http.HttpStatus;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.apache.logging.log4j.core.layout.PatternLayout;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoExtractionOptions;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.awaitility.Awaitility.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link DefaultThrottledRequestResponseHandlerTests}.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@Tag("AuthenticationThrottling")
class DefaultThrottledRequestResponseHandlerTests {

    @Test
    void verifyOperation() {
        val request = new MockHttpServletRequest();
        request.addParameter("username", "casuser");
        val handler = new DefaultThrottledRequestResponseHandler("username");
        val response = new MockHttpServletResponse();
        assertFalse(handler.handle(request, response));
        assertEquals(HttpStatus.SC_TOO_MANY_REQUESTS, response.getStatus());
        assertTrue(Objects.requireNonNull(response.getErrorMessage()).contains("[casuser]"));
    }

    @Test
    void verifyMessageNamesBasicLoginUsername() {
        val request = new MockHttpServletRequest(HttpMethod.GET.name(), "/cas/login");
        request.setServletPath("/login");
        request.addParameter("username", "admin");
        request.addHeader(HttpHeaders.AUTHORIZATION, "Basic Y2FzdXNlcjpNZWxsb24=");
        val response = new MockHttpServletResponse();
        assertFalse(new DefaultThrottledRequestResponseHandler("username").handle(request, response));
        assertTrue(Objects.requireNonNull(response.getErrorMessage()).contains("[casuser]"));
    }

    /**
     * Every refused request is answered here, so the refusal is logged at debug level only; the throttle logs a warning
     * once per client address and username, which a client that keeps trying cannot repeat.
     */
    @Test
    void verifyRefusalIsLoggedAtDebugLevel() {
        val context = LoggerContext.getContext(false);
        await().atMost(Duration.ofSeconds(30)).until(context::isStarted);
        val configuration = context.getConfiguration();
        val appender = new InMemoryLogAppender("DefaultThrottledRequestResponseHandlerTestsAppender");
        appender.start();
        val loggerConfig = new LoggerConfig(DefaultThrottledRequestResponseHandler.class.getName(), Level.TRACE, false);
        loggerConfig.addAppender(appender, Level.TRACE, null);
        configuration.addLogger(loggerConfig.getName(), loggerConfig);
        context.updateLoggers();
        try {
            val username = "refused-" + UUID.randomUUID();
            val request = new MockHttpServletRequest();
            request.addParameter("username", username);
            assertFalse(new DefaultThrottledRequestResponseHandler("username").handle(request, new MockHttpServletResponse()));
            await().atMost(Duration.ofSeconds(30)).until(() -> appender.getEvents().stream()
                .anyMatch(event -> event.getMessage().getFormattedMessage().contains(username)));
            assertTrue(appender.getEvents().stream()
                .filter(event -> event.getMessage().getFormattedMessage().contains(username))
                .allMatch(event -> Level.DEBUG.equals(event.getLevel())));
        } finally {
            configuration.removeLogger(loggerConfig.getName());
            appender.stop();
            context.updateLoggers();
        }
    }

    /**
     * The message names the client address resolved for the request rather than the proxy's, and a username
     * carrying line breaks stays on one line.
     */
    @Test
    void verifyMessageUsesClientAddressAndOneLine() {
        val previous = ClientInfoHolder.getClientInfo();
        try {
            val request = new MockHttpServletRequest();
            request.setRemoteAddr("10.0.0.1");
            request.addHeader("X-Forwarded-For", "203.0.113.9");
            request.addParameter("username", "casuser\r\n2026-12-12 INFO forged");
            ClientInfoHolder.setClientInfo(ClientInfo.from(request,
                ClientInfoExtractionOptions.builder().alternateLocalAddrHeaderName("X-Forwarded-For").build()));
            val response = new MockHttpServletResponse();
            assertFalse(new DefaultThrottledRequestResponseHandler("username").handle(request, response));
            assertEquals(HttpStatus.SC_TOO_MANY_REQUESTS, response.getStatus());
            val message = response.getErrorMessage();
            assertNotNull(message);
            assertTrue(message.contains("[casuser 2026-12-12 INFO forged]"));
            assertTrue(message.contains("[203.0.113.9]"));
            assertFalse(message.contains("10.0.0.1"));
        } finally {
            ClientInfoHolder.setClientInfo(previous);
        }
    }

    @Getter
    private static final class InMemoryLogAppender extends AbstractAppender {
        private final List<LogEvent> events = new CopyOnWriteArrayList<>();

        private InMemoryLogAppender(final String name) {
            super(name, null, PatternLayout.createDefaultLayout(), true, Property.EMPTY_ARRAY);
        }

        @Override
        public void append(final LogEvent event) {
            events.add(event.toImmutable());
        }
    }
}
