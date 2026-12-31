package org.apereo.cas;

import module java.base;
import org.apereo.cas.authentication.principal.PrincipalResolver;
import org.apereo.cas.authentication.principal.attribute.PersonAttributeDao;
import org.apereo.cas.persondir.RestfulPersonAttributeDao;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.util.MockWebServer;
import com.sun.net.httpserver.BasicAuthenticator;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import lombok.val;
import org.apache.hc.core5.ssl.SSLContexts;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link RestfulPersonAttributeDaoTests}.
 *
 * @author Misagh Moayyed
 * @since 5.3.0
 */
@SpringBootTest(classes = BasePrincipalAttributeRepositoryTests.SharedTestConfiguration.class,
    properties = {
        "cas.authn.attribute-repository.rest[0].method=GET",
        "cas.authn.attribute-repository.rest[0].username-attribute=cn",
        "cas.authn.attribute-repository.rest[0].url=http://localhost:8085",
        "cas.authn.attribute-repository.rest[0].basic-auth-password=psw",
        "cas.authn.attribute-repository.rest[0].basic-auth-username=username"
    })
@Tag("RestfulApi")
@ExtendWith(CasTestExtension.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RestfulPersonAttributeDaoTests {
    @Autowired
    @Qualifier(PrincipalResolver.BEAN_NAME_ATTRIBUTE_REPOSITORY)
    protected PersonAttributeDao attributeRepository;

    private MockWebServer webServer;

    @BeforeAll
    void initialize() {
        val data = """
            {
               "name": "casuser",
               "age": 29,
               "messages": ["msg 1", "msg 2", "msg 3"]
            }
            """.stripIndent();
        this.webServer = new MockWebServer(8085,
            new ByteArrayResource(data.getBytes(StandardCharsets.UTF_8), "REST Output"),
            MediaType.APPLICATION_JSON_VALUE);
        this.webServer.start();
    }

    @AfterAll
    public void cleanup() {
        this.webServer.stop();
    }

    @Test
    void verifyGetPerson() {
        assertNotNull(attributeRepository);
        val person = attributeRepository.getPerson("casuser");
        assertNotNull(person);
        assertNotNull(person.getAttributes());
        assertFalse(person.getAttributes().isEmpty());
        assertEquals("casuser", person.getAttributeValue("name"));
        assertEquals(29, person.getAttributeValue("age"));
        assertEquals(3, person.getAttributeValues("messages").size());
    }

    @Test
    void verifyGetPeople() {
        val person = attributeRepository.getPeople(Map.of("cn", "casuser"))
            .iterator().next();
        assertNotNull(person);
        assertNotNull(person.getAttributes());
        assertFalse(person.getAttributes().isEmpty());
        assertEquals("casuser", person.getAttributeValue("name"));
        assertEquals(29, person.getAttributeValue("age"));
        assertEquals(3, person.getAttributeValues("messages").size());
    }

    @ParameterizedTest
    @CsvSource({"GET, GET", "get, GET", "'', GET", ", GET", "POST, POST", "post, POST", "PUT, PUT", "PATCH, PATCH"})
    void verifyRequestMethod(final String method, final String expectedMethod) {
        val requestLines = new CopyOnWriteArrayList<String>();
        try (val server = new MockWebServer(Map.of("name", "casuser"))) {
            server.requestLineConsumer(requestLines::add);
            server.start();
            val dao = new RestfulPersonAttributeDao();
            dao.setUrl("http://localhost:%s/users".formatted(server.getPort()));
            dao.setMethod(method);
            assertEquals("casuser", dao.getPerson("casuser").getAttributeValue("name"));
        }
        assertEquals(List.of(expectedMethod + " /users?username=casuser HTTP/1.1"), requestLines);
    }

    @ParameterizedTest
    @EnumSource(value = HttpStatus.class, names = {"BAD_REQUEST", "UNAUTHORIZED", "FORBIDDEN", "INTERNAL_SERVER_ERROR"})
    void verifyErrorIsNotReadAsAttributes(final HttpStatus status) {
        try (val server = new MockWebServer("{\"error\": \"failed\"}", status)) {
            server.start();
            val dao = new RestfulPersonAttributeDao();
            dao.setUrl("http://localhost:%s".formatted(server.getPort()));
            val error = assertThrows(IllegalArgumentException.class, () -> dao.getPerson("casuser"));
            assertTrue(error.getMessage().contains(String.valueOf(status.value())));
        }
    }

    @Test
    void verifyUnknownPerson() {
        try (val server = new MockWebServer("{\"error\": \"unknown\"}", HttpStatus.NOT_FOUND)) {
            server.start();
            val dao = new RestfulPersonAttributeDao();
            dao.setUrl("http://localhost:%s".formatted(server.getPort()));
            assertNull(dao.getPerson("casuser"));
            assertTrue(dao.getPeople(Map.of("username", "casuser")).isEmpty());
        }
    }

    /**
     * The credentials answer the challenge of the server over TLS too. The test certificate has expired, so the client
     * gets an SSL context that accepts it.
     */
    @Test
    void verifyBasicAuthenticationOverTls() throws Throwable {
        val password = "changeit".toCharArray();
        val keystore = KeyStore.getInstance("JKS");
        try (val input = new ClassPathResource("localhost.keystore").getInputStream()) {
            keystore.load(input, password);
        }
        val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(keystore, password);
        val serverContext = SSLContext.getInstance("TLS");
        serverContext.init(keyManagers.getKeyManagers(), null, null);
        val clientContext = SSLContexts.custom().loadTrustMaterial((_, _) -> true).build();

        val server = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(serverContext));
        server.createContext("/", exchange -> {
            val body = "{\"name\": \"casuser\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
            exchange.sendResponseHeaders(HttpStatus.OK.value(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        }).setAuthenticator(new BasicAuthenticator("cas") {
            @Override
            public boolean checkCredentials(final String username, final String secret) {
                return "username".equals(username) && "psw".equals(secret);
            }
        });
        server.start();
        try (val contexts = mockStatic(SSLContexts.class)) {
            contexts.when(SSLContexts::createDefault).thenReturn(clientContext);
            val dao = new RestfulPersonAttributeDao();
            dao.setUrl("https://localhost:%s".formatted(server.getAddress().getPort()));
            dao.setBasicAuthUsername("username");
            dao.setBasicAuthPassword("psw");
            assertEquals("casuser", dao.getPerson("casuser").getAttributeValue("name"));
        } finally {
            server.stop(0);
        }
    }
}
