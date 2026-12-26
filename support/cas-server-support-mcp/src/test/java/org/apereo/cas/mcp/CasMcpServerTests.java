package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.audit.spi.MockAuditTrailManager;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.authentication.mfa.TestMultifactorAuthenticationProvider;
import org.apereo.cas.authentication.principal.PrincipalResolver;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.model.support.mcp.McpOAuthProperties;
import org.apereo.cas.consent.ConsentDecisionBuilder;
import org.apereo.cas.consent.ConsentRepository;
import org.apereo.cas.mcp.audit.CasMcpAuditor;
import org.apereo.cas.mcp.audit.CasMcpOperation;
import org.apereo.cas.mcp.oauth.CasMcpAuthenticationEntryPoint;
import org.apereo.cas.mcp.oauth.CasMcpBearerTokenAuthentication;
import org.apereo.cas.mcp.oauth.CasMcpBearerTokenAuthenticationFilter;
import org.apereo.cas.mcp.oauth.CasMcpProtectedResource;
import org.apereo.cas.mcp.prompts.CasMcpPrompts;
import org.apereo.cas.multitenancy.TenantDefinition;
import org.apereo.cas.multitenancy.TenantsManager;
import org.apereo.cas.oidc.discovery.OidcServerDiscoverySettingsFactory;
import org.apereo.cas.services.DefaultRegisteredServiceAccessStrategy;
import org.apereo.cas.services.DefaultRegisteredServiceMultifactorPolicy;
import org.apereo.cas.services.OidcRegisteredService;
import org.apereo.cas.services.RegisteredServiceLogoutType;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.services.ReturnAllAttributeReleasePolicy;
import org.apereo.cas.services.ReturnAllowedAttributeReleasePolicy;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.support.events.CasEventRepository;
import org.apereo.cas.support.events.dao.CasEvent;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.support.oauth.validator.OAuth20ProofOfPossessionValidator;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.throttle.AuthenticationThrottlingMetrics;
import org.apereo.cas.throttle.ConcurrentThrottledSubmissionsStore;
import org.apereo.cas.ticket.DefaultTicketCatalog;
import org.apereo.cas.ticket.TicketFactory;
import org.apereo.cas.ticket.TicketGrantingTicket;
import org.apereo.cas.ticket.TicketGrantingTicketImpl;
import org.apereo.cas.ticket.TransientSessionTicket;
import org.apereo.cas.ticket.TransientSessionTicketFactory;
import org.apereo.cas.ticket.accesstoken.OAuth20AccessToken;
import org.apereo.cas.ticket.accesstoken.OAuth20DefaultAccessToken;
import org.apereo.cas.ticket.expiration.NeverExpiresExpirationPolicy;
import org.apereo.cas.ticket.registry.DefaultTicketRegistry;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.ticket.serialization.TicketSerializationManager;
import org.apereo.cas.token.JwtBuilder;
import org.apereo.cas.util.CasVersion;
import org.apereo.cas.util.DefaultUniqueTicketIdGenerator;
import org.apereo.cas.util.DigestUtils;
import org.apereo.cas.util.EncodingUtils;
import org.apereo.cas.util.RandomUtils;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.web.CasWebSecurityConfigurer;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.oauth2.sdk.dpop.DPoPProofFactory;
import com.nimbusds.oauth2.sdk.dpop.DefaultDPoPProofFactory;
import com.nimbusds.oauth2.sdk.token.DPoPAccessToken;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apereo.inspektr.audit.AuditActionContext;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.www.BasicAuthenticationEntryPoint;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletResponse;
import java.security.cert.X509Certificate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * This is {@link CasMcpServerTests}.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@Tag("MCP")
@ExtendWith(CasTestExtension.class)
class CasMcpServerTests {
    private static final List<String> CAS_TOOLS = List.of("evaluateAccess", "evaluateMultifactorTriggers",
        "findAuditRecords", "findConsentDecisions", "findPerson", "findService", "findSessions",
        "findSessionsWithAttribute", "findTenant", "findTicket", "getRegistryStatistics", "listMultifactorProviders",
        "matchService", "previewAttributeRelease", "previewLogout", "searchServices",
        "resolveSamlMetadata", "findOidcClient", "checkOidcClientResource", "listJwksKeys", "previewOidcClaims", "findAuthenticationEvents", "findTrustedDevices",
        "findSurrogateAccounts", "previewInterrupt", "evaluateAuthenticationRisk", "findOneTimeTokenAccounts", "findWebAuthnDevices",
        "findPasswordlessAccount", "listIdentityProviders", "findAuthorizableResources", "searchSettings", "describeDeployment",
        "findThrottledLogins", "findAttributeSources", "findAttributeDefinitions", "validateServiceDefinition", "explainLogin",
        "explainExpiration", "describeLoginFlow", "previewValidationResponse", "geolocateAddress", "findOAuthTokens",
        "findServiceHistory", "diffServiceVersions", "findAccountStatus", "inspectCertificate", "decodeJwtTicket",
        "checkAuthorization", "resolveOidcTrustChain", "findVerifiableCredentialStatus", "findGroupMemberships", "lintServices",
        "previewSamlResponse");

    private static final List<String> FREE_FORM_TOOLS = List.of("findService", "matchService");

    private static final List<String> WRITE_TOOLS = List.of("revokeSessions", "releaseThrottledLogins", "setServiceEnabled",
        "setLogLevel", "revokeOAuthTokens", "revokeConsentDecisions", "removeTrustedDevices", "removeOneTimeTokenAccounts",
        "removeWebAuthnDevices", "rotateClientSecret", "saveServiceDefinition", "refreshSamlMetadata", "unlockAccount",
        "sendTestNotification", "rotateSigningKeys", "revokeAccountAccess");

    private static final List<String> NON_DESTRUCTIVE_WRITE_TOOLS = List.of("setLogLevel", "refreshSamlMetadata", "unlockAccount",
        "sendTestNotification");

