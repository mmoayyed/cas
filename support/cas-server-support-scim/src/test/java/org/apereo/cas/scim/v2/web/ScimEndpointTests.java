package org.apereo.cas.scim.v2.web;

import module java.base;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.config.CasScimAutoConfiguration;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.scim.v2.ScimService;
import org.apereo.cas.services.DefaultRegisteredServiceProperty;
import org.apereo.cas.services.RegisteredServiceProperty;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.ticket.registry.TicketRegistrySupport;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.web.cookie.CasCookieBuilder;
import org.apereo.cas.web.report.AbstractCasEndpointTests;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import de.captaingoldfish.scim.sdk.common.constants.HttpHeader;
import de.captaingoldfish.scim.sdk.common.constants.SchemaUris;
import de.captaingoldfish.scim.sdk.common.resources.User;
import de.captaingoldfish.scim.sdk.common.resources.multicomplex.GroupNode;
import de.captaingoldfish.scim.sdk.common.utils.JsonHelper;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * This is {@link ScimEndpointTests}.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Tag("ActuatorEndpoint")
@TestPropertySource(properties = "management.endpoint.scim.access=UNRESTRICTED")
@ImportAutoConfiguration(CasScimAutoConfiguration.class)
class ScimEndpointTests extends AbstractCasEndpointTests {
    private static final String TOKEN = "scim-token";

    private static final Map<String, User> USERS = new ConcurrentHashMap<>();

