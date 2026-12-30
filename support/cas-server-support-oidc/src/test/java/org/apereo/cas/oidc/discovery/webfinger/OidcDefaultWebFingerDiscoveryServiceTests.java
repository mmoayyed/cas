package org.apereo.cas.oidc.discovery.webfinger;

import module java.base;
import org.apereo.cas.oidc.AbstractOidcTests;
import org.apereo.cas.oidc.OidcConstants;
import org.apereo.cas.oidc.discovery.OidcServerDiscoverySettings;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.hc.core5.http.HttpStatus;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.Appender;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import static org.awaitility.Awaitility.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link OidcDefaultWebFingerDiscoveryServiceTests}.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@Tag("OIDC")
class OidcDefaultWebFingerDiscoveryServiceTests extends AbstractOidcTests {

    @Test
    void verifyNotFound() throws Throwable {
        val entity = oidcWebFingerDiscoveryService.handleRequest("resource", OidcConstants.WEBFINGER_REL);
        assertEquals(HttpStatus.SC_NOT_FOUND, entity.getStatusCode().value());
    }

    @Test
    void verifyAccountMismatch() throws Throwable {
        val entity = oidcWebFingerDiscoveryService.handleRequest(
            "okta:acct:joe.stormtrooper@example.com", "whatever");
        assertEquals(HttpStatus.SC_NOT_FOUND, entity.getStatusCode().value());
    }

    @Test
    void verifyAccount() throws Throwable {
        val entity = oidcWebFingerDiscoveryService.handleRequest(
            "okta:acct:joe.stormtrooper@sso.example.org", OidcConstants.WEBFINGER_REL);
        assertEquals(HttpStatus.SC_OK, entity.getStatusCode().value());
    }

    @Test
    void verifyNoAccount() throws Throwable {
        val repository = mock(OidcWebFingerUserInfoRepository.class);
        when(repository.findByEmailAddress(anyString())).thenReturn(Map.of());
        when(repository.findByUsername(anyString())).thenReturn(Map.of());
        val service = new OidcDefaultWebFingerDiscoveryService(repository,
            new OidcServerDiscoverySettings("https://apereo.org/cas"),
            casProperties.getAuthn().getOidc().getWebfinger());
        val entity = service.handleRequest(
            "okta:acct:joe.stormtrooper@sso.example.org", OidcConstants.WEBFINGER_REL);
        assertEquals(HttpStatus.SC_NOT_FOUND, entity.getStatusCode().value());
    }

    @Test
    void verifyMismatchResource() throws Throwable {
        val entity = oidcWebFingerDiscoveryService.handleRequest(
            StringUtils.EMPTY, OidcConstants.WEBFINGER_REL);
        assertEquals(HttpStatus.SC_NOT_FOUND, entity.getStatusCode().value());
    }

    @Test
    void verifyLongResourceIsRefusedQuickly() {
        val resource = "acct:user@" + "a".repeat(30_000) + "#\n";
        val entity = assertTimeoutPreemptively(Duration.ofSeconds(10),
            () -> oidcWebFingerDiscoveryService.handleRequest(resource, OidcConstants.WEBFINGER_REL));
        assertEquals(HttpStatus.SC_NOT_FOUND, entity.getStatusCode().value());
    }

    /**
     * Values from the request are logged on one shortened line. Loggers are asynchronous, so each attempt waits for its
     * messages. The appender is attached to the logging configuration in force for each attempt: test classes running at
     * the same time start and close Spring contexts, which reinitialize Log4j and drop appenders added to the
     * configuration they replace, so an attempt whose appender was dropped is repeated with a fresh resource.
     *
     * @throws Throwable the throwable
     */
    @Test
    void verifyResourceIsLoggedOnOneLine() throws Throwable {
        val messages = new CopyOnWriteArrayList<String>();
        val appenderName = UUID.randomUUID().toString();
        val appender = mock(Appender.class);
        when(appender.getName()).thenReturn(appenderName);
        when(appender.isStarted()).thenReturn(Boolean.TRUE);
        doAnswer(invocation -> messages.add(invocation.getArgument(0, LogEvent.class).getMessage().getFormattedMessage()))
            .when(appender).append(any());

        val context = LoggerContext.getContext(false);
        try {
            await().atMost(Duration.ofMinutes(1)).ignoreExceptions().untilAsserted(() -> {
                val loggerConfig = context.getConfiguration().getLoggerConfig(OidcDefaultWebFingerDiscoveryService.class.getName());
                loggerConfig.removeAppender(appenderName);
                loggerConfig.addAppender(appender, Level.ERROR, null);
                context.updateLoggers();
                val id = UUID.randomUUID().toString();
                for (val resource : List.of(id + "#\nsecond", "https://" + id + "\r\nsecond", id + "#\u2028" + "a".repeat(5_000))) {
                    val entity = oidcWebFingerDiscoveryService.handleRequest(resource, OidcConstants.WEBFINGER_REL);
                    assertEquals(HttpStatus.SC_NOT_FOUND, entity.getStatusCode().value());
                }
                await().atMost(Duration.ofSeconds(5)).until(() -> messages.stream().filter(message -> message.contains(id)).count() >= 5);
                val logged = messages.stream().filter(message -> message.contains(id)).toList();
                assertEquals(5, logged.size(), logged::toString);
                assertTrue(logged.stream().allMatch(message -> message.length() < 1_000 && StringUtils.containsNone(message, "\r\n\u2028")));
            });
        } finally {
            context.getConfiguration().getLoggerConfig(OidcDefaultWebFingerDiscoveryService.class.getName()).removeAppender(appenderName);
            context.updateLoggers();
        }
    }
}