    @Nested
    @SpringBootTest(classes = BaseCasMcpTests.SharedTestConfiguration.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
    @TestPropertySource(properties = {
        "management.endpoints.web.exposure.include=mcpSessions",
        "cas.monitor.endpoints.endpoint.defaults.access=ANONYMOUS",
        "management.endpoint.mcpSessions.access=UNRESTRICTED"
    })
    class ProtocolTests extends BaseCasMcpTests {
        @Autowired
        @Qualifier(ServicesManager.BEAN_NAME)
        private ServicesManager servicesManager;

        @Autowired
        @Qualifier("casMcpSessionsEndpoint")
        private CasMcpSessionsEndpoint casMcpSessionsEndpoint;

        @Autowired
        @Qualifier("casMcpAuditor")
        private RecordingCasMcpAuditor casMcpAuditor;

        @Autowired
        @Qualifier(TicketRegistry.BEAN_NAME)
        private TicketRegistry ticketRegistry;

        @Autowired
        @Qualifier(TicketFactory.BEAN_NAME)
        private TicketFactory ticketFactory;

        @Autowired
        @Qualifier("mcpMockAuditTrailManager")
        private MockAuditTrailManager auditTrailManager;

        @Autowired
        @Qualifier(ConsentRepository.BEAN_NAME)
        private ConsentRepository consentRepository;

        @Autowired
        @Qualifier(ConsentDecisionBuilder.BEAN_NAME)
        private ConsentDecisionBuilder consentDecisionBuilder;

        @Autowired
        @Qualifier(TenantsManager.BEAN_NAME)
        private TenantsManager tenantsManager;

        @Autowired
        @Qualifier(CasEventRepository.BEAN_NAME)
        private CasEventRepository casEventRepository;

        @Autowired
        @Qualifier("casMcpEndpointConfigurer")
        private CasWebSecurityConfigurer<HttpSecurity> casMcpEndpointConfigurer;

        @Test
        void verifyServerVersionIsCasVersion() {
            try (val version = mockStatic(CasVersion.class)) {
                version.when(CasVersion::getVersion).thenReturn("8.2.0");
                val processor = new CasMcpServerVersionPostProcessor();
                val properties = new McpServerProperties();
                properties.setVersion(CasMcpServerVersionPostProcessor.DEFAULT_VERSION);
                processor.postProcessBeforeInitialization(properties, "mcpServerProperties");
                assertEquals("8.2.0", properties.getVersion());
                properties.setVersion("2.0.0-custom");
                processor.postProcessBeforeInitialization(properties, "mcpServerProperties");
                assertEquals("2.0.0-custom", properties.getVersion());
            }
        }

        @Test
        void verifyEndpointRequiresAuthentication() throws Throwable {
            val challenges = mockMvc.perform(post(MCP_ENDPOINT)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                    .content(jsonRpcRequest("initialize", "{}")))
                .andExpect(status().isUnauthorized())
                .andReturn()
                .getResponse()
                .getHeaders(HttpHeaders.WWW_AUTHENTICATE);
            val expected = new ArrayList<String>();
            expected.add("Bearer scope=\"mcp:read\", resource_metadata=\"https://cas.example.org:8443/cas/.well-known/oauth-protected-resource/mcp\"");
            expected.addAll(basicChallenge());
            assertEquals(expected, challenges);
        }

        @Test
        void verifyEventStreamIsNotOffered() throws Throwable {
            val sessionId = initialize(MCP_ADMIN);
            mockMvc.perform(get(MCP_ENDPOINT)
                    .with(MCP_ADMIN)
                    .header(MCP_SESSION_ID, sessionId)
                    .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string(HttpHeaders.ALLOW, CasMcpEventStreamFilter.ALLOWED_METHODS));
            mockMvc.perform(get(MCP_ENDPOINT)
                    .header(MCP_SESSION_ID, sessionId)
                    .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isUnauthorized());
            assertTrue(send(MCP_ADMIN, sessionId, jsonRpcRequest("tools/list", "{}")).contains("explainLogin"));
        }

        @Test
        void verifyTransportErrorsAreJsonRpcResponses() throws Throwable {
            val body = mockMvc.perform(post(MCP_ENDPOINT)
                    .with(MCP_ADMIN)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                    .content(jsonRpcRequest("tools/list", "{}")))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.jsonrpc").value("2.0"))
                .andExpect(jsonPath("$.error.code").value(-32601))
                .andExpect(jsonPath("$.error.message").value("Session ID missing"))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
            val response = JsonPath.<Map<String, Object>>read(body, "$");
            assertEquals(Set.of("jsonrpc", "id", "error"), response.keySet());
            assertNull(response.get("id"));
            assertEquals(Set.of("code", "message"), ((Map<?, ?>) response.get("error")).keySet());
            assertFalse(body.contains("stackTrace"), body);
        }

        @Test
        void verifyOtherRequestsGetBasicChallengeOnly() throws Throwable {
            val endpoint = PathPatternRequestMatcher.withDefaults().matcher(MCP_ENDPOINT);
            val entryPoint = new CasMcpAuthenticationEntryPoint(endpoint, CasMcpProtectedResource.of(new CasConfigurationProperties(), MCP_ENDPOINT));
            val response = new MockHttpServletResponse();
            entryPoint.commence(new MockHttpServletRequest("GET", "/actuator/health"), response, new InsufficientAuthenticationException("none"));
            assertEquals(401, response.getStatus());
            assertEquals(basicChallenge(), response.getHeaders(HttpHeaders.WWW_AUTHENTICATE));
        }

        /**
         * Client credentials are not accepted at the MCP endpoint. The refused request comes from an address of its own:
         * a failure counted for the address of the other tests would hold their parallel calls back at the threshold.
         *
         * @throws Throwable the throwable
         */
        @Test
        void verifyProtectedResourceMetadata() throws Throwable {
            val clientCredentials = httpBasic("mcp-agent", "mcp-agent+secret%value&1");
            mockMvc.perform(get("/.well-known/oauth-protected-resource/mcp").with(clientCredentials).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk());
            val previousClientInfo = ClientInfoHolder.getClientInfo();
            try {
                val address = "192.0.2.%s".formatted(RandomUtils.nextInt(1, 250));
                ClientInfoHolder.setClientInfo(new ClientInfo(address, "127.0.0.1", "Firefox", "London"));
                mockMvc.perform(post(MCP_ENDPOINT).with(clientCredentials)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                        .content(jsonRpcRequest("tools/list", "{}")))
                    .andExpect(status().isUnauthorized());
            } finally {
                ClientInfoHolder.setClientInfo(previousClientInfo);
            }
            mockMvc.perform(get("/.well-known/oauth-protected-resource/mcp").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resource").value("https://cas.example.org:8443/cas/mcp"))
                .andExpect(jsonPath("$.authorization_servers[0]").value(McpFederationTestConfiguration.OIDC_ISSUER))
                .andExpect(jsonPath("$.scopes_supported.length()").value(1))
                .andExpect(jsonPath("$.scopes_supported[0]").value("mcp:read"))
                .andExpect(jsonPath("$.bearer_methods_supported.length()").value(1))
                .andExpect(jsonPath("$.bearer_methods_supported[0]").value("header"))
                .andExpect(jsonPath("$.dpop_signing_alg_values_supported.length()").value(6))
                .andExpect(jsonPath("$.dpop_signing_alg_values_supported[3]").value("ES256"))
                .andExpect(jsonPath("$.tls_client_certificate_bound_access_tokens").doesNotExist())
                .andExpect(jsonPath("$.resource_name").value("Apereo CAS MCP Server"));
        }

        @Test
        void verifyAccessTokenGrantsNoRoleWithoutRequiredAttributes() throws Throwable {
            val clientId = registerOidcClient(servicesManager, true);
            val token = bearer(newAccessToken(ticketRegistry, clientId, Set.of("mcp:read"),
                Set.of("https://cas.example.org:8443/cas/mcp"), Map.of("memberOf", List.of("mcp-admins")), Map.of()));
            mockMvc.perform(post(MCP_ENDPOINT)
                    .with(token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                    .content(jsonRpcRequest("initialize", "{}")))
                .andExpect(status().isForbidden());
        }

        /**
         * A session belongs to the user who started it: another user who names it is answered as if it did not exist, and
         * the attempt is audited. The session is kept in the ticket registry, so another node knows who it belongs to.
         * Administrators see the session by its reference, never its identifier, and may end it, after which it is answered
         * as if it did not exist; ending it is audited.
         */
        @Test
        void verifySessionIsBoundToItsUser() throws Throwable {
            val sessionId = initialize(MCP_ADMIN);
            mockMvc.perform(post(MCP_ENDPOINT)
                    .with(MCP_OPERATOR)
                    .header(MCP_SESSION_ID, sessionId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                    .content(jsonRpcRequest("tools/list", "{}")))
                .andExpect(status().isNotFound());
            assertTrue(casMcpAuditor.getAccessOperations().stream().anyMatch(operation -> "mcpoperator".equals(operation.operator())
                && "session".equals(operation.operation()) && operation.outcome() == CasMcpOperation.Outcome.DENIED));
            assertTrue(send(MCP_ADMIN, sessionId, jsonRpcRequest("tools/list", "{}")).contains("explainLogin"));

            val reference = CasMcpSessionRegistry.referenceOf(sessionId);
            val ticket = ticketRegistry.getTicket(CasMcpSessionRegistry.ticketIdOf(reference), TransientSessionTicket.class);
            assertNotNull(ticket);
            assertFalse(ticket.getProperties().toString().contains(sessionId));
            val otherNode = new CasMcpSessionRegistry(providerOf(TicketRegistry.class, ticketRegistry),
                providerOf(TicketFactory.class, ticketFactory), Duration.ofMinutes(30), 10);
            assertTrue(otherNode.use(sessionId, "mcpadmin", null, null));
            assertFalse(otherNode.use(sessionId, "mcpadmin", "some-client", null));
            assertFalse(otherNode.use(sessionId, "mcpadmin", null, "some-tenant"));
            assertTrue(otherNode.sessions().stream().anyMatch(session -> reference.equals(session.reference())));
            val listed = casMcpSessionsEndpoint.sessions().stream()
                .filter(session -> reference.equals(session.reference())).findFirst().orElseThrow();
            assertEquals("mcpadmin", listed.user());
            assertNull(listed.client());
            assertFalse(listed.lastUsed().isBefore(listed.started()));
            assertNotNull(listed.expires());
            assertFalse(listed.toString().contains(sessionId));
            assertEquals(HttpStatus.NOT_FOUND, casMcpSessionsEndpoint.end(CasMcpSessionRegistry.REFERENCE_PREFIX + "unknown").getStatusCode());
            assertEquals(reference, Objects.requireNonNull(casMcpSessionsEndpoint.end(reference).getBody()).reference());
            assertTrue(casMcpAuditor.getEndedSessions().stream().anyMatch(operation -> reference.equals(operation.arguments().get("session"))
                && "mcpadmin".equals(operation.arguments().get("user"))));
            assertTrue(casMcpSessionsEndpoint.sessions().stream().noneMatch(session -> reference.equals(session.reference())));
            mockMvc.perform(post(MCP_ENDPOINT)
                    .with(MCP_ADMIN)
                    .header(MCP_SESSION_ID, sessionId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                    .content(jsonRpcRequest("tools/list", "{}")))
                .andExpect(status().isNotFound());

            val ended = initialize(MCP_ADMIN);
            mockMvc.perform(delete(MCP_ENDPOINT).with(MCP_ADMIN).header(MCP_SESSION_ID, ended))
                .andExpect(status().is2xxSuccessful());
            assertTrue(casMcpSessionsEndpoint.sessions().stream()
                .noneMatch(session -> CasMcpSessionRegistry.referenceOf(ended).equals(session.reference())));
        }

        /**
         * A request from a browser is accepted only from the origin of CAS, or one CORS allows; one without an origin is
         * not affected.
         */
        @Test
        void verifyOriginIsValidated() throws Throwable {
            mockMvc.perform(post(MCP_ENDPOINT)
                    .with(MCP_ADMIN)
                    .header(HttpHeaders.ORIGIN, "https://attacker.example.org")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                    .content(jsonRpcRequest("initialize", "{}")))
                .andExpect(status().isForbidden());
            mockMvc.perform(post(MCP_ENDPOINT)
                    .with(MCP_ADMIN)
                    .header(HttpHeaders.ORIGIN, "https://cas.example.org:8443")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                    .content(jsonRpcRequest("initialize", """
                        {"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"cas-tests","version":"1.0.0"}}
                        """)))
                .andExpect(status().isOk());

            val properties = new CasConfigurationProperties();
            properties.getServer().setName("https://cas.example.org:443");
            val filter = new CasMcpAccessFilter(PathPatternRequestMatcher.withDefaults().matcher("/mcp"), properties,
                new StaticListableBeanFactory().getBeanProvider(CasMcpAuditor.class),
                new StaticListableBeanFactory().getBeanProvider(ThrottledSubmissionsStore.class),
                new StaticListableBeanFactory().getBeanProvider(MeterRegistry.class));
            assertTrue(filter.isAllowedOrigin("https://cas.example.org"));
            assertTrue(filter.isAllowedOrigin("https://CAS.example.org:443"));
            assertFalse(filter.isAllowedOrigin("http://cas.example.org"));
            assertFalse(filter.isAllowedOrigin("https://cas.example.org:8443"));
            properties.getServer().setName("http://cas.example.org:80");
            assertTrue(filter.isAllowedOrigin("http://cas.example.org"));
        }

        /**
         * A client address that fails to authenticate as often as the throttling threshold of CAS allows within its range is
         * answered with 429 until the range passes; requests without credentials are not counted, and every failure is audited.
         * Failures are kept as throttle records of the address, under the rules of authentication throttling, in the throttle
         * store, and in a store of the filter's own when there is none; none are kept while throttling is off. Another node
         * that shares the throttle store throttles the address as well. A count of the ticket registry is named by a digest
         * keyed with a secret that both nodes read from the registry, never by the bare digest of what it counts, which
         * anybody could compute. The endpoint throttles its failed logins on its own, so the throttle of administrative
         * logins leaves it alone. A request with credentials is counted while they are checked, and gives its count back
         * when it does not fail. The username a failure named is shown with the record of the address, but is not its
         * username.
         */
        @Test
        void verifyFailedAuthenticationIsThrottled() throws Throwable {
            assertEquals(List.of("/mcp"), casMcpEndpointConfigurer.getSelfThrottledEndpoints());
            val properties = new CasConfigurationProperties();
            properties.getServer().setName("https://cas.example.org:8443");
            properties.getAuthn().getThrottle().getFailure().setThreshold(2);
            properties.getAuthn().getThrottle().getFailure().setRangeSeconds(60);
            val auditor = new RecordingCasMcpAuditor();
            val store = new ConcurrentThrottledSubmissionsStore(properties);
            val meterRegistry = new SimpleMeterRegistry();
            val filter = new CasMcpAccessFilter(PathPatternRequestMatcher.withDefaults().matcher("/mcp"), properties,
                new StaticListableBeanFactory(Map.<String, Object>of("casMcpAuditor", auditor)).getBeanProvider(CasMcpAuditor.class),
                providerOf(ThrottledSubmissionsStore.class, store), providerOf(MeterRegistry.class, meterRegistry));
            val previousClientInfo = ClientInfoHolder.getClientInfo();
            ClientInfoHolder.clear();
            try {
                val failing = (FilterChain) (_, response) -> ((HttpServletResponse) response).setStatus(HttpStatus.UNAUTHORIZED.value());
                val anonymous = new MockHttpServletResponse();
                filter.doFilter(new MockHttpServletRequest("POST", "/mcp"), anonymous, failing);
                assertEquals(HttpStatus.UNAUTHORIZED.value(), anonymous.getStatus());
                for (var attempt = 0; attempt < 2; attempt++) {
                    val response = new MockHttpServletResponse();
                    filter.doFilter(newMcpRequest("intruder"), response, failing);
                    assertEquals(HttpStatus.UNAUTHORIZED.value(), response.getStatus());
                }
                val throttled = new MockHttpServletResponse();
                filter.doFilter(newMcpRequest("intruder"), throttled, failing);
                assertEquals(HttpStatus.TOO_MANY_REQUESTS.value(), throttled.getStatus());
                assertTrue(Long.parseLong(Objects.requireNonNull(throttled.getHeader(HttpHeaders.RETRY_AFTER))) > 0);
                val outcomes = auditor.getAccessOperations().stream().map(CasMcpOperation::outcome).toList();
                assertEquals(List.of(CasMcpOperation.Outcome.UNAUTHENTICATED, CasMcpOperation.Outcome.UNAUTHENTICATED,
                    CasMcpOperation.Outcome.THROTTLED), outcomes);
                assertTrue(auditor.getAccessOperations().stream().allMatch(operation -> "intruder".equals(operation.operator())));
                val records = store.entries().toList();
                assertEquals(1, records.size());
                assertTrue(records.getFirst().getKey().startsWith(CasMcpAccessFilter.THROTTLE_KEY_PREFIX));
                assertEquals(2, records.getFirst().getFailures());
                assertEquals("intruder", records.getFirst().getAttemptedUsername());
                assertNull(records.getFirst().getUsername());
                assertEquals(2, meterRegistry.counter(AuthenticationThrottlingMetrics.FAILURES, "kind", "mcp").count());
                assertEquals(1, meterRegistry.counter(AuthenticationThrottlingMetrics.REFUSED, "cause", "failures").count());

                val unthrottled = new CasConfigurationProperties();
                unthrottled.getServer().setName("https://cas.example.org:8443");
                val unthrottledFilter = new CasMcpAccessFilter(PathPatternRequestMatcher.withDefaults().matcher("/mcp"), unthrottled,
                    new StaticListableBeanFactory().getBeanProvider(CasMcpAuditor.class),
                    new StaticListableBeanFactory().getBeanProvider(ThrottledSubmissionsStore.class),
                    new StaticListableBeanFactory().getBeanProvider(MeterRegistry.class));
                for (var attempt = 0; attempt < 5; attempt++) {
                    unthrottledFilter.doFilter(newMcpRequest("intruder"), new MockHttpServletResponse(), failing);
                }
                unthrottled.getAuthn().getThrottle().getFailure().setThreshold(2);
                unthrottled.getAuthn().getThrottle().getFailure().setRangeSeconds(60);
                val afterwards = new MockHttpServletResponse();
                unthrottledFilter.doFilter(newMcpRequest("intruder"), afterwards, failing);
                assertEquals(HttpStatus.UNAUTHORIZED.value(), afterwards.getStatus());

                val firstNode = new CasMcpAccessFilter(PathPatternRequestMatcher.withDefaults().matcher("/mcp"), properties,
                    new StaticListableBeanFactory().getBeanProvider(CasMcpAuditor.class), providerOf(ThrottledSubmissionsStore.class, store),
                    new StaticListableBeanFactory().getBeanProvider(MeterRegistry.class));
                val secondNode = new CasMcpAccessFilter(PathPatternRequestMatcher.withDefaults().matcher("/mcp"), properties,
                    new StaticListableBeanFactory().getBeanProvider(CasMcpAuditor.class), providerOf(ThrottledSubmissionsStore.class, store),
                    new StaticListableBeanFactory().getBeanProvider(MeterRegistry.class));
                val address = "198.51.100.%s".formatted(RandomUtils.nextInt(1, 250));
                for (var attempt = 0; attempt < 2; attempt++) {
                    firstNode.doFilter(newMcpRequest("intruder", address), new MockHttpServletResponse(), failing);
                }
                val elsewhere = new MockHttpServletResponse();
                secondNode.doFilter(newMcpRequest("intruder", address), elsewhere, failing);
                assertEquals(HttpStatus.TOO_MANY_REQUESTS.value(), elsewhere.getStatus());

                val sharedRegistry = new DefaultTicketRegistry(mock(TicketSerializationManager.class), new DefaultTicketCatalog(),
                    mock(ConfigurableApplicationContext.class));
                val shared = new CasMcpSharedCounters(providerOf(TicketRegistry.class, sharedRegistry), providerOf(TicketFactory.class, ticketFactory));
                val sharedOnSecondNode = new CasMcpSharedCounters(providerOf(TicketRegistry.class, sharedRegistry),
                    providerOf(TicketFactory.class, ticketFactory));
                shared.record(CasMcpSharedCounters.TOOL_CALLS, address, Instant.now(Clock.systemUTC()), Duration.ofMinutes(1), 2);
                val countTicketId = shared.ticketIdOf(CasMcpSharedCounters.TOOL_CALLS, address);
                assertNotNull(sharedRegistry.getTicket(countTicketId));
                assertEquals(countTicketId, sharedOnSecondNode.ticketIdOf(CasMcpSharedCounters.TOOL_CALLS, address));
                val unkeyedTicketId = TransientSessionTicket.PREFIX + '-' + CasMcpSharedCounters.TOOL_CALLS + '-'
                    + DigestUtils.sha256(address).substring(0, 32);
                assertNotEquals(unkeyedTicketId, countTicketId);
                assertNull(sharedRegistry.getTicket(unkeyedTicketId));

                val inFlight = "203.0.113.%s".formatted(RandomUtils.nextInt(1, 250));
                val inFlightKey = CasMcpAccessFilter.THROTTLE_KEY_PREFIX + inFlight;
                val pendingDuringChain = new AtomicInteger(-1);
                val succeeding = (FilterChain) (_, response) -> {
                    pendingDuringChain.set(Objects.requireNonNull(store.get(inFlightKey)).getPending());
                    ((HttpServletResponse) response).setStatus(HttpStatus.OK.value());
                };
                filter.doFilter(newMcpRequest("casuser", inFlight), new MockHttpServletResponse(), succeeding);
                assertEquals(1, pendingDuringChain.get());
                assertNull(store.get(inFlightKey));
            } finally {
                ClientInfoHolder.setClientInfo(previousClientInfo);
            }
        }

        /**
         * Removing the ticket that holds the secret of shared counts changes neither the identifiers of counts nor the counts,
         * since a node that holds a secret stores it again instead of creating another one. Two nodes that hold different
         * secrets and each find the other's in their own copy of the ticket registry, as nodes of a registry backed by a
         * message queue may after starting together, both keep the one created first, and the node that holds it stores it
         * again.
         */
        @Test
        void verifySecretOfSharedCountsIsKeptAndAgreedOn() throws Throwable {
            val start = Instant.now(Clock.systemUTC());
            val later = start.plus(Duration.ofMinutes(2));
            val key = UUID.randomUUID().toString();

            val registry = newTicketRegistry();
            val counters = new CasMcpSharedCounters(providerOf(TicketRegistry.class, registry), providerOf(TicketFactory.class, ticketFactory));
            counters.setClock(Clock.fixed(start, ZoneOffset.UTC));
            val countTicketId = counters.ticketIdOf(CasMcpSharedCounters.TOOL_CALLS, key);
            val secret = secretIn(registry);
            counters.record(CasMcpSharedCounters.TOOL_CALLS, key, Instant.now(Clock.systemUTC()), Duration.ofMinutes(5), 10);
            registry.deleteTicket(CasMcpSharedCounters.SECRET_TICKET_ID);
            assertNull(registry.getTicket(CasMcpSharedCounters.SECRET_TICKET_ID));
            counters.setClock(Clock.fixed(later, ZoneOffset.UTC));
            assertEquals(countTicketId, counters.ticketIdOf(CasMcpSharedCounters.TOOL_CALLS, key));
            assertEquals(secret, secretIn(registry));
            assertEquals(1, counters.recent(CasMcpSharedCounters.TOOL_CALLS, key, Duration.ofMinutes(5)).size());

            val firstRegistry = newTicketRegistry();
            val secondRegistry = newTicketRegistry();
            val first = new CasMcpSharedCounters(providerOf(TicketRegistry.class, firstRegistry), providerOf(TicketFactory.class, ticketFactory));
            val second = new CasMcpSharedCounters(providerOf(TicketRegistry.class, secondRegistry), providerOf(TicketFactory.class, ticketFactory));
            first.setClock(Clock.fixed(start, ZoneOffset.UTC));
            second.setClock(Clock.fixed(start.plusSeconds(1), ZoneOffset.UTC));
            val firstCountTicketId = first.ticketIdOf(CasMcpSharedCounters.TOOL_CALLS, key);
            assertNotEquals(firstCountTicketId, second.ticketIdOf(CasMcpSharedCounters.TOOL_CALLS, key));
            val firstSecret = secretIn(firstRegistry);
            val firstSecretTicket = copyOf(firstRegistry.getTicket(CasMcpSharedCounters.SECRET_TICKET_ID, TransientSessionTicket.class));
            firstRegistry.addTicket(copyOf(secondRegistry.getTicket(CasMcpSharedCounters.SECRET_TICKET_ID, TransientSessionTicket.class)));
            secondRegistry.addTicket(firstSecretTicket);
            assertNotEquals(firstSecret, secretIn(firstRegistry));

            first.setClock(Clock.fixed(later, ZoneOffset.UTC));
            second.setClock(Clock.fixed(later, ZoneOffset.UTC));
            assertEquals(firstCountTicketId, second.ticketIdOf(CasMcpSharedCounters.TOOL_CALLS, key));
            assertEquals(firstCountTicketId, first.ticketIdOf(CasMcpSharedCounters.TOOL_CALLS, key));
            assertEquals(firstSecret, secretIn(firstRegistry));
            assertEquals(firstSecret, secretIn(secondRegistry));
        }

        private TransientSessionTicket copyOf(final TransientSessionTicket ticket) {
            val factory = (TransientSessionTicketFactory) ticketFactory.get(TransientSessionTicket.class);
            return factory.create(ticket.getId(), new HashMap<>(ticket.getProperties()));
        }

        private static String secretIn(final TicketRegistry registry) {
            return registry.getTicket(CasMcpSharedCounters.SECRET_TICKET_ID, TransientSessionTicket.class)
                .getPropertyAsString(CasMcpSharedCounters.SECRET);
        }

        private static TicketRegistry newTicketRegistry() {
            return new DefaultTicketRegistry(mock(TicketSerializationManager.class), new DefaultTicketCatalog(),
                mock(ConfigurableApplicationContext.class));
        }

        private static MockHttpServletRequest newMcpRequest(final String username) {
            val request = new MockHttpServletRequest("POST", "/mcp");
            request.addHeader(HttpHeaders.AUTHORIZATION, "Basic " + EncodingUtils.encodeBase64(username + ":wrong"));
            return request;
        }

        private static MockHttpServletRequest newMcpRequest(final String username, final String address) {
            val request = newMcpRequest(username);
            request.setRemoteAddr(address);
            return request;
        }

        @Test
        void verifyToolsAreListed() throws Throwable {
            val response = send(MCP_ADMIN, initialize(MCP_ADMIN), jsonRpcRequest("tools/list", "{}"));
            val tools = JsonPath.<List<String>>read(response, "$.result.tools[*].name");
            assertTrue(tools.containsAll(CAS_TOOLS), response);
            assertTrue(tools.stream().noneMatch(WRITE_TOOLS::contains), response);
            for (val tool : CAS_TOOLS) {
                val prefix = "$.result.tools[?(@.name == '%s')]".formatted(tool);
                assertEquals(List.of(true), JsonPath.read(response, prefix + ".annotations.readOnlyHint"), response);
                assertEquals(List.of(false), JsonPath.read(response, prefix + ".annotations.destructiveHint"), response);
                assertFalse(JsonPath.<List<String>>read(response, prefix + ".description").getFirst().isBlank());
            }
            val inputSchema = "$.result.tools[?(@.name == 'findService')].inputSchema.properties.serviceId.type";
            assertTrue(JsonPath.<List<String>>read(response, inputSchema).getFirst().matches("integer|number"), response);
            for (val tool : CAS_TOOLS) {
                val outputSchema = JsonPath.<List<Object>>read(response, "$.result.tools[?(@.name == '%s')].outputSchema".formatted(tool));
                assertEquals(FREE_FORM_TOOLS.contains(tool), outputSchema.isEmpty(), () -> tool + " output schema: " + outputSchema);
            }
            val required = "$.result.tools[?(@.name == 'findSessions')].outputSchema.required[*]";
            assertTrue(JsonPath.<List<String>>read(response, required).containsAll(List.of("username", "count", "sessions")), response);
        }

        @Test
        void verifyStructuredContent() throws Throwable {
            val username = "casuser-" + UUID.randomUUID();
            val response = send(MCP_ADMIN, initialize(MCP_ADMIN), callToolRequest("findSessions", "{\"username\":\"%s\"}".formatted(username)));
            assertFalse(isToolError(response), response);
            assertEquals(username, JsonPath.read(response, "$.result.structuredContent.username"), response);
            assertEquals(0, JsonPath.<Number>read(response, "$.result.structuredContent.count").intValue(), response);
            val text = JsonPath.<String>read(response, "$.result.content[0].text");
            assertEquals(username, JsonPath.read(text, "$.username"), text);
        }

        @Test
        void verifyDeploymentAndLoginExplanation() throws Throwable {
            val serviceUrl = newServiceUrl();
            servicesManager.save(newRegisteredService(serviceUrl, Map.of(), new ReturnAllAttributeReleasePolicy()));
            val sessionId = initialize(MCP_ADMIN);

            val deployment = send(MCP_ADMIN, sessionId, callToolRequest("describeDeployment", "{}"));
            assertFalse(isToolError(deployment), deployment);
            assertTrue(JsonPath.<List<String>>read(deployment, "$.result.structuredContent.mcpToolGroups[*].feature").contains("mcp-settings"), deployment);

            val explanation = toolResult(sessionId, "explainLogin", serviceUrl);
            assertEquals("LOGIN_SUCCEEDS", JsonPath.read(explanation, "$.outcome"), explanation);
            assertEquals("access", JsonPath.read(explanation, "$.steps[0].step"), explanation);
            assertEquals("PASSED", JsonPath.read(explanation, "$.steps[0].status"), explanation);

            val validation = send(MCP_ADMIN, sessionId, callToolRequest("validateServiceDefinition",
                "{\"definition\":\"{}\",\"urls\":[\"%s\"]}".formatted(serviceUrl)));
            assertFalse(isToolError(validation), validation);
            assertEquals(Boolean.FALSE, JsonPath.read(validation, "$.result.structuredContent.valid"), validation);
        }

        @Test
        void verifyCompletions() throws Throwable {
            val serviceUrl = newServiceUrl();
            val registeredService = newRegisteredService(serviceUrl, Map.of(), new ReturnAllAttributeReleasePolicy());
            servicesManager.save(registeredService);
            mockMvc.perform(post(MCP_ENDPOINT)
                    .with(MCP_ADMIN)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                    .content(jsonRpcRequest("initialize", """
                        {"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"cas-tests","version":"1.0.0"}}
                        """)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.capabilities.completions").exists());
            val sessionId = initialize(MCP_ADMIN);

            val settings = send(MCP_ADMIN, sessionId, jsonRpcRequest("completion/complete", """
                {"ref":{"type":"ref/resource","uri":"cas://settings/{name}"},"argument":{"name":"name","value":"server.na"}}
                """));
            assertTrue(JsonPath.<List<String>>read(settings, "$.result.completion.values").contains("cas.server.name"), settings);

            val services = send(MCP_ADMIN, sessionId, jsonRpcRequest("completion/complete", """
                {"ref":{"type":"ref/resource","uri":"cas://services/{id}"},"argument":{"name":"id","value":"%s"}}
                """.formatted(registeredService.getName())));
            assertTrue(JsonPath.<List<String>>read(services, "$.result.completion.values").contains(String.valueOf(registeredService.getId())), services);

            val read = send(MCP_ADMIN, sessionId, jsonRpcRequest("resources/read",
                "{\"uri\":\"cas://services/%s\"}".formatted(registeredService.getId())));
            val definition = JsonPath.<String>read(read, "$.result.contents[0].text");
            assertEquals(registeredService.getServiceId(), JsonPath.read(definition, "$.serviceId"), definition);

            val history = send(MCP_ADMIN, sessionId, jsonRpcRequest("completion/complete", """
                {"ref":{"type":"ref/resource","uri":"cas://service-history/{id}"},"argument":{"name":"id","value":"%s"}}
                """.formatted(registeredService.getName())));
            assertTrue(JsonPath.<List<String>>read(history, "$.result.completion.values").contains(String.valueOf(registeredService.getId())), history);

            val flows = send(MCP_ADMIN, sessionId, jsonRpcRequest("completion/complete", """
                {"ref":{"type":"ref/resource","uri":"cas://webflow/{flowId}"},"argument":{"name":"flowId","value":"LOG"}}
                """));
            assertTrue(JsonPath.<List<String>>read(flows, "$.result.completion.values").contains("login"), flows);

            val applications = send(MCP_ADMIN, sessionId, jsonRpcRequest("completion/complete", """
                {"ref":{"type":"ref/prompt","name":"diagnoseLoginFailure"},"argument":{"name":"service","value":"%s"}}
                """.formatted(StringUtils.substringAfterLast(serviceUrl, "/"))));
            assertEquals(List.of(serviceUrl), JsonPath.read(applications, "$.result.completion.values"), applications);
            val usernames = send(MCP_ADMIN, sessionId, jsonRpcRequest("completion/complete", """
                {"ref":{"type":"ref/prompt","name":"diagnoseLoginFailure"},"argument":{"name":"username","value":"cas"}}
                """));
            assertEquals(List.of(), JsonPath.read(usernames, "$.result.completion.values"), usernames);
        }

        @Test
        void verifyPrompts() throws Throwable {
            mockMvc.perform(post(MCP_ENDPOINT)
                    .with(MCP_ADMIN)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                    .content(jsonRpcRequest("initialize", """
                        {"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"cas-tests","version":"1.0.0"}}
                        """)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.capabilities.prompts").exists());
            val sessionId = initialize(MCP_ADMIN);
            val prompts = send(MCP_ADMIN, sessionId, jsonRpcRequest("prompts/list", "{}"));
            assertTrue(JsonPath.<List<String>>read(prompts, "$.result.prompts[*].name").containsAll(List.of(
                CasMcpPrompts.DIAGNOSE_LOGIN_FAILURE, CasMcpPrompts.ONBOARD_SAML_SERVICE_PROVIDER, CasMcpPrompts.AUDIT_OIDC_CLIENT,
                CasMcpPrompts.ONBOARD_OIDC_CLIENT, CasMcpPrompts.RESPOND_TO_COMPROMISED_ACCOUNT, CasMcpPrompts.DEPLOYMENT_HEALTH_REVIEW)), prompts);

            val onboardClient = send(MCP_ADMIN, sessionId, jsonRpcRequest("prompts/get", """
                {"name":"onboardOidcClient","arguments":{"clientName":"Orders","redirectUris":"https://orders.example.org/callback"}}
                """));
            val onboardClientText = JsonPath.<String>read(onboardClient, "$.result.messages[0].content.text");
            assertTrue(onboardClientText.contains("https://orders.example.org/callback") && onboardClientText.contains("cas://oidc/discovery")
                && onboardClientText.contains("validateServiceDefinition"), onboardClientText);

            val compromised = send(MCP_ADMIN, sessionId, jsonRpcRequest("prompts/get", """
                {"name":"respondToCompromisedAccount","arguments":{"username":"casuser"}}
                """));
            val compromisedText = JsonPath.<String>read(compromised, "$.result.messages[0].content.text");
            assertTrue(compromisedText.contains("casuser") && compromisedText.contains("revokeAccountAccess"), compromisedText);

            val health = send(MCP_ADMIN, sessionId, jsonRpcRequest("prompts/get", """
                {"name":"deploymentHealthReview"}
                """));
            val healthText = JsonPath.<String>read(health, "$.result.messages[0].content.text");
            assertTrue(healthText.contains("lintServices") && healthText.contains("listJwksKeys"), healthText);
            assertTrue(casMcpAuditor.getOperations().stream().anyMatch(operation -> CasMcpPrompts.DEPLOYMENT_HEALTH_REVIEW.equals(operation.operation())
                && "mcpadmin".equals(operation.operator()) && operation.outcome() == CasMcpOperation.Outcome.SUCCESS));
            assertTrue(casMcpAuditor.getOperations().stream().anyMatch(operation -> CasMcpPrompts.RESPOND_TO_COMPROMISED_ACCOUNT.equals(operation.operation())
                && "casuser".equals(operation.arguments().get("username"))));

            val clientId = registerOidcClient(servicesManager, true);
            val completion = send(MCP_ADMIN, sessionId, jsonRpcRequest("completion/complete", """
                {"ref":{"type":"ref/prompt","name":"auditOidcClient"},"argument":{"name":"clientId","value":"%s"}}
                """.formatted(clientId.substring(0, clientId.length() - 4))));
            assertTrue(JsonPath.<List<String>>read(completion, "$.result.completion.values").contains(clientId), completion);

            val diagnose = send(MCP_ADMIN, sessionId, jsonRpcRequest("prompts/get", """
                {"name":"diagnoseLoginFailure","arguments":{"username":"casuser","service":"https://app.example.org"}}
                """));
            val diagnoseText = JsonPath.<String>read(diagnose, "$.result.messages[0].content.text");
            assertTrue(diagnoseText.contains("casuser") && diagnoseText.contains("https://app.example.org")
                && diagnoseText.contains("explainLogin"), diagnoseText);
            assertEquals("user", JsonPath.read(diagnose, "$.result.messages[0].role"), diagnose);

            val onboard = send(MCP_ADMIN, sessionId, jsonRpcRequest("prompts/get", """
                {"name":"onboardSamlServiceProvider","arguments":{"entityId":"https://sp.example.org"}}
                """));
            val onboardText = JsonPath.<String>read(onboard, "$.result.messages[0].content.text");
            assertTrue(onboardText.contains("https://sp.example.org") && onboardText.contains("resolveSamlMetadata"), onboardText);

            val audit = send(MCP_ADMIN, sessionId, jsonRpcRequest("prompts/get", """
                {"name":"auditOidcClient","arguments":{"clientId":"mcp-client"}}
                """));
            val auditText = JsonPath.<String>read(audit, "$.result.messages[0].content.text");
            assertTrue(auditText.contains("mcp-client") && auditText.contains("findOidcClient"), auditText);

            val userSession = initialize(MCP_OPERATOR_ONLY);
            val denied = mockMvc.perform(post(MCP_ENDPOINT)
                    .with(MCP_OPERATOR_ONLY)
                    .header(MCP_SESSION_ID, userSession)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                    .content(jsonRpcRequest("prompts/get", """
                        {"name":"auditOidcClient","arguments":{"clientId":"mcp-client"}}
                        """)))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
            assertFalse(denied.contains("findOidcClient"), denied);
        }

        @Test
        void verifyFindService() throws Throwable {
            val registeredService = RegisteredServiceTestUtils.getRegisteredService("https://mcp.example.org/" + UUID.randomUUID());
            servicesManager.save(registeredService);
            val sessionId = initialize(MCP_ADMIN);

            val response = send(MCP_ADMIN, sessionId,
                callToolRequest("findService", "{\"serviceId\":%s}".formatted(registeredService.getId())));
            assertFalse(isToolError(response), response);
            val text = JsonPath.<String>read(response, "$.result.content[0].text");
            assertTrue(text.contains(registeredService.getServiceId()), text);
            assertTrue(text.contains("\"@class\""), text);

            val missing = send(MCP_ADMIN, sessionId, callToolRequest("findService", "{\"serviceId\":-1}"));
            assertEquals("null", JsonPath.read(missing, "$.result.content[0].text"), missing);
        }

        @Test
        void verifyFindTicket() throws Throwable {
            val ticketId = new DefaultUniqueTicketIdGenerator().getNewTicketId(TicketGrantingTicket.PREFIX);
            val ticketGrantingTicket = new TicketGrantingTicketImpl(ticketId,
                CoreAuthenticationTestUtils.getAuthentication("casuser"), NeverExpiresExpirationPolicy.INSTANCE);
            ticketRegistry.addTicket(ticketGrantingTicket);
            val sessionId = initialize(MCP_ADMIN);

            val response = send(MCP_ADMIN, sessionId, callToolRequest("findTicket", "{\"ticketId\":\"%s\"}".formatted(ticketId)));
            assertFalse(isToolError(response), response);
            val text = JsonPath.<String>read(response, "$.result.content[0].text");
            assertEquals(ticketId, JsonPath.read(text, "$.ticketId"), text);
            assertEquals("casuser", JsonPath.read(text, "$.authentication.principal"), text);

            val missing = send(MCP_ADMIN, sessionId,
                callToolRequest("findTicket", "{\"ticketId\":\"%s\"}".formatted(UUID.randomUUID())));
            assertNotNull(JsonPath.read(JsonPath.<String>read(missing, "$.result.content[0].text"), "$.reason"), missing);
        }

        @Test
        void verifyFindPerson() throws Throwable {
            val username = "casuser-" + UUID.randomUUID();
            val response = send(MCP_ADMIN, initialize(MCP_ADMIN),
                callToolRequest("findPerson", "{\"username\":\"%s\"}".formatted(username)));
            assertFalse(isToolError(response), response);
            val text = JsonPath.<String>read(response, "$.result.content[0].text");
            assertTrue(text.contains(username), text);
            assertTrue(text.contains("casuser@apereo.org"), text);
        }

        @Test
        void verifyMatchService() throws Throwable {
            val serviceUrl = newServiceUrl();
            val registeredService = newRegisteredService(serviceUrl, Map.of(), new ReturnAllAttributeReleasePolicy());
            servicesManager.save(registeredService);
            val sessionId = initialize(MCP_ADMIN);

            val response = send(MCP_ADMIN, sessionId,
                callToolRequest("matchService", "{\"service\":\"%s/app?param=1\"}".formatted(serviceUrl)));
            assertFalse(isToolError(response), response);
            val definition = JsonPath.<String>read(response, "$.result.content[0].text");
            assertEquals(registeredService.getId(), JsonPath.<Number>read(definition, "$.id").longValue(), definition);

            val missing = send(MCP_ADMIN, sessionId,
                callToolRequest("matchService", "{\"service\":\"%s\"}".formatted("https://unknown.example.net/" + UUID.randomUUID())));
            assertEquals("null", JsonPath.read(missing, "$.result.content[0].text"), missing);
        }

        @Test
        void verifyFindSessions() throws Throwable {
            val username = "casuser-" + UUID.randomUUID();
            val ticketId = new DefaultUniqueTicketIdGenerator().getNewTicketId(TicketGrantingTicket.PREFIX);
            ticketRegistry.addTicket(new TicketGrantingTicketImpl(ticketId,
                CoreAuthenticationTestUtils.getAuthentication(username), NeverExpiresExpirationPolicy.INSTANCE));

            val response = send(MCP_ADMIN, initialize(MCP_ADMIN),
                callToolRequest("findSessions", "{\"username\":\"%s\"}".formatted(username)));
            assertFalse(isToolError(response), response);
            val sessions = JsonPath.<String>read(response, "$.result.content[0].text");
            assertEquals(1, JsonPath.<Number>read(sessions, "$.count").intValue(), sessions);
            assertEquals(List.of(CasMcpSessionReferences.of(ticketId)), JsonPath.read(sessions, "$.sessions[*].sessionReference"), sessions);
            assertFalse(sessions.contains(ticketId), sessions);
        }

        @Test
        void verifyEvaluateAccess() throws Throwable {
            val allowedUrl = newServiceUrl();
            servicesManager.save(newRegisteredService(allowedUrl,
                Map.of("mail", Set.of("casuser@apereo.org")), new ReturnAllAttributeReleasePolicy()));
            val deniedUrl = newServiceUrl();
            servicesManager.save(newRegisteredService(deniedUrl,
                Map.of("mail", Set.of("someone-else@apereo.org")), new ReturnAllAttributeReleasePolicy()));
            val sessionId = initialize(MCP_ADMIN);

            val allowed = toolResult(sessionId, "evaluateAccess", allowedUrl);
            assertTrue(JsonPath.<Boolean>read(allowed, "$.accessAllowed"), allowed);

            val denied = toolResult(sessionId, "evaluateAccess", deniedUrl);
            assertFalse(JsonPath.<Boolean>read(denied, "$.accessAllowed"), denied);
            assertFalse(JsonPath.<String>read(denied, "$.reason").isBlank(), denied);

            val unregistered = toolResult(sessionId, "evaluateAccess", "https://unknown.example.net/" + UUID.randomUUID());
            assertFalse(JsonPath.<Boolean>read(unregistered, "$.accessAllowed"), unregistered);
            assertTrue(JsonPath.<String>read(unregistered, "$.reason").startsWith("No registered service"), unregistered);
        }

        @Test
        void verifyPreviewAttributeRelease() throws Throwable {
            val releaseAllUrl = newServiceUrl();
            servicesManager.save(newRegisteredService(releaseAllUrl, Map.of(), new ReturnAllAttributeReleasePolicy()));
            val releaseNoneUrl = newServiceUrl();
            servicesManager.save(newRegisteredService(releaseNoneUrl, Map.of(), new ReturnAllowedAttributeReleasePolicy(List.of("cn"))));
            val sessionId = initialize(MCP_ADMIN);

            val releaseAll = toolResult(sessionId, "previewAttributeRelease", releaseAllUrl);
            assertEquals("casuser", JsonPath.read(releaseAll, "$.releasedUsername"), releaseAll);
            assertEquals(List.of("casuser@apereo.org"), JsonPath.read(releaseAll, "$.releasedAttributes.mail"), releaseAll);

            val releaseNone = toolResult(sessionId, "previewAttributeRelease", releaseNoneUrl);
            assertFalse(JsonPath.<Map<String, Object>>read(releaseNone, "$.releasedAttributes").containsKey("mail"), releaseNone);
        }

        @Test
        void verifySearchServices() throws Throwable {
            val marker = "search-" + UUID.randomUUID();
            val registeredService = newRegisteredService("https://" + marker + ".example.org", Map.of(), new ReturnAllAttributeReleasePolicy());
            servicesManager.save(registeredService);
            val response = send(MCP_ADMIN, initialize(MCP_ADMIN), callToolRequest("searchServices", "{\"query\":\"%s\"}".formatted(marker)));
            assertFalse(isToolError(response), response);
            val result = JsonPath.<String>read(response, "$.result.content[0].text");
            assertEquals(1, JsonPath.<Number>read(result, "$.count").intValue(), result);
            assertEquals(registeredService.getId(), JsonPath.<Number>read(result, "$.services[0].id").longValue(), result);
        }

        @Test
        void verifyFindSessionsWithAttribute() throws Throwable {
            val department = "department-" + UUID.randomUUID();
            val username = "casuser-" + UUID.randomUUID();
            val ticketId = new DefaultUniqueTicketIdGenerator().getNewTicketId(TicketGrantingTicket.PREFIX);
            ticketRegistry.addTicket(new TicketGrantingTicketImpl(ticketId,
                CoreAuthenticationTestUtils.getAuthentication(username, Map.<String, List<Object>>of("department", List.of(department))),
                NeverExpiresExpirationPolicy.INSTANCE));
            val response = send(MCP_ADMIN, initialize(MCP_ADMIN), callToolRequest("findSessionsWithAttribute",
                "{\"attributeName\":\"department\",\"attributeValue\":\"%s\"}".formatted(department)));
            assertFalse(isToolError(response), response);
            val result = JsonPath.<String>read(response, "$.result.content[0].text");
            assertEquals(List.of(CasMcpSessionReferences.of(ticketId)), JsonPath.read(result, "$.sessions[*].sessionReference"), result);
            assertFalse(result.contains(ticketId), result);
            assertEquals(List.of(username), JsonPath.read(result, "$.sessions[*].principal"), result);
        }

        @Test
        void verifyFindAuthenticationEvents() throws Throwable {
            val username = "casuser-" + UUID.randomUUID();
            val event = new CasEvent();
            event.setType("org.apereo.cas.support.events.ticket.CasTicketGrantingTicketCreatedEvent");
            event.setPrincipalId(username);
            event.setCreationTime(Instant.now(Clock.systemUTC()));
            event.putClientIpAddress("192.0.2.10");
            event.putGeoAddress("Paris");
            event.putDeviceFingerprint("secret-device-fingerprint");
            casEventRepository.save(event);
            val sessionId = initialize(MCP_ADMIN);

            val response = send(MCP_ADMIN, sessionId,
                callToolRequest("findAuthenticationEvents", "{\"username\":\"%s\"}".formatted(username)));
            assertFalse(isToolError(response), response);
            val result = JsonPath.<String>read(response, "$.result.content[0].text");
            assertEquals(List.of("CasTicketGrantingTicketCreatedEvent"), JsonPath.read(result, "$.events[*].type"), result);
            assertEquals("Paris", JsonPath.read(result, "$.events[0].geoAddress"), result);
            assertFalse(result.contains("secret-device-fingerprint"), result);
        }

        @Test
        void verifyPreviewInterrupt() throws Throwable {
            val serviceUrl = newServiceUrl();
            servicesManager.save(newRegisteredService(serviceUrl, Map.of(), new ReturnAllAttributeReleasePolicy()));
            val username = "interrupted-" + UUID.randomUUID();
            val sessionId = initialize(MCP_ADMIN);
            val response = send(MCP_ADMIN, sessionId, callToolRequest("previewInterrupt",
                "{\"username\":\"%s\",\"service\":\"%s\"}".formatted(username, serviceUrl)));
            assertFalse(isToolError(response), response);
            val result = JsonPath.<String>read(response, "$.result.content[0].text");
            assertEquals("Accept the terms of %s as %s".formatted(serviceUrl, username), JsonPath.read(result, "$.interrupt.message"), result);
            assertEquals(List.of("FAILED", "INTERRUPT"), JsonPath.read(result, "$.inquirers[*].outcome"), result);
            val definition = send(MCP_ADMIN, sessionId, jsonRpcRequest("tools/list", "{}"));
            assertEquals(List.of(true), JsonPath.read(definition, "$.result.tools[?(@.name == 'previewInterrupt')].annotations.openWorldHint"));
        }

        @Test
        void verifySettingResource() throws Throwable {
            mockMvc.perform(post(MCP_ENDPOINT)
                    .with(MCP_ADMIN)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                    .content(jsonRpcRequest("initialize", """
                        {"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"cas-tests","version":"1.0.0"}}
                        """)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.capabilities.resources").exists());
            val sessionId = initialize(MCP_ADMIN);
            val templates = send(MCP_ADMIN, sessionId, jsonRpcRequest("resources/templates/list", "{}"));
            assertEquals(Set.of("cas://settings/{name}", "cas://services/{id}", "cas://service-history/{id}", "cas://webflow/{flowId}"),
                Set.copyOf(JsonPath.<List<String>>read(templates, "$.result.resourceTemplates[*].uriTemplate")), templates);
            assertEquals(Set.of("application/json"), Set.copyOf(JsonPath.read(templates, "$.result.resourceTemplates[*].mimeType")), templates);

            val known = send(MCP_ADMIN, sessionId, jsonRpcRequest("resources/read", "{\"uri\":\"cas://settings/cas.server.name\"}"));
            assertEquals("cas://settings/cas.server.name", JsonPath.read(known, "$.result.contents[0].uri"), known);
            val setting = JsonPath.<String>read(known, "$.result.contents[0].text");
            assertEquals("cas-server-core", JsonPath.read(setting, "$.setting.module"), setting);
            assertEquals(Boolean.TRUE, JsonPath.read(setting, "$.setting.required"), setting);
            assertEquals("https://cas.example.org:8443", JsonPath.read(setting, "$.setting.defaultValue"), setting);
            assertEquals(Boolean.FALSE, JsonPath.read(setting, "$.defined"), setting);

            val defined = send(MCP_ADMIN, sessionId, jsonRpcRequest("resources/read", "{\"uri\":\"cas://settings/spring.ai.mcp.server.name\"}"));
            val definedSetting = JsonPath.<String>read(defined, "$.result.contents[0].text");
            assertEquals(Boolean.TRUE, JsonPath.read(definedSetting, "$.defined"), definedSetting);
            assertFalse(definedSetting.contains("Apereo CAS MCP Server"), definedSetting);

            val resources = send(MCP_ADMIN, sessionId, jsonRpcRequest("resources/list", "{}"));
            assertTrue(JsonPath.<List<String>>read(resources, "$.result.resources[*].uri").containsAll(
                List.of("cas://oidc/discovery", "cas://oidc/jwks", "cas://saml/idp-metadata", "cas://mfa/providers", "cas://health")), resources);
            val providers = send(MCP_ADMIN, sessionId, jsonRpcRequest("resources/read", "{\"uri\":\"cas://mfa/providers\"}"));
            val providerList = JsonPath.<String>read(providers, "$.result.contents[0].text");
            assertTrue(JsonPath.<List<String>>read(providerList, "$.providers[*].id").contains("mfa-dummy"), providerList);
            val health = send(MCP_ADMIN, sessionId, jsonRpcRequest("resources/read", "{\"uri\":\"cas://health\"}"));
            val healthText = JsonPath.<String>read(health, "$.result.contents[0].text");
            assertNotNull(JsonPath.read(healthText, "$.components"), healthText);
            assertNotNull(JsonPath.read(healthText, "$.failing"), healthText);
            val flow = send(MCP_ADMIN, sessionId, jsonRpcRequest("resources/read", "{\"uri\":\"cas://webflow/login\"}"));
            val flowText = JsonPath.<String>read(flow, "$.result.contents[0].text");
            assertEquals("login", JsonPath.read(flowText, "$.flowId"), flowText);
            assertTrue(JsonPath.<Integer>read(flowText, "$.stateCount") > 0 || flowText.contains("\"reason\""), flowText);
            val history = send(MCP_ADMIN, sessionId, jsonRpcRequest("resources/read", "{\"uri\":\"cas://service-history/not-a-number\"}"));
            val historyText = JsonPath.<String>read(history, "$.result.contents[0].text");
            assertEquals("A registered service id is a number", JsonPath.read(historyText, "$.reason"), historyText);
            val discovery = send(MCP_ADMIN, sessionId, jsonRpcRequest("resources/read", "{\"uri\":\"cas://oidc/discovery\"}"));
            assertEquals(McpFederationTestConfiguration.OIDC_ISSUER,
                JsonPath.read(JsonPath.<String>read(discovery, "$.result.contents[0].text"), "$.issuer"), discovery);

            val unknown = send(MCP_ADMIN, sessionId, jsonRpcRequest("resources/read", "{\"uri\":\"cas://settings/cas.unknown.setting\"}"));
            val unknownSetting = JsonPath.<String>read(unknown, "$.result.contents[0].text");
            assertEquals("No setting is named cas.unknown.setting", JsonPath.read(unknownSetting, "$.reason"), unknownSetting);
        }

        @Test
        void verifyFindAuditRecords() throws Throwable {
            val username = "casuser-" + UUID.randomUUID();
            val clientInfo = new ClientInfo("192.0.2.10", "192.0.2.1", "Firefox", "Earth");
            auditTrailManager.record(new AuditActionContext(username, "https://app.example.org",
                "AUTHENTICATION_FAILED", "CAS", LocalDateTime.now(Clock.systemUTC()).minusHours(1), clientInfo));
            auditTrailManager.record(new AuditActionContext(username, "https://app.example.org",
                "AUTHENTICATION_SUCCESS", "CAS", LocalDateTime.now(Clock.systemUTC()), clientInfo));
            auditTrailManager.record(new AuditActionContext(username, "https://app.example.org",
                "AUTHENTICATION_SUCCESS", "CAS", LocalDateTime.now(Clock.systemUTC()).minusDays(30), clientInfo));
            val sessionId = initialize(MCP_ADMIN);

            val all = send(MCP_ADMIN, sessionId, callToolRequest("findAuditRecords", "{\"username\":\"%s\"}".formatted(username)));
            assertFalse(isToolError(all), all);
            val records = JsonPath.<String>read(all, "$.result.content[0].text");
            assertEquals(List.of("AUTHENTICATION_SUCCESS", "AUTHENTICATION_FAILED"), JsonPath.read(records, "$.records[*].action"), records);
            assertEquals("192.0.2.10", JsonPath.read(records, "$.records[0].clientIpAddress"), records);

            val failures = send(MCP_ADMIN, sessionId, callToolRequest("findAuditRecords",
                "{\"username\":\"%s\",\"days\":60,\"action\":\"failed\"}".formatted(username)));
            val failed = JsonPath.<String>read(failures, "$.result.content[0].text");
            assertEquals(List.of("AUTHENTICATION_FAILED"), JsonPath.read(failed, "$.records[*].action"), failed);
        }

        @Test
        void verifyFindConsentDecisions() throws Throwable {
            val username = "casuser-" + UUID.randomUUID();
            val serviceUrl = newServiceUrl();
            val decision = consentDecisionBuilder.build(RegisteredServiceTestUtils.getService(serviceUrl),
                newRegisteredService(serviceUrl, Map.of(), new ReturnAllAttributeReleasePolicy()),
                username, Map.of("mail", List.of("casuser@apereo.org"), "cn", List.of("CAS")));
            consentRepository.storeConsentDecision(decision);

            val response = send(MCP_ADMIN, initialize(MCP_ADMIN),
                callToolRequest("findConsentDecisions", "{\"username\":\"%s\"}".formatted(username)));
            assertFalse(isToolError(response), response);
            val result = JsonPath.<String>read(response, "$.result.content[0].text");
            assertEquals(1, JsonPath.<Number>read(result, "$.count").intValue(), result);
            assertEquals(serviceUrl, JsonPath.read(result, "$.decisions[0].service"), result);
            assertEquals(List.of("cn", "mail"), JsonPath.read(result, "$.decisions[0].attributes"), result);
            assertFalse(result.contains("casuser@apereo.org"), result);
        }

        @Test
        void verifyMultifactorProviders() throws Throwable {
            val response = send(MCP_ADMIN, initialize(MCP_ADMIN), callToolRequest("listMultifactorProviders", "{}"));
            assertFalse(isToolError(response), response);
            val result = JsonPath.<String>read(response, "$.result.content[0].text");
            assertTrue(JsonPath.<List<String>>read(result, "$.providers[*].id").contains(TestMultifactorAuthenticationProvider.ID), result);
        }

        @Test
        void verifyEvaluateMultifactorTriggers() throws Throwable {
            val mfaUrl = newServiceUrl();
            val mfaService = newRegisteredService(mfaUrl, Map.of(), new ReturnAllAttributeReleasePolicy());
            val policy = new DefaultRegisteredServiceMultifactorPolicy();
            policy.setMultifactorAuthenticationProviders(Set.of(TestMultifactorAuthenticationProvider.ID));
            mfaService.setMultifactorAuthenticationPolicy(policy);
            servicesManager.save(mfaService);

            val bypassUrl = newServiceUrl();
            val bypassService = newRegisteredService(bypassUrl, Map.of(), new ReturnAllAttributeReleasePolicy());
            val bypassPolicy = new DefaultRegisteredServiceMultifactorPolicy();
            bypassPolicy.setMultifactorAuthenticationProviders(Set.of(TestMultifactorAuthenticationProvider.ID));
            bypassPolicy.setBypassEnabled(true);
            bypassService.setMultifactorAuthenticationPolicy(bypassPolicy);
            servicesManager.save(bypassService);

            val plainUrl = newServiceUrl();
            servicesManager.save(newRegisteredService(plainUrl, Map.of(), new ReturnAllAttributeReleasePolicy()));
            val sessionId = initialize(MCP_ADMIN);

            val required = toolResult(sessionId, "evaluateMultifactorTriggers", mfaUrl);
            assertEquals(TestMultifactorAuthenticationProvider.ID, JsonPath.read(required, "$.provider.id"), required);
            assertEquals(List.of("ACTIVATED"), JsonPath.read(required, "$.triggers[?(@.outcome == 'ACTIVATED')].outcome"), required);

            val bypassed = toolResult(sessionId, "evaluateMultifactorTriggers", bypassUrl);
            assertTrue(JsonPath.<Boolean>read(bypassed, "$.bypassedByService"), bypassed);
            assertFalse(JsonPath.<Map<String, Object>>read(bypassed, "$").containsKey("provider"), bypassed);

            val notRequired = toolResult(sessionId, "evaluateMultifactorTriggers", plainUrl);
            assertFalse(JsonPath.<Map<String, Object>>read(notRequired, "$").containsKey("provider"), notRequired);
            assertTrue(JsonPath.<List<String>>read(notRequired, "$.triggers[*].outcome").stream()
                .noneMatch("ACTIVATED"::equals), notRequired);
            assertNull(JsonPath.read(notRequired, "$.client.clientIpAddress"), notRequired);

            val adaptive = send(MCP_ADMIN, sessionId, callToolRequest("evaluateMultifactorTriggers",
                "{\"username\":\"casuser\",\"service\":\"%s\",\"clientIpAddress\":\"198.51.100.7\"}".formatted(plainUrl)));
            assertFalse(isToolError(adaptive), adaptive);
            val adaptiveResult = JsonPath.<String>read(adaptive, "$.result.content[0].text");
            assertEquals(TestMultifactorAuthenticationProvider.ID, JsonPath.read(adaptiveResult, "$.provider.id"), adaptiveResult);
            assertEquals("198.51.100.7", JsonPath.read(adaptiveResult, "$.client.clientIpAddress"), adaptiveResult);
        }

        @Test
        void verifyPreviewLogout() throws Throwable {
            val backChannelUrl = newServiceUrl();
            servicesManager.save(newRegisteredService(backChannelUrl, Map.of(), new ReturnAllAttributeReleasePolicy()));
            val silentUrl = newServiceUrl();
            val silentService = newRegisteredService(silentUrl, Map.of(), new ReturnAllAttributeReleasePolicy());
            silentService.setLogoutType(RegisteredServiceLogoutType.NONE);
            servicesManager.save(silentService);

            val ticketId = new DefaultUniqueTicketIdGenerator().getNewTicketId(TicketGrantingTicket.PREFIX);
            val ticketGrantingTicket = new TicketGrantingTicketImpl(ticketId,
                CoreAuthenticationTestUtils.getAuthentication("casuser-" + UUID.randomUUID()), NeverExpiresExpirationPolicy.INSTANCE);
            ticketGrantingTicket.getServices().put("ST-1-" + UUID.randomUUID(), RegisteredServiceTestUtils.getService(backChannelUrl));
            ticketGrantingTicket.getServices().put("ST-2-" + UUID.randomUUID(), RegisteredServiceTestUtils.getService(silentUrl));
            ticketGrantingTicket.getServices().put("ST-3-" + UUID.randomUUID(),
                RegisteredServiceTestUtils.getService("https://unknown.example.net/" + UUID.randomUUID()));
            ticketRegistry.addTicket(ticketGrantingTicket);
            val sessionId = initialize(MCP_ADMIN);

            val response = send(MCP_ADMIN, sessionId, callToolRequest("previewLogout", "{\"ticketId\":\"%s\"}".formatted(ticketId)));
            assertFalse(isToolError(response), response);
            val result = JsonPath.<String>read(response, "$.result.content[0].text");
            assertEquals(3, JsonPath.<Number>read(result, "$.count").intValue(), result);
            assertEquals(List.of(true), JsonPath.read(result, "$.applications[?(@.service == '%s')].notified".formatted(backChannelUrl)), result);
            assertEquals(List.of(false), JsonPath.read(result, "$.applications[?(@.service == '%s')].notified".formatted(silentUrl)), result);
            assertEquals(2, JsonPath.<List<Boolean>>read(result, "$.applications[?(@.notified == false)].notified").size(), result);

            val missing = send(MCP_ADMIN, sessionId, callToolRequest("previewLogout", "{\"ticketId\":\"TGT-unknown\"}"));
            assertTrue(JsonPath.<String>read(JsonPath.<String>read(missing, "$.result.content[0].text"), "$.reason")
                .startsWith("No active single sign-on session"), missing);
        }

        @Test
        void verifyRegistryStatistics() throws Throwable {
            servicesManager.save(newRegisteredService(newServiceUrl(), Map.of(), new ReturnAllAttributeReleasePolicy()));
            ticketRegistry.addTicket(new TicketGrantingTicketImpl(new DefaultUniqueTicketIdGenerator().getNewTicketId(TicketGrantingTicket.PREFIX),
                CoreAuthenticationTestUtils.getAuthentication("casuser-" + UUID.randomUUID()), NeverExpiresExpirationPolicy.INSTANCE));
            val response = send(MCP_ADMIN, initialize(MCP_ADMIN), callToolRequest("getRegistryStatistics", "{}"));
            assertFalse(isToolError(response), response);
            val result = JsonPath.<String>read(response, "$.result.content[0].text");
            assertTrue(JsonPath.<Number>read(result, "$.registeredServices").longValue() >= 1, result);
            assertTrue(JsonPath.<Number>read(result, "$.singleSignOnSessions").longValue() >= 1, result);
            assertTrue(JsonPath.<Number>read(result, "$.tickets").longValue() >= 1, result);
        }

        @Test
        void verifyFindTenant() throws Throwable {
            val tenant = new TenantDefinition();
            tenant.setId("tenant-" + UUID.randomUUID());
            tenant.setDescription("MCP tenant");
            tenant.setProperties(Map.<String, Object>of("cas.tgc.crypto.signing.key", "super-secret-signing-key"));
            tenantsManager.save(tenant);
            val sessionId = initialize(MCP_ADMIN);

            val found = send(MCP_ADMIN, sessionId, callToolRequest("findTenant", "{\"tenantId\":\"%s\"}".formatted(tenant.getId())));
            assertFalse(isToolError(found), found);
            val result = JsonPath.<String>read(found, "$.result.content[0].text");
            assertEquals("MCP tenant", JsonPath.read(result, "$.tenant.description"), result);
            assertEquals(List.of("cas.tgc.crypto.signing.key"), JsonPath.read(result, "$.tenant.overriddenSettings"), result);
            assertFalse(result.contains("super-secret-signing-key"), result);

            val missing = send(MCP_ADMIN, sessionId, callToolRequest("findTenant", "{\"tenantId\":\"unknown-tenant\"}"));
            val unknown = JsonPath.<String>read(missing, "$.result.content[0].text");
            assertTrue(JsonPath.<List<String>>read(unknown, "$.knownTenants").contains(tenant.getId()), unknown);
        }

        /**
         * The tenant of a request is set on a copy of the client information of the thread, which is restored afterwards:
         * threads inherit the client information of the thread that started them, so changing it in place would move the
         * requests of other threads into the tenant.
         */
        @Test
        void verifyTenantLeavesClientInfoOfThreadUntouched() throws Throwable {
            val tenant = newTenant(tenantsManager, Map.of());
            val filter = new CasMcpTenantFilter(PathPatternRequestMatcher.withDefaults().matcher(MCP_ENDPOINT),
                providerOf(TenantsManager.class, tenantsManager), new StaticListableBeanFactory().getBeanProvider(CasMcpAuditor.class));
            val previousClientInfo = ClientInfoHolder.getClientInfo();
            val shared = ClientInfo.empty();
            ClientInfoHolder.setClientInfo(shared);
            try {
                val request = new MockHttpServletRequest(HttpMethod.POST.name(), MCP_ENDPOINT);
                request.addHeader("X-Tenant-Id", tenant.getId());
                val seen = new AtomicReference<String>();
                filter.doFilter(request, new MockHttpServletResponse(), (_, _) -> seen.set(CasMcpTenants.currentTenant()));
                assertEquals(tenant.getId(), seen.get());
                assertSame(shared, ClientInfoHolder.getClientInfo());
                assertNull(shared.getTenant());
            } finally {
                ClientInfoHolder.setClientInfo(previousClientInfo);
                tenantsManager.delete(tenant.getId());
            }
        }

        /**
         * A request names its tenant with the tenant header: an unknown tenant is refused, the tools only see the records
         * of the tenant, and the session belongs to the tenant it was started in.
         */
        @Test
        void verifyRequestsActWithinTenant() throws Throwable {
            val tenant = newTenant(tenantsManager, Map.of());
            val other = newTenant(tenantsManager, Map.of());
            mockMvc.perform(post(MCP_ENDPOINT)
                    .with(inTenant(MCP_ADMIN, "unknown-" + UUID.randomUUID()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                    .content(jsonRpcRequest("initialize", "{}")))
                .andExpect(status().isBadRequest());

            val username = "tenantuser-" + UUID.randomUUID();
            for (val tenantId : Arrays.asList(tenant.getId(), null)) {
                val authentication = CoreAuthenticationTestUtils.getAuthentication(username);
                val ticket = new TicketGrantingTicketImpl(new DefaultUniqueTicketIdGenerator().getNewTicketId(TicketGrantingTicket.PREFIX),
                    authentication, NeverExpiresExpirationPolicy.INSTANCE);
                ticket.setTenantId(tenantId);
                ticketRegistry.addTicket(ticket);
            }
            val administrator = inTenant(MCP_ADMIN, tenant.getId());
            val sessionId = initialize(administrator);
            val withinTenant = send(administrator, sessionId, callToolRequest("findSessions", "{\"username\":\"%s\"}".formatted(username)));
            assertEquals(1, JsonPath.<Number>read(withinTenant, "$.result.structuredContent.count").intValue(), withinTenant);
            val everywhere = send(MCP_ADMIN, initialize(MCP_ADMIN), callToolRequest("findSessions", "{\"username\":\"%s\"}".formatted(username)));
            assertEquals(2, JsonPath.<Number>read(everywhere, "$.result.structuredContent.count").intValue(), everywhere);

            val lookup = send(administrator, sessionId, callToolRequest("findTenant", "{\"tenantId\":\"%s\"}".formatted(other.getId())));
            val result = JsonPath.<String>read(lookup, "$.result.content[0].text");
            assertEquals(List.of(tenant.getId()), JsonPath.read(result, "$.knownTenants"), result);

            assertTrue(casMcpSessionsEndpoint.sessions().stream()
                .anyMatch(session -> tenant.getId().equals(session.tenant()) && session.reference().equals(CasMcpSessionRegistry.referenceOf(sessionId))));
            for (val elsewhere : List.of(inTenant(MCP_ADMIN, other.getId()), MCP_ADMIN)) {
                mockMvc.perform(post(MCP_ENDPOINT)
                        .with(elsewhere)
                        .header(MCP_SESSION_ID, sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                        .content(jsonRpcRequest("tools/list", "{}")))
                    .andExpect(status().isNotFound());
            }
        }

        private String toolResult(final String sessionId, final String tool, final String serviceUrl) throws Exception {
            val response = send(MCP_ADMIN, sessionId,
                callToolRequest(tool, "{\"username\":\"casuser\",\"service\":\"%s\"}".formatted(serviceUrl)));
            assertFalse(isToolError(response), response);
            return JsonPath.read(response, "$.result.content[0].text");
        }

        /**
         * A user without an MCP role cannot start a session; one whose role does not cover a tool, such as an operator
         * who is not an administrator, is listed none of them and is refused each call.
         */
        @Test
        void verifyToolsRequireRole() throws Throwable {
            mockMvc.perform(post(MCP_ENDPOINT)
                    .with(CAS_USER)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                    .content(jsonRpcRequest("initialize", "{}")))
                .andExpect(status().isForbidden());
            val sessionId = initialize(MCP_OPERATOR_ONLY);
            assertTrue(listTools(MCP_OPERATOR_ONLY).isEmpty());
            val calls = List.of(
                callToolRequest("findService", "{\"serviceId\":1}"),
                callToolRequest("matchService", "{\"service\":\"https://mcp.example.org\"}"),
                callToolRequest("findTicket", "{\"ticketId\":\"TGT-1\"}"),
                callToolRequest("findSessions", "{\"username\":\"casuser\"}"),
                callToolRequest("findPerson", "{\"username\":\"casuser\"}"),
                callToolRequest("evaluateAccess", "{\"username\":\"casuser\",\"service\":\"https://mcp.example.org\"}"),
                callToolRequest("previewAttributeRelease", "{\"username\":\"casuser\",\"service\":\"https://mcp.example.org\"}"),
                callToolRequest("searchServices", "{\"query\":\"mcp\"}"),
                callToolRequest("findSessionsWithAttribute", "{\"attributeName\":\"mail\",\"attributeValue\":\"casuser@apereo.org\"}"),
                callToolRequest("findAuditRecords", "{\"username\":\"casuser\"}"),
                callToolRequest("findConsentDecisions", "{\"username\":\"casuser\"}"),
                callToolRequest("listMultifactorProviders", "{}"),
                callToolRequest("evaluateMultifactorTriggers", "{\"username\":\"casuser\",\"service\":\"https://mcp.example.org\"}"),
                callToolRequest("previewLogout", "{\"ticketId\":\"TGT-1\"}"),
                callToolRequest("getRegistryStatistics", "{}"),
                callToolRequest("findTenant", "{\"tenantId\":\"unknown\"}"),
                callToolRequest("findAuthenticationEvents", "{\"username\":\"casuser\"}"),
                callToolRequest("findTrustedDevices", "{\"username\":\"casuser\"}"),
                callToolRequest("findSurrogateAccounts", "{\"username\":\"casuser\"}"),
                callToolRequest("findOneTimeTokenAccounts", "{\"username\":\"casuser\"}"),
                callToolRequest("findWebAuthnDevices", "{\"username\":\"casuser\"}"),
                callToolRequest("findPasswordlessAccount", "{\"username\":\"casuser\"}"),
                callToolRequest("listIdentityProviders", "{}"),
                callToolRequest("findAuthorizableResources", "{\"namespace\":\"API\"}"),
                callToolRequest("searchSettings", "{\"query\":\"server\"}"),
                callToolRequest("previewInterrupt", "{\"username\":\"casuser\",\"service\":\"https://mcp.example.org\"}"),
                callToolRequest("evaluateAuthenticationRisk",
                    "{\"username\":\"casuser\",\"service\":\"https://mcp.example.org\",\"clientIpAddress\":\"192.0.2.10\",\"userAgent\":\"Firefox\"}"),
                callToolRequest("describeDeployment", "{}"),
                callToolRequest("findThrottledLogins", "{}"),
                callToolRequest("findAttributeSources", "{\"username\":\"casuser\"}"),
                callToolRequest("findAttributeDefinitions", "{}"),
                callToolRequest("validateServiceDefinition", "{\"definition\":\"{}\"}"),
                callToolRequest("explainLogin", "{\"username\":\"casuser\",\"service\":\"https://mcp.example.org\"}"),
                callToolRequest("explainExpiration", "{}"),
                callToolRequest("describeLoginFlow", "{}"),
                callToolRequest("previewValidationResponse", "{\"username\":\"casuser\",\"service\":\"https://mcp.example.org\"}"),
                callToolRequest("geolocateAddress", "{\"address\":\"192.0.2.10\"}"),
                callToolRequest("findOAuthTokens", "{\"username\":\"casuser\"}"),
                callToolRequest("findServiceHistory", "{\"serviceId\":1}"),
                callToolRequest("diffServiceVersions", "{\"serviceId\":1,\"fromVersion\":\"1.0\"}"),
                callToolRequest("findAccountStatus", "{\"username\":\"casuser\"}"),
                callToolRequest("inspectCertificate", "{\"certificate\":\"none\"}"),
                callToolRequest("decodeJwtTicket", "{\"token\":\"none\",\"service\":\"https://mcp.example.org\"}"),
                callToolRequest("checkAuthorization", "{\"username\":\"casuser\",\"resourceType\":\"document\",\"action\":\"can_read\"}"),
                callToolRequest("resolveOidcTrustChain", "{\"entityId\":\"https://rp.example.org\"}"),
                callToolRequest("findVerifiableCredentialStatus", "{\"username\":\"casuser\"}"),
                callToolRequest("findGroupMemberships", "{\"username\":\"casuser\"}"));
            for (val call : calls) {
                val response = send(MCP_OPERATOR_ONLY, sessionId, call);
                assertTrue(isToolError(response), response);
            }
        }
    }
    
    @Nested
    @SpringBootTest(classes = BaseCasMcpTests.SharedTestConfiguration.class,
        properties = {
            "cas.server.prefix=https://cas.example.org/cas",
            "cas.mcp.oauth.required-attributes.mail=casuser@apereo.org"
        },
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
    @TestPropertySource(properties = "cas.authn.throttle.failure.threshold=-1")
    class OAuthTests extends BaseCasMcpTests {
        private static final String RESOURCE = "https://cas.example.org/cas/mcp";

        private static final String RESOURCE_METADATA = "https://cas.example.org/cas/.well-known/oauth-protected-resource/mcp";

        @Autowired
        @Qualifier(ServicesManager.BEAN_NAME)
        private ServicesManager servicesManager;

        @Autowired
        @Qualifier(TicketRegistry.BEAN_NAME)
        private TicketRegistry ticketRegistry;

        @Autowired
        @Qualifier("casMcpAuditor")
        private RecordingCasMcpAuditor casMcpAuditor;

        @Autowired
        @Qualifier(TenantsManager.BEAN_NAME)
        private TenantsManager tenantsManager;

        @Autowired
        @Qualifier(PrincipalResolver.BEAN_NAME_PRINCIPAL_RESOLVER)
        private PrincipalResolver principalResolver;

        @Autowired
        private CasConfigurationProperties casProperties;

        @Test
        void verifyAdministratorToken() throws Throwable {
            val clientId = registerOidcClient(servicesManager, true);
            val token = bearer(newAccessToken(ticketRegistry, clientId, Set.of("openid", "mcp:read"), Set.of(RESOURCE), Map.of(), Map.of()));
            val username = "agent-" + UUID.randomUUID();
            val response = send(token, initialize(token), callToolRequest("findPerson", "{\"username\":\"%s\"}".formatted(username)));
            assertFalse(isToolError(response), response);
            val operation = casMcpAuditor.getOperations()
                .stream()
                .filter(entry -> username.equals(entry.arguments().get("username")))
                .findFirst()
                .orElseThrow();
            assertEquals(CasMcpOperation.Outcome.SUCCESS, operation.outcome());
            assertEquals(clientId, operation.client());
            assertTrue(operation.operator().startsWith("agent-principal-"), operation::toString);
        }

        @Test
        void verifyResourceSchemeAndHostIgnoreCase() throws Throwable {
            val clientId = registerOidcClient(servicesManager, true);
            val token = bearer(newAccessToken(ticketRegistry, clientId, Set.of("mcp:read"), Set.of("HTTPS://CAS.Example.org/cas/mcp"),
                Map.of("memberOf", List.of("mcp-operators")), Map.of()));
            assertNotNull(initialize(token));
        }

        @Test
        void verifyInsufficientScope() throws Throwable {
            val clientId = registerOidcClient(servicesManager, true);
            val token = newAccessToken(ticketRegistry, clientId, Set.of("openid"), Set.of(RESOURCE),
                Map.of("memberOf", List.of("mcp-admins")), Map.of());
            mockMvc.perform(post(MCP_ENDPOINT)
                    .with(bearer(token))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                    .content(jsonRpcRequest("initialize", "{}")))
                .andExpect(status().isForbidden())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE,
                    "Bearer error=\"insufficient_scope\", error_description=\"The access token does not grant the mcp:read scope\", "
                        + "scope=\"mcp:read\", resource_metadata=\"%s\"".formatted(RESOURCE_METADATA)));
        }

        @Test
        void verifyRefusedTokens() throws Throwable {
            val allowedClient = registerOidcClient(servicesManager, true);
            val disabledClient = registerOidcClient(servicesManager, false);
            val attributes = Map.<String, List<Object>>of("memberOf", List.of("mcp-admins"));
            val tokens = List.of(
                "AT-" + UUID.randomUUID(),
                "eyJhbGciOiJub25lIn0.eyJqdGkiOiJBVC0xIn0.",
                newAccessToken(ticketRegistry, allowedClient, Set.of("mcp:read"), Set.of(), attributes, Map.of()),
                newAccessToken(ticketRegistry, allowedClient, Set.of("mcp:read"), Set.of("https://cas.example.org/cas/mcp/other"), attributes, Map.of()),
                newAccessToken(ticketRegistry, disabledClient, Set.of("mcp:read"), Set.of(RESOURCE), attributes, Map.of()),
                newAccessToken(ticketRegistry, "unknown-" + UUID.randomUUID(), Set.of("mcp:read"), Set.of(RESOURCE), attributes, Map.of()),
                newAccessToken(ticketRegistry, allowedClient, Set.of("mcp:read"), Set.of(RESOURCE), attributes,
                    Map.of(OAuth20Constants.DPOP_CONFIRMATION, List.of("thumbprint"))));
            for (val token : tokens) {
                val challenge = mockMvc.perform(post(MCP_ENDPOINT)
                        .with(bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                        .content(jsonRpcRequest("initialize", "{}")))
                    .andExpect(status().isUnauthorized())
                    .andReturn()
                    .getResponse()
                    .getHeader(HttpHeaders.WWW_AUTHENTICATE);
                assertNotNull(challenge, token);
                assertTrue(challenge.startsWith("Bearer error=\"invalid_token\""), challenge);
                assertTrue(challenge.endsWith("resource_metadata=\"%s\"".formatted(RESOURCE_METADATA)), challenge);
            }
        }

        @Test
        void verifyBasicAuthenticationStillWorks() throws Throwable {
            assertNotNull(initialize(MCP_ADMIN));
        }

        /**
         * A token issued in a tenant acts in that tenant alone: the tenant is implied when the request names none, another
         * tenant is refused, and only the tools limited to a tenant are offered and may be called.
         */
        @Test
        void verifyTokenIssuedInTenantActsInTenant() throws Throwable {
            val tenant = newTenant(tenantsManager, Map.of());
            val other = newTenant(tenantsManager, Map.of());
            val clientId = registerOidcClient(servicesManager, true);
            val id = newAccessToken(ticketRegistry, clientId, Set.of("mcp:read"), Set.of(RESOURCE), Map.of(), Map.of());
            val accessToken = (OAuth20DefaultAccessToken) ticketRegistry.getTicket(id, OAuth20AccessToken.class);
            accessToken.setTenantId(tenant.getId());
            ticketRegistry.updateTicket(accessToken);
            val token = bearer(id);
            val sessionId = initialize(token);
            val tools = JsonPath.<List<String>>read(send(token, sessionId, jsonRpcRequest("tools/list", "{}")), "$.result.tools[*].name");
            assertTrue(tools.containsAll(List.of("findSessions", "findPerson", "findTenant")), tools::toString);
            assertFalse(tools.contains("describeDeployment"), tools::toString);
            val refused = send(token, sessionId, callToolRequest("describeDeployment", "{}"));
            assertTrue(isToolError(refused), refused);
            assertTrue(casMcpAuditor.getOperations().stream().anyMatch(operation -> "describeDeployment".equals(operation.operation())
                && operation.outcome() == CasMcpOperation.Outcome.DENIED && clientId.equals(operation.client())));
            val completion = mockMvc.perform(post(MCP_ENDPOINT)
                    .with(token)
                    .header(MCP_SESSION_ID, sessionId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                    .content(jsonRpcRequest("completion/complete", """
                        {"ref":{"type":"ref/resource","uri":"cas://settings/{name}"},"argument":{"name":"name","value":"server.na"}}
                        """)))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
            assertFalse(completion.contains("cas.server.name"), completion);
            mockMvc.perform(post(MCP_ENDPOINT)
                    .with(inTenant(token, other.getId()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                    .content(jsonRpcRequest("initialize", "{}")))
                .andExpect(status().isForbidden());
        }

        /**
         * A person whom only the MCP rules of a tenant make an MCP administrator is bound to that tenant, whether the
         * request names it or not.
         */
        @Test
        void verifyTenantRulesBindCallers() throws Throwable {
            val tenant = newTenant(tenantsManager, Map.of("cas.mcp.oauth.required-attributes.mail", "casuser@apereo.org"));
            try {
                val clientId = registerOidcClient(servicesManager, true);
                val id = newAccessToken(ticketRegistry, clientId, Set.of("mcp:read"), Set.of(RESOURCE), Map.of(), Map.of());
                val filter = new CasMcpBearerTokenAuthenticationFilter(PathPatternRequestMatcher.withDefaults().matcher(MCP_ENDPOINT),
                    CasMcpProtectedResource.of(casProperties, MCP_ENDPOINT), new McpOAuthProperties(), ticketRegistry, servicesManager,
                    new StaticListableBeanFactory().getBeanProvider(JwtBuilder.class), principalResolver,
                    new StaticListableBeanFactory().getBeanProvider(OAuth20ProofOfPossessionValidator.class), Set.of(),
                    providerOf(TenantsManager.class, tenantsManager));
                for (val named : Arrays.asList(tenant.getId(), null)) {
                    val request = new MockHttpServletRequest(HttpMethod.POST.name(), MCP_ENDPOINT);
                    request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + id);
                    Optional.ofNullable(named).ifPresent(value -> request.addHeader("X-Tenant-Id", value));
                    val caller = new AtomicReference<Authentication>();
                    filter.doFilter(request, new MockHttpServletResponse(),
                        (_, _) -> caller.set(SecurityContextHolder.getContext().getAuthentication()));
                    val authentication = assertInstanceOf(CasMcpBearerTokenAuthentication.class, caller.get());
                    assertEquals(tenant.getId(), authentication.getTenant());
                    assertTrue(authentication.getAuthorities().stream()
                        .anyMatch(authority -> CasMcpBearerTokenAuthenticationFilter.ROLE_MCP_ADMIN.equals(authority.getAuthority())));
                }
            } finally {
                tenantsManager.delete(tenant.getId());
                SecurityContextHolder.clearContext();
            }
        }

        @Test
        void verifyDPoPBoundToken() throws Throwable {
            val clientId = registerOidcClient(servicesManager, true);
            val key = new ECKeyGenerator(Curve.P_256).generate();
            val token = newAccessToken(ticketRegistry, clientId, Set.of("mcp:read"), Set.of(RESOURCE), Map.of(),
                Map.of(OAuth20Constants.DPOP_CONFIRMATION, List.of(key.computeThumbprint().toString())));
            val proofs = new DefaultDPoPProofFactory(key, JWSAlgorithm.ES256);
            val dpop = dpop(token, proofs);
            val username = "agent-" + UUID.randomUUID();
            val response = send(dpop, initialize(dpop), callToolRequest("findPerson", "{\"username\":\"%s\"}".formatted(username)));
            assertFalse(isToolError(response), response);

            val downgraded = refuse(bearer(token));
            assertTrue(downgraded.startsWith("Bearer error=\"invalid_token\""), downgraded);
            assertTrue(downgraded.endsWith("resource_metadata=\"%s\"".formatted(RESOURCE_METADATA)), downgraded);

            val target = URI.create("http://localhost" + MCP_ENDPOINT);
            val presented = new DPoPAccessToken(token);
            val proof = proofs.createDPoPJWT("POST", target, presented).serialize();
            mockMvc.perform(post(MCP_ENDPOINT)
                    .with(dpop(token, proof))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                    .content(jsonRpcRequest("initialize", """
                        {"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"cas-tests","version":"1.0.0"}}
                        """)))
                .andExpect(status().isOk());
            val invalidProofs = new ArrayList<String>();
            invalidProofs.add(null);
            invalidProofs.add(proof);
            invalidProofs.add(new DefaultDPoPProofFactory(new ECKeyGenerator(Curve.P_256).generate(), JWSAlgorithm.ES256)
                .createDPoPJWT("POST", target, presented).serialize());
            invalidProofs.add(proofs.createDPoPJWT("POST", target, new DPoPAccessToken("AT-" + UUID.randomUUID())).serialize());
            invalidProofs.add(proofs.createDPoPJWT("GET", target, presented).serialize());
            invalidProofs.add(proofs.createDPoPJWT("POST", URI.create("http://localhost/other"), presented).serialize());
            for (val invalidProof : invalidProofs) {
                val challenge = refuse(dpop(token, invalidProof));
                assertTrue(challenge.startsWith("DPoP error=\"invalid_dpop_proof\""), challenge);
                assertTrue(challenge.contains("algs=\"RS256 RS384 RS512 ES256 ES384 ES512\""), challenge);
                assertTrue(challenge.endsWith("resource_metadata=\"%s\"".formatted(RESOURCE_METADATA)), challenge);
            }

            val unbound = newAccessToken(ticketRegistry, clientId, Set.of("mcp:read"), Set.of(RESOURCE), Map.of(), Map.of());
            val challenge = refuse(dpop(unbound, proofs));
            assertTrue(challenge.startsWith("DPoP error=\"invalid_token\""), challenge);
            assertTrue(challenge.endsWith("resource_metadata=\"%s\"".formatted(RESOURCE_METADATA)), challenge);
        }

        @Test
        void verifyCertificateBoundToken() throws Throwable {
            val clientId = registerOidcClient(servicesManager, true);
            val encoding = RandomUtils.randomAlphanumeric(64).getBytes(StandardCharsets.UTF_8);
            val thumbprint = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(encoding));
            val token = newAccessToken(ticketRegistry, clientId, Set.of("mcp:read"), Set.of(RESOURCE), Map.of(),
                Map.of(OAuth20Constants.X509_CERTIFICATE_DIGEST, List.of(thumbprint)));
            val certificate = mock(X509Certificate.class);
            when(certificate.getEncoded()).thenReturn(encoding);
            val otherCertificate = mock(X509Certificate.class);
            when(otherCertificate.getEncoded()).thenReturn(RandomUtils.randomAlphanumeric(64).getBytes(StandardCharsets.UTF_8));

            for (val credentials : List.of(bearer(token), certificate(bearer(token), otherCertificate))) {
                val challenge = refuse(credentials);
                assertTrue(challenge.startsWith("Bearer error=\"invalid_token\""), challenge);
                assertTrue(challenge.endsWith("resource_metadata=\"%s\"".formatted(RESOURCE_METADATA)), challenge);
            }
            val bound = certificate(bearer(token), certificate);
            val response = send(bound, initialize(bound), callToolRequest("findPerson", "{\"username\":\"casuser\"}"));
            assertFalse(isToolError(response), response);
        }

        private String refuse(final RequestPostProcessor credentials) throws Exception {
            val challenge = mockMvc.perform(post(MCP_ENDPOINT)
                    .with(credentials)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                    .content(jsonRpcRequest("initialize", "{}")))
                .andExpect(status().isUnauthorized())
                .andReturn()
                .getResponse()
                .getHeader(HttpHeaders.WWW_AUTHENTICATE);
            assertNotNull(challenge);
            return challenge;
        }
    }

    @Nested
    @SpringBootTest(classes = BaseCasMcpTests.SharedTestConfiguration.class,
        properties = "CasFeatureModule.AI.mcp-oauth.enabled=false",
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
    class OAuthDisabledTests extends BaseCasMcpTests {
        @Autowired
        @Qualifier(ServicesManager.BEAN_NAME)
        private ServicesManager servicesManager;

        @Autowired
        @Qualifier(TicketRegistry.BEAN_NAME)
        private TicketRegistry ticketRegistry;

        @Test
        void verifyAccessTokensAreNotAccepted() throws Throwable {
            assertFalse(webApplicationContext.containsBean("casMcpOAuthEndpointConfigurer"));
            assertFalse(webApplicationContext.containsBean("casMcpProtectedResourceMetadataController"));
            val clientId = registerOidcClient(servicesManager, true);
            val token = newAccessToken(ticketRegistry, clientId, Set.of("mcp:read"), Set.of("https://cas.example.org:8443/cas/mcp"),
                Map.of("memberOf", List.of("mcp-admins")), Map.of());
            val challenges = mockMvc.perform(post(MCP_ENDPOINT)
                    .with(bearer(token))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                    .content(jsonRpcRequest("initialize", "{}")))
                .andExpect(status().isUnauthorized())
                .andReturn()
                .getResponse()
                .getHeaders(HttpHeaders.WWW_AUTHENTICATE);
            assertEquals(basicChallenge(), challenges);
            mockMvc.perform(get("/.well-known/oauth-protected-resource/mcp")).andExpect(status().is4xxClientError());
        }
    }

    @Nested
    @SpringBootTest(classes = BaseCasMcpTests.SharedTestConfiguration.class,
        properties = "CasFeatureModule.AI.mcp.enabled=false",
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
    class FeatureDisabledTests extends BaseCasMcpTests {
        @Test
        void verifyToolsAreNotRegistered() {
            assertFalse(webApplicationContext.containsBean("casServiceManagementTools"));
            assertFalse(webApplicationContext.containsBean("casTicketRegistryTools"));
            assertFalse(webApplicationContext.containsBean("casPersonDirectoryTools"));
            assertFalse(webApplicationContext.containsBean("casServiceAccessTools"));
            assertFalse(webApplicationContext.containsBean("casAuditTools"));
            assertFalse(webApplicationContext.containsBean("casConsentTools"));
            assertFalse(webApplicationContext.containsBean("casMultifactorAuthenticationTools"));
            assertFalse(webApplicationContext.containsBean("casSingleLogoutTools"));
            assertFalse(webApplicationContext.containsBean("casServerStatisticsTools"));
            assertFalse(webApplicationContext.containsBean("casTenantTools"));
            assertFalse(webApplicationContext.containsBean("casSamlIdPMetadataTools"));
            assertFalse(webApplicationContext.containsBean("casOidcTools"));
            assertFalse(webApplicationContext.containsBean("casAuthenticationEventTools"));
            assertFalse(webApplicationContext.containsBean("casTrustedDeviceTools"));
            assertFalse(webApplicationContext.containsBean("casSurrogateTools"));
            assertFalse(webApplicationContext.containsBean("casInterruptTools"));
            assertFalse(webApplicationContext.containsBean("casOneTimeTokenTools"));
            assertFalse(webApplicationContext.containsBean("casWebAuthnTools"));
            assertFalse(webApplicationContext.containsBean("casPasswordlessTools"));
            assertFalse(webApplicationContext.containsBean("casDelegatedAuthenticationTools"));
            assertFalse(webApplicationContext.containsBean("casHeimdallTools"));
            assertFalse(webApplicationContext.containsBean("casSettingResources"));
            assertFalse(webApplicationContext.containsBean("casSettingTools"));
            assertFalse(webApplicationContext.containsBean("casMcpAuditAdvisor"));
            assertFalse(webApplicationContext.containsBean("casAuthenticationRiskTools"));
            assertFalse(webApplicationContext.containsBean("casMcpEvaluationContextFactory"));
            assertFalse(webApplicationContext.containsBean("casMcpEndpointConfigurer"));
            assertFalse(webApplicationContext.containsBean("casMcpOAuthEndpointConfigurer"));
            assertFalse(webApplicationContext.containsBean("casMcpProtectedResourceMetadataController"));
            assertFalse(webApplicationContext.containsBean("casDeploymentTools"));
            assertFalse(webApplicationContext.containsBean("casThrottleTools"));
            assertFalse(webApplicationContext.containsBean("casAttributeTools"));
            assertFalse(webApplicationContext.containsBean("casLoginExplanationTools"));
            assertFalse(webApplicationContext.containsBean("casServiceResources"));
            assertFalse(webApplicationContext.containsBean("casAdministrationTools"));
            assertFalse(webApplicationContext.containsBean("casOAuthAdministrationTools"));
            assertFalse(webApplicationContext.containsBean("casConsentAdministrationTools"));
            assertFalse(webApplicationContext.containsBean("casTrustedDeviceAdministrationTools"));
            assertFalse(webApplicationContext.containsBean("casOneTimeTokenAdministrationTools"));
            assertFalse(webApplicationContext.containsBean("casWebAuthnAdministrationTools"));
            List.of("casServiceLintTools", "casSamlIdPResponseTools", "casAccountAccessAdministrationTools", "casOidcAdministrationTools",
                    "casOidcResources", "casSamlIdPResources")
                .forEach(bean -> assertFalse(webApplicationContext.containsBean(bean), bean));
            List.of("casTicketExpirationTools", "casWebflowTools", "casValidationTools", "casGeoLocationTools", "casOAuthTools",
                    "casServiceHistoryTools", "casPasswordManagementTools", "casX509Tools", "casJwtTokenTools", "casOidcFederationTools",
                    "casVerifiableCredentialTools", "casGroupMembershipTools", "casServiceAdministrationTools",
                    "casNotificationAdministrationTools", "casSamlIdPAdministrationTools", "casPasswordManagementAdministrationTools")
                .forEach(bean -> assertFalse(webApplicationContext.containsBean(bean), bean));
        }
    }

    @Nested
    @SpringBootTest(classes = BaseCasMcpTests.SharedTestConfiguration.class,
        properties = {
            "CasFeatureModule.AI.mcp-write.enabled=true",
            "cas.mcp.oauth.operator-required-attributes.mail=casuser@apereo.org"
        },
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
    class WriteToolsTests extends BaseCasMcpTests {
        private static final String RESOURCE = "https://cas.example.org:8443/cas/mcp";

        @Autowired
        private CasConfigurationProperties casProperties;

        @Autowired
        @Qualifier(ServicesManager.BEAN_NAME)
        private ServicesManager servicesManager;

        @Autowired
        @Qualifier(TicketRegistry.BEAN_NAME)
        private TicketRegistry ticketRegistry;

        @Test
        void verifyStepUpAuthorityListsOnlyOperatorTools() {
            val filter = new CasMcpToolListFilter(Set.of("setLogLevel"), Set.of("findPerson"));
            val operatorTool = McpSchema.Tool.builder("setLogLevel", Map.of()).build();
            val readTool = McpSchema.Tool.builder("findPerson", Map.of()).build();
            val stepUp = McpTransportContext.create(Map.of(CasMcpToolListFilter.AUTHENTICATION,
                new TestingAuthenticationToken("casuser", null, CasMcpBearerTokenAuthenticationFilter.MCP_OPERATOR_STEP_UP)));
            assertTrue(filter.isVisible(stepUp, operatorTool));
            assertFalse(filter.isVisible(stepUp, readTool));
            val administrator = McpTransportContext.create(Map.of(CasMcpToolListFilter.AUTHENTICATION,
                new TestingAuthenticationToken("casuser", null, CasMcpBearerTokenAuthenticationFilter.ROLE_MCP_ADMIN)));
            assertFalse(filter.isVisible(administrator, operatorTool));
            assertTrue(filter.isVisible(administrator, readTool));
            val deploymentTool = McpSchema.Tool.builder("describeDeployment", Map.of()).build();
            assertTrue(filter.isVisible(administrator, deploymentTool));
            val tenantAdministrator = McpTransportContext.create(Map.of(CasMcpToolListFilter.AUTHENTICATION,
                new CasMcpBearerTokenAuthentication("casuser", "client", Set.of("mcp:read"),
                    List.of(new SimpleGrantedAuthority(CasMcpBearerTokenAuthenticationFilter.ROLE_MCP_ADMIN)), "shire")));
            assertTrue(filter.isVisible(tenantAdministrator, readTool));
            assertFalse(filter.isVisible(tenantAdministrator, deploymentTool));
        }

        /**
         * The tool list filter is built whether or not OAuth is deployed, so finding the operator tools must not load
         * the OAuth classes, which are missing from deployments without OAuth.
         */
        @Test
        void verifyOperatorToolsAreFoundWithoutOAuth() throws Throwable {
            val parent = getClass().getClassLoader();
            val withoutOAuth = new ClassLoader(parent) {
                @Override
                protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
                    if (name.startsWith("org.apereo.cas.support.oauth.") || name.startsWith("org.apereo.cas.ticket.OAuth20")
                        || name.startsWith("org.apereo.cas.ticket.accesstoken.")) {
                        throw new ClassNotFoundException(name);
                    }
                    if (!name.startsWith("org.apereo.cas.mcp.")) {
                        return super.loadClass(name, resolve);
                    }
                    val loaded = findLoadedClass(name);
                    if (loaded != null) {
                        return loaded;
                    }
                    try (val input = parent.getResourceAsStream(name.replace('.', '/') + ".class")) {
                        if (input == null) {
                            throw new ClassNotFoundException(name);
                        }
                        val bytes = input.readAllBytes();
                        return defineClass(name, bytes, 0, bytes.length);
                    } catch (final IOException e) {
                        throw new ClassNotFoundException(name, e);
                    }
                }
            };
            val filter = withoutOAuth.loadClass(CasMcpToolListFilter.class.getName());
            val tools = filter.getMethod("findOperatorTools", ListableBeanFactory.class).invoke(null, webApplicationContext);
            assertEquals(CasMcpToolListFilter.findOperatorTools(webApplicationContext), tools);
            assertTrue(WRITE_TOOLS.stream().allMatch(((Set<?>) tools)::contains), tools::toString);
        }

        @Test
        void verifyWriteToolsAreListedToOperatorsOnly() throws Throwable {
            val administratorTools = listTools(MCP_ADMIN);
            assertTrue(administratorTools.contains("findPerson"), administratorTools::toString);
            assertTrue(WRITE_TOOLS.stream().noneMatch(administratorTools::contains), administratorTools::toString);
        }

        @Test
        void verifyWriteToolsAreListed() throws Throwable {
            val response = send(MCP_OPERATOR, initialize(MCP_OPERATOR), jsonRpcRequest("tools/list", "{}"));
            val tools = JsonPath.<List<String>>read(response, "$.result.tools[*].name");
            assertTrue(tools.containsAll(WRITE_TOOLS), response);
            for (val tool : WRITE_TOOLS) {
                val prefix = "$.result.tools[?(@.name == '%s')]".formatted(tool);
                assertEquals(List.of(false), JsonPath.read(response, prefix + ".annotations.readOnlyHint"), response);
                assertEquals(List.of(!NON_DESTRUCTIVE_WRITE_TOOLS.contains(tool)), JsonPath.read(response, prefix + ".annotations.destructiveHint"), response);
                assertFalse(JsonPath.<List<Object>>read(response, prefix + ".outputSchema").isEmpty(), tool);
                assertEquals(List.of(), JsonPath.read(response, prefix + ".inputSchema.properties.exchange"), response);
                assertEquals(List.of(), JsonPath.read(response, prefix + ".inputSchema.properties.request"), response);
            }
            for (val tool : List.of("revokeAccountAccess", "unlockAccount")) {
                val prefix = "$.result.tools[?(@.name == '%s')]".formatted(tool);
                assertEquals(List.of(true), JsonPath.read(response, prefix + ".annotations.openWorldHint"), response);
            }
        }

        @Test
        void verifyWriteToolsRequireOperatorRole() throws Throwable {
            val sessionId = initialize(MCP_ADMIN);
            val calls = List.of(
                callToolRequest("revokeSessions", "{\"username\":\"casuser\"}"),
                callToolRequest("releaseThrottledLogins", "{\"username\":\"casuser\"}"),
                callToolRequest("setServiceEnabled", "{\"serviceId\":1,\"enabled\":false}"),
                callToolRequest("setLogLevel", "{\"loggerName\":\"org.apereo.cas\",\"level\":\"DEBUG\"}"),
                callToolRequest("revokeOAuthTokens", "{\"username\":\"casuser\"}"),
                callToolRequest("revokeConsentDecisions", "{\"username\":\"casuser\"}"),
                callToolRequest("removeTrustedDevices", "{\"username\":\"casuser\"}"),
                callToolRequest("removeOneTimeTokenAccounts", "{\"username\":\"casuser\"}"),
                callToolRequest("removeWebAuthnDevices", "{\"username\":\"casuser\"}"),
                callToolRequest("rotateClientSecret", "{\"clientId\":\"unknown\"}"),
                callToolRequest("saveServiceDefinition", "{\"definition\":\"{}\"}"),
                callToolRequest("refreshSamlMetadata", "{\"entityId\":\"https://sp.example.org\"}"),
                callToolRequest("unlockAccount", "{\"username\":\"casuser\"}"),
                callToolRequest("sendTestNotification", "{\"username\":\"casuser\",\"channel\":\"EMAIL\",\"from\":\"cas@example.org\"}"),
                callToolRequest("rotateSigningKeys", "{\"action\":\"rotate\"}"),
                callToolRequest("revokeAccountAccess", "{\"username\":\"casuser\",\"removeMultifactorRegistrations\":false}"));
            for (val call : calls) {
                assertTrue(isToolError(send(MCP_ADMIN, sessionId, call)), call);
            }
        }

        @Test
        void verifyFindOAuthTokensAndRotateClientSecret() throws Throwable {
            val clientId = registerOidcClient(servicesManager, true);
            val token = newAccessToken(ticketRegistry, clientId, Set.of("mcp:read"), Set.of(RESOURCE), Map.of(), Map.of());
            val tokens = send(MCP_ADMIN, initialize(MCP_ADMIN), callToolRequest("findOAuthTokens", "{\"clientId\":\"%s\"}".formatted(clientId)));
            assertFalse(isToolError(tokens), tokens);
            assertEquals(1, JsonPath.<Number>read(tokens, "$.result.structuredContent.count").intValue(), tokens);
            assertEquals("ACCESS_TOKEN", JsonPath.read(tokens, "$.result.structuredContent.tokens[0].kind"), tokens);
            assertTrue(JsonPath.<String>read(tokens, "$.result.structuredContent.tokens[0].reference").startsWith("token:"), tokens);
            assertFalse(tokens.contains(token), tokens);

            val operatorSession = initialize(MCP_OPERATOR);
            val first = send(MCP_OPERATOR, operatorSession, callToolRequest("rotateClientSecret", "{\"clientId\":\"%s\"}".formatted(clientId)));
            assertFalse(isToolError(first), first);
            val firstSecret = JsonPath.<String>read(first, "$.result.structuredContent.clientSecret");
            assertFalse(firstSecret.isBlank(), first);
            assertEquals(0, JsonPath.<Number>read(first, "$.result.structuredContent.previousSecrets").intValue(), first);

            val second = send(MCP_OPERATOR, operatorSession,
                callToolRequest("rotateClientSecret", "{\"clientId\":\"%s\",\"gracePeriod\":\"PT1H\",\"expiresIn\":\"P30D\"}".formatted(clientId)));
            assertFalse(isToolError(second), second);
            assertEquals(1, JsonPath.<Number>read(second, "$.result.structuredContent.previousSecrets").intValue(), second);
            assertNotNull(JsonPath.read(second, "$.result.structuredContent.previousSecretsExpireAt"), second);
            assertNotNull(JsonPath.read(second, "$.result.structuredContent.clientSecretExpiresAt"), second);
            val service = (OidcRegisteredService) servicesManager.findServiceBy(
                JsonPath.<Number>read(second, "$.result.structuredContent.serviceId").longValue());
            assertEquals(2, service.getClientSecrets().size());
            assertTrue(service.getClientSecrets().stream().anyMatch(secret -> firstSecret.equals(secret.getValue()) && !secret.isWithoutExpiration()));

            val refused = send(MCP_OPERATOR, operatorSession,
                callToolRequest("rotateClientSecret", "{\"clientId\":\"%s\",\"gracePeriod\":\"soon\"}".formatted(clientId)));
            assertNotNull(JsonPath.read(refused, "$.result.structuredContent.reason"), refused);
        }

        @Test
        void verifyOperatorRevokesOAuthTokens() throws Throwable {
            val clientId = registerOidcClient(servicesManager, true);
            val revoked = newAccessToken(ticketRegistry, clientId, Set.of("mcp:read"), Set.of(RESOURCE), Map.of(), Map.of());
            val response = send(MCP_OPERATOR, initialize(MCP_OPERATOR),
                callToolRequest("revokeOAuthTokens", "{\"clientId\":\"%s\"}".formatted(clientId)));
            assertFalse(isToolError(response), response);
            assertEquals(1, JsonPath.<Number>read(response, "$.result.structuredContent.accessTokens").intValue(), response);
            assertFalse(response.contains(revoked), response);
            assertNull(ticketRegistry.getTicket(revoked));
        }

        @Test
        void verifyAccessTokenNeedsWriteScopeForOperatorRole() throws Throwable {
            val clientId = registerOidcClient(servicesManager, true);
            val logger = "{\"loggerName\":\"org.apereo.cas.mcp.%s\",\"level\":\"INFO\"}".formatted(RandomUtils.randomAlphabetic(12));
            val operator = bearer(newAccessToken(ticketRegistry, clientId, Set.of("mcp:read", "mcp:write"), Set.of(RESOURCE), Map.of(), Map.of()));
            val allowed = send(operator, initialize(operator), callToolRequest("setLogLevel", logger));
            assertFalse(isToolError(allowed), allowed);
            assertEquals("INFO", JsonPath.read(allowed, "$.result.structuredContent.level"), allowed);
            assertTrue(isToolError(send(operator, initialize(operator), callToolRequest("findPerson", "{\"username\":\"casuser\"}"))));

            val writer = bearer(newAccessToken(ticketRegistry, clientId, Set.of("mcp:write"), Set.of(RESOURCE), Map.of(), Map.of()));
            val written = send(writer, initialize(writer), callToolRequest("setLogLevel", logger));
            assertFalse(isToolError(written), written);

            val reader = bearer(newAccessToken(ticketRegistry, clientId, Set.of("mcp:read"), Set.of(RESOURCE), Map.of(), Map.of()));
            val readerSession = initialize(reader);
            val readerTools = JsonPath.<List<String>>read(send(reader, readerSession, jsonRpcRequest("tools/list", "{}")), "$.result.tools[*].name");
            assertTrue(readerTools.containsAll(WRITE_TOOLS), readerTools::toString);
            mockMvc.perform(post(MCP_ENDPOINT)
                    .with(reader)
                    .header(MCP_SESSION_ID, readerSession)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                    .content(callToolRequest("setLogLevel", logger)))
                .andExpect(status().isForbidden())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE,
                    "Bearer error=\"insufficient_scope\", error_description=\"The tool changes CAS and requires the mcp:write scope\", "
                        + "scope=\"mcp:read mcp:write\", resource_metadata=\"https://cas.example.org:8443/cas/.well-known/oauth-protected-resource/mcp\""));
            assertTrue(isToolError(send(reader, readerSession, callToolRequest("findPerson", "{\"username\":\"casuser\"}"))));
        }

        @Test
        void verifyProtectedResourceMetadataListsWriteScope() throws Throwable {
            mockMvc.perform(get("/.well-known/oauth-protected-resource/mcp").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scopes_supported.length()").value(2))
                .andExpect(jsonPath("$.scopes_supported[0]").value("mcp:read"))
                .andExpect(jsonPath("$.scopes_supported[1]").value("mcp:write"));
            assertTrue(OidcServerDiscoverySettingsFactory.resolveScopesSupported(casProperties).containsAll(List.of("mcp:read", "mcp:write")));
            assertTrue(OidcServerDiscoverySettingsFactory.resolveRequestedOnlyScopes(casProperties).contains("mcp:write"));
            assertFalse(OidcServerDiscoverySettingsFactory.resolveRequestedOnlyScopes(casProperties).contains("mcp:read"));
        }
    }

    private static List<String> basicChallenge() throws Exception {
        val entryPoint = new BasicAuthenticationEntryPoint();
        entryPoint.setRealmName(CasMcpAuthenticationEntryPoint.BASIC_REALM);
        val response = new MockHttpServletResponse();
        entryPoint.commence(new MockHttpServletRequest(), response, new InsufficientAuthenticationException("none"));
        return response.getHeaders(HttpHeaders.WWW_AUTHENTICATE);
    }

    private static RequestPostProcessor bearer(final String token) {
        return request -> {
            request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token);
            return request;
        };
    }

    private static RequestPostProcessor dpop(final String token, final DPoPProofFactory proofs) {
        return request -> {
            request.addHeader(HttpHeaders.AUTHORIZATION, "DPoP " + token);
            request.addHeader(OAuth20Constants.DPOP, FunctionUtils.doUnchecked(() -> proofs.createDPoPJWT(request.getMethod(),
                URI.create(request.getRequestURL().toString()), new DPoPAccessToken(token)).serialize()));
            return request;
        };
    }

    private static RequestPostProcessor dpop(final String token, final @Nullable String proof) {
        return request -> {
            request.addHeader(HttpHeaders.AUTHORIZATION, "DPoP " + token);
            if (proof != null) {
                request.addHeader(OAuth20Constants.DPOP, proof);
            }
            return request;
        };
    }

    private static RequestPostProcessor certificate(final RequestPostProcessor credentials, final X509Certificate certificate) {
        return request -> {
            request.setAttribute("jakarta.servlet.request.X509Certificate", new X509Certificate[]{certificate});
            return credentials.postProcessRequest(request);
        };
    }

    private static String registerOidcClient(final ServicesManager servicesManager, final boolean enabled) {
        val clientId = "agent-" + UUID.randomUUID();
        val service = new OidcRegisteredService();
        service.setId(ThreadLocalRandom.current().nextLong(1, Integer.MAX_VALUE));
        service.setName("Agent-" + service.getId());
        service.setServiceId("^https://agent.example.org/.*");
        service.setClientId(clientId);
        service.setAccessStrategy(new DefaultRegisteredServiceAccessStrategy(enabled, true));
        servicesManager.save(service);
        return clientId;
    }

    private static <T> ObjectProvider<T> providerOf(final Class<T> type, final T bean) {
        return new StaticListableBeanFactory(Map.<String, Object>of(type.getSimpleName(), bean)).getBeanProvider(type);
    }

    private static RequestPostProcessor inTenant(final RequestPostProcessor user, final String tenant) {
        return request -> {
            request.addHeader("X-Tenant-Id", tenant);
            return user.postProcessRequest(request);
        };
    }

    private static TenantDefinition newTenant(final TenantsManager tenantsManager, final Map<String, Object> properties) {
        val tenant = new TenantDefinition();
        tenant.setId("tenant-" + UUID.randomUUID());
        tenant.setProperties(new LinkedHashMap<>(properties));
        tenantsManager.save(tenant);
        return tenant;
    }

    private static String newAccessToken(final TicketRegistry ticketRegistry, final String clientId, final Set<String> scopes,
                                         final Set<String> resources, final Map<String, List<Object>> principalAttributes,
                                         final Map<String, List<Object>> authenticationAttributes)
            throws Exception {
        val principal = RegisteredServiceTestUtils.getPrincipal("agent-principal-" + UUID.randomUUID(), principalAttributes);
        val authentication = RegisteredServiceTestUtils.getAuthentication(principal, authenticationAttributes);
        val ticketGrantingTicket = new TicketGrantingTicketImpl(new DefaultUniqueTicketIdGenerator().getNewTicketId(TicketGrantingTicket.PREFIX),
            authentication, NeverExpiresExpirationPolicy.INSTANCE);
        val id = new DefaultUniqueTicketIdGenerator().getNewTicketId(OAuth20AccessToken.PREFIX);
        val accessToken = new OAuth20DefaultAccessToken(id, RegisteredServiceTestUtils.getService("https://agent.example.org/callback"),
            authentication, NeverExpiresExpirationPolicy.INSTANCE, ticketGrantingTicket, id, scopes, clientId, Map.of(),
            OAuth20ResponseTypes.CODE, OAuth20GrantTypes.AUTHORIZATION_CODE, List.of());
        accessToken.setResources(resources);
        ticketRegistry.addTicket(accessToken);
        return id;
    }
}
