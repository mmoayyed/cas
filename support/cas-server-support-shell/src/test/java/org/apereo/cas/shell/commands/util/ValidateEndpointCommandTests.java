package org.apereo.cas.shell.commands.util;

import module java.base;
import org.apereo.cas.shell.commands.BaseCasShellCommandTests;
import com.sun.net.httpserver.HttpServer;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link ValidateEndpointCommandTests}.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@Tag("SHELL")
class ValidateEndpointCommandTests extends BaseCasShellCommandTests {
    @Test
    void verifyOperation() {
        assertDoesNotThrow(() -> runShellCommand(() -> "validate-endpoint --url=http://http.badssl.com/"));
        assertDoesNotThrow(() -> runShellCommand(() -> "validate-endpoint --url=https://github.com"));
        assertDoesNotThrow(() -> runShellCommand(() -> "validate-endpoint --timeout=1000 --url=https://wrong.host.badssl.com/"));
        assertDoesNotThrow(() -> runShellCommand(() -> "validate-endpoint --url=https://self-signed.badssl.com"));
        assertDoesNotThrow(() -> runShellCommand(() -> "validate-endpoint --proxy=https://httpbin.org:443 --url=https://self-signed.badssl.com"));
    }

    @Test
    void verifyBadProxyIsNeverBypassed() throws Exception {
        val requests = new AtomicInteger();
        val server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            val url = "http://localhost:" + server.getAddress().getPort();
            runShellCommand(() -> "validate-endpoint --proxy=unknown --url=" + url);
            assertEquals(0, requests.get());
            runShellCommand(() -> "validate-endpoint --url=" + url);
            assertEquals(1, requests.get());
        } finally {
            server.stop(0);
        }
    }
}