    private static final HttpServer SERVER = FunctionUtils.doUnchecked(() -> {
        val server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ScimEndpointTests::answer);
        server.start();
        return server;
    });

    @Autowired
    private CasConfigurationProperties casProperties;

    @DynamicPropertySource
    static void scimServer(final DynamicPropertyRegistry registry) {
        registry.add("cas.scim.target", ScimEndpointTests::target);
        registry.add("cas.scim.oauth-token", () -> TOKEN);
    }

    @AfterAll
    static void stopServer() {
        SERVER.stop(0);
    }

    @Test
    void verifyLookUpProvisionAndDeactivate() throws Throwable {
        val username = UUID.randomUUID().toString();
        mockMvc.perform(get("/actuator/scim/users/{username}", username).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.username").value(username))
            .andExpect(jsonPath("$.target").value(target()))
            .andExpect(jsonPath("$.status").value("missing"));
        mockMvc.perform(delete("/actuator/scim/users/{username}", username).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.deactivated").value(false));

        mockMvc.perform(post("/actuator/scim/users/{username}", username).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.provisioned").value(true))
            .andExpect(jsonPath("$.status").value("active"))
            .andExpect(jsonPath("$.resource.userName").value(username))
            .andExpect(jsonPath("$.resource.id").isNotEmpty());

        mockMvc.perform(delete("/actuator/scim/users/{username}", username).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.deactivated").value(true))
            .andExpect(jsonPath("$.status").value("inactive"));
        mockMvc.perform(get("/actuator/scim/users/{username}", username).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("inactive"))
            .andExpect(jsonPath("$.resource.active").value(false));
    }

    @Test
    void verifyApplicationServer() throws Throwable {
        val service = RegisteredServiceTestUtils.getRegisteredService(UUID.randomUUID().toString());
        service.setName("SCIM Application");
        val properties = new LinkedHashMap<String, RegisteredServiceProperty>();
        properties.put(RegisteredServiceProperty.RegisteredServiceProperties.SCIM_TARGET.getPropertyName(),
            new DefaultRegisteredServiceProperty(target() + "/app"));
        properties.put(RegisteredServiceProperty.RegisteredServiceProperties.SCIM_OAUTH_TOKEN.getPropertyName(),
            new DefaultRegisteredServiceProperty(TOKEN));
        service.setProperties(properties);
        val saved = servicesManager.save(service);

        mockMvc.perform(get("/actuator/scim/targets").accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].name").value("Global"))
            .andExpect(jsonPath("$[0].target").value(target()))
            .andExpect(jsonPath("$[?(@.id == %s)].target", saved.getId()).value(target() + "/app"));

        val username = UUID.randomUUID().toString();
        mockMvc.perform(post("/actuator/scim/users/{username}", username)
                .param("service", String.valueOf(saved.getId()))
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.target").value(target() + "/app"))
            .andExpect(jsonPath("$.service").value(saved.getId()))
            .andExpect(jsonPath("$.status").value("active"));

        mockMvc.perform(get("/actuator/scim/users/{username}", username)
                .param("service", "987654321")
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isNotFound());
    }

    @Test
    void verifyConnection() throws Throwable {
        mockMvc.perform(post("/actuator/scim/connection")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}")
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.target").value(target()))
            .andExpect(jsonPath("$.reachable").value(true))
            .andExpect(jsonPath("$.authenticated").value(true))
            .andExpect(jsonPath("$.capabilities.patch").value(true))
            .andExpect(jsonPath("$.capabilities.bulk").value(false))
            .andExpect(jsonPath("$.capabilities.filterMaxResults").value(200))
            .andExpect(jsonPath("$.capabilities.cursorPagination").value(true))
            .andExpect(jsonPath("$.capabilities.authenticationSchemes[0]").value("OAuth Bearer Token"))
            .andExpect(jsonPath("$.resourceTypes", containsInAnyOrder("User", "Group")));

        mockMvc.perform(post("/actuator/scim/connection")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"target\": \"%s/other\"}".formatted(target()))
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.reachable").value(true))
            .andExpect(jsonPath("$.authenticated").value(false))
            .andExpect(jsonPath("$.status").value(HttpStatus.UNAUTHORIZED.value()));

        mockMvc.perform(post("/actuator/scim/connection")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"target\": \"%s/other\", \"oauthToken\": \"%s\"}".formatted(target(), TOKEN))
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.authenticated").value(true));

        mockMvc.perform(post("/actuator/scim/connection")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"target\": \"http://127.0.0.1:1/scim/v2\"}")
                .accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.reachable").value(false))
            .andExpect(jsonPath("$.error").isNotEmpty());
    }

    @Test
    void verifyAccountProfile() throws Throwable {
        val provisioned = UUID.randomUUID().toString();
        mockMvc.perform(post("/actuator/scim/users/{username}", provisioned).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("active"));

        val cookieBuilder = mock(CasCookieBuilder.class);
        when(cookieBuilder.retrieveCookieValue(any())).thenReturn("TGT-1", "TGT-2", null);
        val registrySupport = mock(TicketRegistrySupport.class);
        when(registrySupport.getAuthenticationFrom("TGT-1")).thenReturn(CoreAuthenticationTestUtils.getAuthentication(provisioned));
        when(registrySupport.getAuthenticationFrom("TGT-2")).thenReturn(CoreAuthenticationTestUtils.getAuthentication(UUID.randomUUID().toString()));
        val beans = new StaticListableBeanFactory(Map.of(
            ScimService.BEAN_NAME, applicationContext.getBean(ScimService.BEAN_NAME, ScimService.class),
            CasCookieBuilder.BEAN_NAME_TICKET_GRANTING_COOKIE_BUILDER, cookieBuilder,
            TicketRegistrySupport.BEAN_NAME, registrySupport));
        val controller = new ScimAccountProfileController(casProperties, beans.getBeanProvider(ScimService.class),
            beans.getBeanProvider(CasCookieBuilder.class), beans.getBeanProvider(TicketRegistrySupport.class));
        val mvc = MockMvcBuilders.standaloneSetup(controller).build();

        mvc.perform(get(ScimAccountProfileController.ENDPOINT_SCIM_ACCOUNT).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.status").value("active"))
            .andExpect(jsonPath("$.userName").value(provisioned))
            .andExpect(jsonPath("$.id").doesNotExist());
        mvc.perform(get(ScimAccountProfileController.ENDPOINT_SCIM_ACCOUNT).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("missing"))
            .andExpect(jsonPath("$.userName").doesNotExist());
        mvc.perform(get(ScimAccountProfileController.ENDPOINT_SCIM_ACCOUNT).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isUnauthorized());
    }

    private static String target() {
        return "http://127.0.0.1:%s/scim/v2".formatted(SERVER.getAddress().getPort());
    }

    /**
     * Answer a request as a small SCIM server would: the service provider configuration and resource types for anyone,
     * and users and groups, kept in memory, for requests that carry the bearer token. A user it creates belongs to a
     * group, and an update that tries to set the groups of a user is refused, since SCIM servers manage them.
     *
     * @param exchange the request and its response
     * @throws IOException the exception
     */
    private static void answer(final HttpExchange exchange) throws IOException {
        val path = exchange.getRequestURI().getPath();
        val method = exchange.getRequestMethod();
        if (path.endsWith("/ServiceProviderConfig")) {
            respond(exchange, HttpStatus.OK, """
                {
                  "schemas": ["urn:ietf:params:scim:schemas:core:2.0:ServiceProviderConfig"],
                  "patch": {"supported": true},
                  "bulk": {"supported": false, "maxOperations": 0, "maxPayloadSize": 0},
                  "filter": {"supported": true, "maxResults": 200},
                  "changePassword": {"supported": false},
                  "sort": {"supported": true},
                  "etag": {"supported": false},
                  "pagination": {"cursor": true, "index": true},
                  "authenticationSchemes": [
                    {"name": "OAuth Bearer Token", "description": "Bearer token", "type": "oauthbearertoken"}
                  ]
                }
                """);
        } else if (path.endsWith("/ResourceTypes")) {
            respond(exchange, HttpStatus.OK, listOf(List.of("""
                {"schemas": ["urn:ietf:params:scim:schemas:core:2.0:ResourceType"], "id": "User", "name": "User",
                 "endpoint": "/Users", "schema": "urn:ietf:params:scim:schemas:core:2.0:User"}
                """, """
                {"schemas": ["urn:ietf:params:scim:schemas:core:2.0:ResourceType"], "id": "Group", "name": "Group",
                 "endpoint": "/Groups", "schema": "urn:ietf:params:scim:schemas:core:2.0:Group"}
                """)));
        } else if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst(HttpHeaders.AUTHORIZATION))) {
            respond(exchange, HttpStatus.UNAUTHORIZED, """
                {"schemas": ["urn:ietf:params:scim:api:messages:2.0:Error"], "status": "401", "detail": "Not signed in"}
                """);
        } else if (path.endsWith("/Groups")) {
            respond(exchange, HttpStatus.OK, listOf(List.of()));
        } else if (path.endsWith("/Users") && "GET".equals(method)) {
            val query = URLDecoder.decode(StringUtils.defaultString(exchange.getRequestURI().getRawQuery()), StandardCharsets.UTF_8);
            val matcher = Pattern.compile("userName eq \"([^\"]+)\"", Pattern.CASE_INSENSITIVE).matcher(query);
            val found = matcher.find() ? Optional.ofNullable(USERS.get(matcher.group(1))) : Optional.<User>empty();
            respond(exchange, HttpStatus.OK, listOf(found.map(User::toString).stream().toList()));
        } else if (path.endsWith("/Users") && "POST".equals(method)) {
            val user = JsonHelper.readJsonDocument(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8), User.class);
            user.setId(UUID.randomUUID().toString());
            user.setGroups(List.of(GroupNode.builder()
                .value(UUID.randomUUID().toString()).display("staff").type("direct").build()));
            USERS.put(user.getUserName().orElseThrow(), user);
            respond(exchange, HttpStatus.CREATED, user.toString());
        } else if (path.contains("/Users/") && "PUT".equals(method)) {
            val user = JsonHelper.readJsonDocument(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8), User.class);
            if (!user.getGroups().isEmpty()) {
                respond(exchange, HttpStatus.BAD_REQUEST, """
                    {"schemas": ["urn:ietf:params:scim:api:messages:2.0:Error"], "status": "400", "scimType": "mutability",
                     "detail": "The groups of a user are read-only"}
                    """);
                return;
            }
            Optional.ofNullable(USERS.get(user.getUserName().orElseThrow()))
                .ifPresent(stored -> user.setGroups(stored.getGroups()));
            USERS.put(user.getUserName().orElseThrow(), user);
            respond(exchange, HttpStatus.OK, user.toString());
        } else {
            respond(exchange, HttpStatus.NOT_FOUND, "{}");
        }
    }

    private static String listOf(final List<String> resources) {
        return """
            {"schemas": ["%s"], "totalResults": %s, "startIndex": 1, "itemsPerPage": %s, "Resources": [%s]}
            """.formatted(SchemaUris.LIST_RESPONSE_URI, resources.size(), resources.size(), String.join(",", resources));
    }

    private static void respond(final HttpExchange exchange, final HttpStatus status, final String body) throws IOException {
        val response = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add(HttpHeader.CONTENT_TYPE_HEADER, HttpHeader.SCIM_CONTENT_TYPE);
        exchange.sendResponseHeaders(status.value(), response.length);
        try (val output = exchange.getResponseBody()) {
            output.write(response);
        }
    }
}
