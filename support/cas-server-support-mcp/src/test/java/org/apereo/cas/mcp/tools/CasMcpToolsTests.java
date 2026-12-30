package org.apereo.cas.mcp.tools;

import module java.base;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.authentication.OneTimeTokenAccount;
import org.apereo.cas.authentication.attribute.AttributeDefinitionStore;
import org.apereo.cas.authentication.attribute.DefaultAttributeDefinition;
import org.apereo.cas.authentication.mfa.TestMultifactorAuthenticationProvider;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.consent.ConsentDecisionBuilder;
import org.apereo.cas.consent.ConsentRepository;
import org.apereo.cas.mcp.BaseCasMcpTests;
import org.apereo.cas.mcp.CasMcpConfirmationInterceptor;
import org.apereo.cas.mcp.CasMcpDeadlineInterceptor;
import org.apereo.cas.mcp.CasMcpEvaluationContextFactory;
import org.apereo.cas.mcp.CasMcpObservationInterceptor;
import org.apereo.cas.mcp.CasMcpOperationNotConfirmedException;
import org.apereo.cas.mcp.CasMcpRedaction;
import org.apereo.cas.mcp.CasMcpSessionReferences;
import org.apereo.cas.mcp.CasMcpSessionRegistry;
import org.apereo.cas.mcp.CasMcpSessionsEndpoint;
import org.apereo.cas.mcp.CasMcpSharedCounters;
import org.apereo.cas.mcp.CasMcpToolRateLimitExceededException;
import org.apereo.cas.mcp.CasMcpToolRateLimitInterceptor;
import org.apereo.cas.mcp.audit.CasMcpAuditInterceptor;
import org.apereo.cas.mcp.audit.CasMcpAuditor;
import org.apereo.cas.mcp.audit.CasMcpOperation;
import org.apereo.cas.mcp.audit.CasMcpOperationAuditActionResolver;
import org.apereo.cas.mcp.audit.CasMcpOperationAuditResourceResolver;
import org.apereo.cas.mcp.resources.CasDeploymentResources;
import org.apereo.cas.mcp.resources.CasServiceResources;
import org.apereo.cas.mcp.resources.CasSettingResources;
import org.apereo.cas.oidc.jwks.rotation.OidcJsonWebKeystoreRotationService;
import org.apereo.cas.otp.repository.credentials.OneTimeTokenCredentialRepository;
import org.apereo.cas.services.ChainingRegisteredServiceAccessStrategy;
import org.apereo.cas.services.DefaultRegisteredServiceAccessStrategy;
import org.apereo.cas.services.DefaultRegisteredServiceExpirationPolicy;
import org.apereo.cas.services.DefaultRegisteredServiceMultifactorPolicy;
import org.apereo.cas.services.DefaultRegisteredServiceProperty;
import org.apereo.cas.services.DefaultRegisteredServiceServiceTicketExpirationPolicy;
import org.apereo.cas.services.OidcRegisteredService;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.services.ReturnAllAttributeReleasePolicy;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.services.util.RegisteredServiceJsonSerializer;
import org.apereo.cas.support.events.CasEventRepository;
import org.apereo.cas.support.events.dao.CasEvent;
import org.apereo.cas.support.events.ticket.CasTicketGrantingTicketCreatedEvent;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.support.oauth.services.OAuthRegisteredService;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.ticket.TicketFactory;
import org.apereo.cas.ticket.TicketGrantingTicket;
import org.apereo.cas.ticket.TicketGrantingTicketImpl;
import org.apereo.cas.ticket.accesstoken.OAuth20AccessToken;
import org.apereo.cas.ticket.accesstoken.OAuth20DefaultAccessToken;
import org.apereo.cas.ticket.expiration.NeverExpiresExpirationPolicy;
import org.apereo.cas.ticket.refreshtoken.OAuth20RefreshToken;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.trusted.authentication.api.MultifactorAuthenticationTrustRecord;
import org.apereo.cas.trusted.authentication.api.MultifactorAuthenticationTrustStorage;
import org.apereo.cas.util.DefaultUniqueTicketIdGenerator;
import org.apereo.cas.util.spring.beans.BeanSupplier;
import org.apereo.cas.util.text.MessageSanitizer;
import org.apereo.cas.version.EntityHistoryRepository;
import org.apereo.cas.version.HistoricalEntity;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import org.apereo.cas.webauthn.storage.WebAuthnCredentialRepository;
import com.jayway.jsonpath.JsonPath;
import com.yubico.data.CredentialRegistration;
import com.yubico.webauthn.RegisteredCredential;
import com.yubico.webauthn.data.AuthenticatorTransport;
import com.yubico.webauthn.data.ByteArray;
import com.yubico.webauthn.data.UserIdentity;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.val;
import org.aopalliance.intercept.MethodInvocation;
import org.apache.commons.lang3.StringUtils;
import org.apereo.inspektr.audit.annotation.Audit;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.aspectj.lang.JoinPoint;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.json.JsonMapper;
import jakarta.servlet.http.Cookie;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link CasMcpToolsTests}.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@Tag("MCP")
@SpringBootTest(classes = BaseCasMcpTests.SharedTestConfiguration.class,
    properties = "CasFeatureModule.AI.mcp-write.enabled=true",
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(CasTestExtension.class)
class CasMcpToolsTests extends BaseCasMcpTests {
    @Autowired
    @Qualifier("casServiceManagementTools")
    private CasServiceManagementTools casServiceManagementTools;

    @Autowired
    @Qualifier("casServiceAccessTools")
    private CasServiceAccessTools casServiceAccessTools;

    @Autowired
    @Qualifier("casAuditTools")
    private CasAuditTools casAuditTools;

    @Autowired
    @Qualifier("casConsentTools")
    private CasConsentTools casConsentTools;

    @Autowired
    @Qualifier("casMultifactorAuthenticationTools")
    private CasMultifactorAuthenticationTools casMultifactorAuthenticationTools;

    @Autowired
    @Qualifier("casSingleLogoutTools")
    private CasSingleLogoutTools casSingleLogoutTools;

    @Autowired
    @Qualifier("casServerStatisticsTools")
    private CasServerStatisticsTools casServerStatisticsTools;

    @Autowired
    @Qualifier("casTenantTools")
    private CasTenantTools casTenantTools;

    @Autowired
    @Qualifier("casTicketRegistryTools")
    private CasTicketRegistryTools casTicketRegistryTools;

    @Autowired
    @Qualifier("casPersonDirectoryTools")
    private CasPersonDirectoryTools casPersonDirectoryTools;

    @Autowired
    @Qualifier("casAuthenticationEventTools")
    private CasAuthenticationEventTools casAuthenticationEventTools;

    @Autowired
    @Qualifier("casTrustedDeviceTools")
    private CasTrustedDeviceTools casTrustedDeviceTools;

    @Autowired
    @Qualifier("casSurrogateTools")
    private CasSurrogateTools casSurrogateTools;

    @Autowired
    @Qualifier("casTicketExpirationTools")
    private CasTicketExpirationTools casTicketExpirationTools;

    @Autowired
    @Qualifier("casWebflowTools")
    private CasWebflowTools casWebflowTools;

    @Autowired
    @Qualifier("casValidationTools")
    private CasValidationTools casValidationTools;

    @Autowired
    @Qualifier("casGeoLocationTools")
    private CasGeoLocationTools casGeoLocationTools;

    @Autowired
    @Qualifier("casOAuthTools")
    private CasOAuthTools casOAuthTools;

    @Autowired
    @Qualifier("casServiceHistoryTools")
    private CasServiceHistoryTools casServiceHistoryTools;

    @Autowired
    @Qualifier("casPasswordManagementTools")
    private CasPasswordManagementTools casPasswordManagementTools;

    @Autowired
    @Qualifier("casX509Tools")
    private CasX509Tools casX509Tools;

    @Autowired
    @Qualifier("casJwtTokenTools")
    private CasJwtTokenTools casJwtTokenTools;

    @Autowired
    @Qualifier("casOidcFederationTools")
    private CasOidcFederationTools casOidcFederationTools;

    @Autowired
    @Qualifier("casVerifiableCredentialTools")
    private CasVerifiableCredentialTools casVerifiableCredentialTools;

    @Autowired
    @Qualifier("casGroupMembershipTools")
    private CasGroupMembershipTools casGroupMembershipTools;

    @Autowired
    @Qualifier("casServiceAdministrationTools")
    private CasServiceAdministrationTools casServiceAdministrationTools;

    @Autowired
    @Qualifier("casNotificationAdministrationTools")
    private CasNotificationAdministrationTools casNotificationAdministrationTools;

    @Autowired
    @Qualifier("casSamlIdPAdministrationTools")
    private CasSamlIdPAdministrationTools casSamlIdPAdministrationTools;

    @Autowired
    @Qualifier("casPasswordManagementAdministrationTools")
    private CasPasswordManagementAdministrationTools casPasswordManagementAdministrationTools;

    @Autowired
    @Qualifier(CasEventRepository.BEAN_NAME)
    private CasEventRepository casEventRepository;

    @Autowired
    @Qualifier(MultifactorAuthenticationTrustStorage.BEAN_NAME)
    private MultifactorAuthenticationTrustStorage mfaTrustEngine;

    @Autowired
    @Qualifier("casInterruptTools")
    private CasInterruptTools casInterruptTools;

    @Autowired
    @Qualifier("casAuthenticationRiskTools")
    private CasAuthenticationRiskTools casAuthenticationRiskTools;

    @Autowired
    @Qualifier("casPasswordlessTools")
    private CasPasswordlessTools casPasswordlessTools;

    @Autowired
    @Qualifier("casDelegatedAuthenticationTools")
    private CasDelegatedAuthenticationTools casDelegatedAuthenticationTools;

    @Autowired
    @Qualifier("casHeimdallTools")
    private CasHeimdallTools casHeimdallTools;

    @Autowired
    @Qualifier("casSettingResources")
    private CasSettingResources casSettingResources;

    @Autowired
    @Qualifier("casSettingTools")
    private CasSettingTools casSettingTools;

    @Autowired
    @Qualifier("casMcpAuditor")
    private BaseCasMcpTests.RecordingCasMcpAuditor casMcpAuditor;

    @Autowired
    @Qualifier("casOneTimeTokenTools")
    private CasOneTimeTokenTools casOneTimeTokenTools;

    @Autowired
    @Qualifier("casWebAuthnTools")
    private CasWebAuthnTools casWebAuthnTools;

    @Autowired
    @Qualifier("googleAuthenticatorAccountRegistry")
    private OneTimeTokenCredentialRepository oneTimeTokenCredentialRepository;

    @Autowired
    @Qualifier(WebAuthnCredentialRepository.BEAN_NAME)
    private WebAuthnCredentialRepository webAuthnCredentialRepository;

    @Autowired
    @Qualifier("casMcpEvaluationContextFactory")
    private CasMcpEvaluationContextFactory casMcpEvaluationContextFactory;

    @Autowired
    @Qualifier(ServicesManager.BEAN_NAME)
    private ServicesManager servicesManager;

    @Autowired
    @Qualifier("casServiceLintTools")
    private CasServiceLintTools casServiceLintTools;

    @Autowired
    @Qualifier("casAccountAccessAdministrationTools")
    private CasAccountAccessAdministrationTools casAccountAccessAdministrationTools;

    @Autowired
    @Qualifier("casOidcAdministrationTools")
    private CasOidcAdministrationTools casOidcAdministrationTools;

    @Autowired
    @Qualifier("oidcJsonWebKeystoreRotationService")
    private OidcJsonWebKeystoreRotationService oidcJsonWebKeystoreRotationService;

    @Autowired
    @Qualifier(TicketRegistry.BEAN_NAME)
    private TicketRegistry ticketRegistry;

    @Autowired
    @Qualifier(TicketFactory.BEAN_NAME)
    private TicketFactory ticketFactory;

    @Autowired
    @Qualifier("casDeploymentTools")
    private CasDeploymentTools casDeploymentTools;

    @Autowired
    @Qualifier("casThrottleTools")
    private CasThrottleTools casThrottleTools;

    @Autowired
    @Qualifier("casAttributeTools")
    private CasAttributeTools casAttributeTools;

    @Autowired
    @Qualifier("casLoginExplanationTools")
    private CasLoginExplanationTools casLoginExplanationTools;

    @Autowired
    @Qualifier("casServiceResources")
    private CasServiceResources casServiceResources;

    @Autowired
    @Qualifier("casDeploymentResources")
    private CasDeploymentResources casDeploymentResources;

    @Autowired
    @Qualifier(ThrottledSubmissionsStore.BEAN_NAME)
    private ThrottledSubmissionsStore<ThrottledSubmission> throttledSubmissionsStore;

    @Autowired
    @Qualifier(AttributeDefinitionStore.BEAN_NAME)
    private AttributeDefinitionStore attributeDefinitionStore;

    @Autowired
    private ConfigurableApplicationContext applicationContext;

    @Autowired
    @Qualifier(CasAdministrationTools.BEAN_NAME)
    private CasAdministrationTools casAdministrationTools;

    @Autowired
    @Qualifier("casConsentAdministrationTools")
    private CasConsentAdministrationTools casConsentAdministrationTools;

    @Autowired
    @Qualifier("casTrustedDeviceAdministrationTools")
    private CasTrustedDeviceAdministrationTools casTrustedDeviceAdministrationTools;

    @Autowired
    @Qualifier("casOneTimeTokenAdministrationTools")
    private CasOneTimeTokenAdministrationTools casOneTimeTokenAdministrationTools;

    @Autowired
    @Qualifier("casWebAuthnAdministrationTools")
    private CasWebAuthnAdministrationTools casWebAuthnAdministrationTools;

    @Autowired
    @Qualifier("casOAuthAdministrationTools")
    private CasOAuthAdministrationTools casOAuthAdministrationTools;

    @Autowired
    @Qualifier(ConsentRepository.BEAN_NAME)
    private ConsentRepository consentRepository;

    @Autowired
    @Qualifier(ConsentDecisionBuilder.BEAN_NAME)
    private ConsentDecisionBuilder consentDecisionBuilder;

    @Test
    void verifyToolsAreSecuredByProxies() {
        assertTrue(AopUtils.isAopProxy(casServiceManagementTools));
        assertTrue(AopUtils.isAopProxy(casServiceAccessTools));
        assertTrue(AopUtils.isAopProxy(casAuditTools));
        assertTrue(AopUtils.isAopProxy(casConsentTools));
        assertTrue(AopUtils.isAopProxy(casMultifactorAuthenticationTools));
        assertTrue(AopUtils.isAopProxy(casSingleLogoutTools));
        assertTrue(AopUtils.isAopProxy(casServerStatisticsTools));
        assertTrue(AopUtils.isAopProxy(casTenantTools));
        assertTrue(AopUtils.isAopProxy(casTicketRegistryTools));
        assertTrue(AopUtils.isAopProxy(casPersonDirectoryTools));
        assertTrue(AopUtils.isAopProxy(casAuthenticationEventTools));
        assertTrue(AopUtils.isAopProxy(casTrustedDeviceTools));
        assertTrue(AopUtils.isAopProxy(casSurrogateTools));
        assertTrue(AopUtils.isAopProxy(casInterruptTools));
        assertTrue(AopUtils.isAopProxy(casAuthenticationRiskTools));
        assertTrue(AopUtils.isAopProxy(casOneTimeTokenTools));
        assertTrue(AopUtils.isAopProxy(casWebAuthnTools));
        assertTrue(AopUtils.isAopProxy(casPasswordlessTools));
        assertTrue(AopUtils.isAopProxy(casDelegatedAuthenticationTools));
        assertTrue(AopUtils.isAopProxy(casHeimdallTools));
        assertTrue(AopUtils.isAopProxy(casSettingResources));
        assertTrue(AopUtils.isAopProxy(casSettingTools));
        assertTrue(AopUtils.isAopProxy(casDeploymentTools));
        assertTrue(AopUtils.isAopProxy(casThrottleTools));
        assertTrue(AopUtils.isAopProxy(casAttributeTools));
        assertTrue(AopUtils.isAopProxy(casLoginExplanationTools));
        assertTrue(AopUtils.isAopProxy(casServiceResources));
        assertTrue(AopUtils.isAopProxy(casAdministrationTools));
        assertTrue(AopUtils.isAopProxy(casConsentAdministrationTools));
        assertTrue(AopUtils.isAopProxy(casTrustedDeviceAdministrationTools));
        assertTrue(AopUtils.isAopProxy(casOneTimeTokenAdministrationTools));
        assertTrue(AopUtils.isAopProxy(casWebAuthnAdministrationTools));
        assertTrue(AopUtils.isAopProxy(casOAuthAdministrationTools));
        Stream.of(casTicketExpirationTools, casWebflowTools, casValidationTools, casGeoLocationTools, casOAuthTools, casServiceHistoryTools,
                casPasswordManagementTools, casX509Tools, casJwtTokenTools, casOidcFederationTools, casVerifiableCredentialTools,
                casGroupMembershipTools, casServiceAdministrationTools, casNotificationAdministrationTools, casSamlIdPAdministrationTools,
                casPasswordManagementAdministrationTools)
            .forEach(tools -> assertTrue(AopUtils.isAopProxy(tools), tools::toString));
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyDeadlineForOpenWorldReadTools() throws Throwable {
        val inspectCertificate = Arrays.stream(CasX509Tools.class.getMethods())
            .filter(method -> "inspectCertificate".equals(method.getName())).findFirst().orElseThrow();
        assertTrue(CasMcpDeadlineInterceptor.isOpenWorldReadTool(inspectCertificate));
        assertTrue(AopUtils.isAopProxy(casX509Tools));
        assertTrue(Arrays.stream(CasTicketExpirationTools.class.getMethods()).noneMatch(CasMcpDeadlineInterceptor::isOpenWorldReadTool));
        assertTrue(Arrays.stream(CasSamlIdPAdministrationTools.class.getMethods()).noneMatch(CasMcpDeadlineInterceptor::isOpenWorldReadTool));

        val properties = new CasConfigurationProperties();
        properties.getMcp().setToolTimeout("PT0.2S");
        val interceptor = new CasMcpDeadlineInterceptor(new StaticListableBeanFactory(
            Map.<String, Object>of("casProperties", properties)).getBeanProvider(CasConfigurationProperties.class));
        val invocation = mock(MethodInvocation.class);
        when(invocation.getMethod()).thenReturn(inspectCertificate);
        doAnswer(_ -> SecurityContextHolder.getContext().getAuthentication().getName()).when(invocation).proceed();
        assertEquals("user", interceptor.invoke(invocation));

        doAnswer(_ -> {
            Thread.sleep(Duration.ofSeconds(10));
            return null;
        }).when(invocation).proceed();
        val failure = assertThrows(IllegalStateException.class, () -> interceptor.invoke(invocation));
        assertTrue(failure.getMessage().contains("did not answer"), failure::getMessage);

        doThrow(new AccessDeniedException("Denied")).when(invocation).proceed();
        assertThrows(AccessDeniedException.class, () -> interceptor.invoke(invocation));
    }

    /**
     * Tools that call systems outside of CAS, and tools that change CAS, may be called only so often a minute by one
     * caller; other tools, other callers and the tools a tool calls in turn are not counted, and a refused call is
     * audited as throttled.
     */
    @Test
    @WithMockUser(username = "mcplimited", roles = "MCP_OPERATOR")
    void verifyToolCallsAreRateLimited() throws Throwable {
        val inspectCertificate = Arrays.stream(CasX509Tools.class.getMethods())
            .filter(method -> "inspectCertificate".equals(method.getName())).findFirst().orElseThrow();
        val findTicket = Arrays.stream(CasTicketRegistryTools.class.getMethods())
            .filter(method -> "findTicket".equals(method.getName())).findFirst().orElseThrow();
        assertTrue(CasMcpToolRateLimitInterceptor.isLimitedTool(inspectCertificate));
        assertFalse(CasMcpToolRateLimitInterceptor.isLimitedTool(findTicket));
        assertTrue(Arrays.stream(CasAdministrationTools.class.getMethods())
            .filter(method -> "setLogLevel".equals(method.getName())).allMatch(CasMcpToolRateLimitInterceptor::isLimitedTool));

        val properties = new CasConfigurationProperties();
        properties.getMcp().setToolCallsPerMinute(2);
        val propertiesProvider = new StaticListableBeanFactory(Map.<String, Object>of("casProperties", properties))
            .getBeanProvider(CasConfigurationProperties.class);
        val interceptor = new CasMcpToolRateLimitInterceptor(propertiesProvider,
            new StaticListableBeanFactory().getBeanProvider(CasMcpSharedCounters.class));
        val limited = mock(MethodInvocation.class);
        when(limited.getMethod()).thenReturn(inspectCertificate);
        when(limited.getArguments()).thenReturn(new Object[inspectCertificate.getParameterCount()]);
        when(limited.proceed()).thenReturn("inspected");
        assertEquals("inspected", interceptor.invoke(limited));
        assertEquals("inspected", interceptor.invoke(limited));
        val refused = assertThrows(CasMcpToolRateLimitExceededException.class, () -> interceptor.invoke(limited));
        assertTrue(refused.getMessage().contains("inspectCertificate"), refused::getMessage);
        assertTrue(refused.getRetryAfter().toSeconds() >= 1 && refused.getRetryAfter().toSeconds() <= 60, refused::toString);

        val unlimited = mock(MethodInvocation.class);
        when(unlimited.getMethod()).thenReturn(findTicket);
        when(unlimited.proceed()).thenAnswer(_ -> interceptor.invoke(limited));
        assertEquals("inspected", interceptor.invoke(unlimited));
        assertEquals("inspected", interceptor.invoke(unlimited));
        assertEquals("inspected", interceptor.invoke(unlimited));

        val context = SecurityContextHolder.getContext();
        val other = SecurityContextHolder.createEmptyContext();
        other.setAuthentication(new TestingAuthenticationToken("mcpother", null, "ROLE_MCP_ADMIN"));
        SecurityContextHolder.setContext(other);
        try {
            assertEquals("inspected", interceptor.invoke(limited));
        } finally {
            SecurityContextHolder.setContext(context);
        }

        val auditor = new BaseCasMcpTests.RecordingCasMcpAuditor();
        val auditInterceptor = new CasMcpAuditInterceptor(new StaticListableBeanFactory(
            Map.<String, Object>of("casMcpAuditor", auditor)).getBeanProvider(CasMcpAuditor.class));
        val audited = mock(MethodInvocation.class);
        when(audited.getMethod()).thenReturn(inspectCertificate);
        when(audited.getArguments()).thenReturn(new Object[inspectCertificate.getParameterCount()]);
        when(audited.proceed()).thenAnswer(_ -> interceptor.invoke(limited));
        assertThrows(CasMcpToolRateLimitExceededException.class, () -> auditInterceptor.invoke(audited));
        assertEquals(CasMcpOperation.Outcome.THROTTLED, auditor.getOperations().getFirst().outcome());
        assertEquals("inspectCertificate", auditor.getOperations().getFirst().operation());

        properties.getMcp().setToolCallsPerMinute(0);
        assertEquals("inspected", interceptor.invoke(limited));

        properties.getMcp().setToolCallsPerMinute(2);
        val shared = new CasMcpSharedCounters(
            new StaticListableBeanFactory(Map.<String, Object>of("ticketRegistry", ticketRegistry)).getBeanProvider(TicketRegistry.class),
            new StaticListableBeanFactory(Map.<String, Object>of("ticketFactory", ticketFactory)).getBeanProvider(TicketFactory.class));
        val sharedProvider = new StaticListableBeanFactory(Map.<String, Object>of("casMcpSharedCounters", shared))
            .getBeanProvider(CasMcpSharedCounters.class);
        val firstNode = new CasMcpToolRateLimitInterceptor(propertiesProvider, sharedProvider);
        val secondNode = new CasMcpToolRateLimitInterceptor(propertiesProvider, sharedProvider);
        val cluster = SecurityContextHolder.createEmptyContext();
        cluster.setAuthentication(new TestingAuthenticationToken("mcpcluster-" + UUID.randomUUID(), null, "ROLE_MCP_ADMIN"));
        SecurityContextHolder.setContext(cluster);
        try {
            assertEquals("inspected", firstNode.invoke(limited));
            assertEquals("inspected", firstNode.invoke(limited));
            val elsewhere = assertThrows(CasMcpToolRateLimitExceededException.class, () -> secondNode.invoke(limited));
            assertTrue(elsewhere.getRetryAfter().toSeconds() >= 1, elsewhere::toString);
        } finally {
            SecurityContextHolder.setContext(context);
        }
    }

    /**
     * Each outermost MCP call is observed: timed by name and outcome, refused calls included, and summarized per tool by
     * the MCP sessions endpoint; calls made by a call are not observed again.
     */
    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyCallsAreObserved() throws Throwable {
        val meterRegistry = new SimpleMeterRegistry();
        val observationRegistry = ObservationRegistry.create();
        observationRegistry.observationConfig().observationHandler(new DefaultMeterObservationHandler(meterRegistry));
        val interceptor = new CasMcpObservationInterceptor(new StaticListableBeanFactory(
            Map.<String, Object>of("observationRegistry", observationRegistry)).getBeanProvider(ObservationRegistry.class));
        val findTicket = Arrays.stream(CasTicketRegistryTools.class.getMethods())
            .filter(method -> "findTicket".equals(method.getName())).findFirst().orElseThrow();
        val inspectCertificate = Arrays.stream(CasX509Tools.class.getMethods())
            .filter(method -> "inspectCertificate".equals(method.getName())).findFirst().orElseThrow();

        val nested = mock(MethodInvocation.class);
        when(nested.getMethod()).thenReturn(inspectCertificate);
        when(nested.proceed()).thenReturn("inspected");
        val found = mock(MethodInvocation.class);
        when(found.getMethod()).thenReturn(findTicket);
        when(found.proceed()).thenAnswer(_ -> interceptor.invoke(nested));
        assertEquals("inspected", interceptor.invoke(found));
        val denied = mock(MethodInvocation.class);
        when(denied.getMethod()).thenReturn(findTicket);
        when(denied.proceed()).thenThrow(new AccessDeniedException("Denied"));
        assertThrows(AccessDeniedException.class, () -> interceptor.invoke(denied));

        val succeeded = meterRegistry.find(CasMcpObservationInterceptor.OBSERVATION_NAME)
            .tags(CasMcpObservationInterceptor.KIND, "tool", CasMcpObservationInterceptor.NAME, "findTicket",
                CasMcpObservationInterceptor.OUTCOME, "success").timer();
        assertNotNull(succeeded);
        assertEquals(1, succeeded.count());
        assertNotNull(meterRegistry.find(CasMcpObservationInterceptor.OBSERVATION_NAME)
            .tags(CasMcpObservationInterceptor.NAME, "findTicket", CasMcpObservationInterceptor.OUTCOME, "denied").timer());
        assertNull(meterRegistry.find(CasMcpObservationInterceptor.OBSERVATION_NAME)
            .tags(CasMcpObservationInterceptor.NAME, "inspectCertificate").timer());

        val endpoint = new CasMcpSessionsEndpoint(new CasConfigurationProperties(), applicationContext,
            new StaticListableBeanFactory().getBeanProvider(CasMcpSessionRegistry.class),
            new StaticListableBeanFactory().getBeanProvider(CasMcpAuditor.class),
            new StaticListableBeanFactory(Map.<String, Object>of("meterRegistry", meterRegistry)).getBeanProvider(MeterRegistry.class));
        val summary = endpoint.calls().stream().filter(call -> "findTicket".equals(call.name())).findFirst().orElseThrow();
        assertEquals("tool", summary.kind());
        assertEquals(2, summary.calls());
        assertEquals(1, summary.failures());
        assertTrue(summary.maxMillis() >= summary.meanMillis() / 2, summary::toString);
    }

    /**
     * A failed call reaches observation handlers with the class name of what it threw and nothing else, so tracing never
     * sends an exception message, which can name the person looked up, to the tracing backend; the caller still gets the
     * original exception, and the failure is still timed by outcome.
     */
    @Test
    void verifyFailedCallsAreObservedWithoutTheirMessage() throws Throwable {
        val meterRegistry = new SimpleMeterRegistry();
        val recorder = new RecordingObservationHandler();
        val observationRegistry = ObservationRegistry.create();
        observationRegistry.observationConfig()
            .observationHandler(new DefaultMeterObservationHandler(meterRegistry))
            .observationHandler(recorder);
        val interceptor = new CasMcpObservationInterceptor(new StaticListableBeanFactory(
            Map.<String, Object>of("observationRegistry", observationRegistry)).getBeanProvider(ObservationRegistry.class));
        val findTicket = Arrays.stream(CasTicketRegistryTools.class.getMethods())
            .filter(method -> "findTicket".equals(method.getName())).findFirst().orElseThrow();
        val failed = mock(MethodInvocation.class);
        when(failed.getMethod()).thenReturn(findTicket);
        when(failed.proceed()).thenThrow(new IllegalStateException("uid=casuser"));

        val thrown = assertThrows(IllegalStateException.class, () -> interceptor.invoke(failed));
        assertEquals("uid=casuser", thrown.getMessage());

        assertFalse(recorder.errors.isEmpty());
        recorder.errors.forEach(error -> {
            assertEquals(IllegalStateException.class.getName(), error.getMessage());
            assertNull(error.getCause());
            assertEquals(0, error.getStackTrace().length);
            assertFalse(error.toString().contains("casuser"), error::toString);
        });
        assertFalse(recorder.stopped.isEmpty());
        recorder.stopped.forEach(context -> assertFalse(context.contains("casuser"), context));

        val timer = meterRegistry.find(CasMcpObservationInterceptor.OBSERVATION_NAME)
            .tags(CasMcpObservationInterceptor.KIND, "tool", CasMcpObservationInterceptor.NAME, "findTicket",
                CasMcpObservationInterceptor.OUTCOME, "failed", "error", "ObservedFailure").timer();
        assertNotNull(timer);
        assertEquals(1, timer.count());
    }

    @Test
    @WithMockUser(roles = "MCP_OPERATOR")
    void verifyRevokeSessions() throws Throwable {
        val username = "casuser-" + UUID.randomUUID();
        val ticketIds = new ArrayList<String>();
        for (var i = 0; i < 2; i++) {
            val ticketId = new DefaultUniqueTicketIdGenerator().getNewTicketId(TicketGrantingTicket.PREFIX);
            ticketRegistry.addTicket(new TicketGrantingTicketImpl(ticketId,
                CoreAuthenticationTestUtils.getAuthentication(username), NeverExpiresExpirationPolicy.INSTANCE));
            ticketIds.add(ticketId);
        }
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest(), new MockHttpServletResponse()));
        try {
            assertEquals("Only session references returned by findSessions are accepted",
                casAdministrationTools.revokeSessions(username, ticketIds.getFirst(), null, null).reason());
            assertNotNull(casAdministrationTools.revokeSessions("someone-else", CasMcpSessionReferences.of(ticketIds.getFirst()), null, null).reason());
            assertNotNull(ticketRegistry.getTicket(ticketIds.getFirst()));

            val reference = CasMcpSessionReferences.of(ticketIds.getFirst());
            val single = casAdministrationTools.revokeSessions(username, reference, null, null);
            assertEquals(1, single.count(), single::toString);
            assertEquals(reference, single.sessions().getFirst().sessionReference());
            assertNull(ticketRegistry.getTicket(ticketIds.getFirst()));
            assertNotNull(ticketRegistry.getTicket(ticketIds.getLast()));

            val exchange = mock(McpSyncServerExchange.class);
            val all = casAdministrationTools.revokeSessions(username, null, exchange,
                new McpSchema.CallToolRequest("revokeSessions", Map.of("username", username), Map.of("progressToken", 7)));
            assertEquals(1, all.count(), all::toString);
            verify(exchange).progressNotification(argThat(notification -> Integer.valueOf(7).equals(notification.progressToken())
                && notification.progress() == 1D && notification.total() == 1D));
            assertEquals(0, ticketRegistry.countSessionsFor(username));
            assertTrue(ticketIds.stream().noneMatch(all.toString()::contains), all::toString);
            assertEquals(0, casAdministrationTools.revokeSessions(username, null, null, null).count());
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    @WithMockUser(roles = {"MCP_ADMIN", "MCP_OPERATOR"})
    void verifyReleaseThrottledLogins() {
        val username = "throttled-" + UUID.randomUUID();
        val now = ZonedDateTime.now(Clock.systemUTC());
        for (val address : List.of("192.0.2.30", "192.0.2.31")) {
            throttledSubmissionsStore.put(ThrottledSubmission.builder()
                .id(UUID.randomUUID().toString())
                .key(address + ';' + username)
                .username(username)
                .clientIpAddress(address)
                .value(now)
                .expiration(now.plusMinutes(5))
                .build());
        }
        assertEquals("A username or a client IP address is required", casAdministrationTools.releaseThrottledLogins(null, " ", null).reason());
        assertEquals(1, casAdministrationTools.releaseThrottledLogins(' ' + username.toUpperCase(Locale.ENGLISH).replace('O', '\u00D6'),
            "192.0.2.30", null).released());
        assertEquals(1, casAdministrationTools.releaseThrottledLogins(username, null, null).released());
        assertEquals(0, casAdministrationTools.releaseThrottledLogins(username, null, null).released());
        assertEquals(0, casThrottleTools.findThrottledLogins(username, null).count());
    }

    @Test
    @WithMockUser(roles = "MCP_OPERATOR")
    void verifySetServiceEnabled() {
        val registeredService = newRegisteredService(newServiceUrl(), Map.of(), new ReturnAllAttributeReleasePolicy());
        servicesManager.save(registeredService);
        val disabled = casAdministrationTools.setServiceEnabled(registeredService.getId(), false, null);
        assertEquals(Boolean.TRUE, disabled.previouslyEnabled(), disabled::toString);
        assertEquals(Boolean.FALSE, disabled.enabled());
        assertEquals("DefaultRegisteredServiceAccessStrategy", disabled.accessStrategy());
        assertFalse(Objects.requireNonNull(servicesManager.findServiceBy(registeredService.getId()))
            .getAccessStrategy().isServiceAccessAllowed(registeredService, null));
        val enabled = casAdministrationTools.setServiceEnabled(registeredService.getId(), true, null);
        assertEquals(Boolean.FALSE, enabled.previouslyEnabled());
        assertEquals(Boolean.TRUE, enabled.enabled());

        val chained = newRegisteredService(newServiceUrl(), Map.of(), new ReturnAllAttributeReleasePolicy());
        val chain = new ChainingRegisteredServiceAccessStrategy();
        chain.addStrategy(new DefaultRegisteredServiceAccessStrategy());
        chained.setAccessStrategy(chain);
        servicesManager.save(chained);
        assertEquals(Boolean.FALSE, casAdministrationTools.setServiceEnabled(chained.getId(), false, null).enabled());

        val unchangeable = newRegisteredService(newServiceUrl(), Map.of(), new ReturnAllAttributeReleasePolicy());
        unchangeable.setAccessStrategy(new ChainingRegisteredServiceAccessStrategy());
        servicesManager.save(unchangeable);
        val unchanged = casAdministrationTools.setServiceEnabled(unchangeable.getId(), false, null);
        assertEquals("The access strategy of the application has no enabled flag", unchanged.reason());
        assertEquals(Boolean.TRUE, unchanged.enabled());
        assertEquals("No registered service has this id", casAdministrationTools.setServiceEnabled(-1, false, null).reason());
    }

    @Test
    @WithMockUser(roles = "MCP_OPERATOR")
    void verifySetLogLevel() {
        val logger = "org.apereo.cas.mcp.test." + StringUtils.remove(UUID.randomUUID().toString(), '-');
        assertNotNull(LoggerFactory.getLogger(logger));
        val changed = casAdministrationTools.setLogLevel(logger, "debug", null);
        assertNull(changed.reason(), changed::toString);
        assertEquals("DEBUG", changed.level());
        assertNotNull(changed.previousLevel());
        val reset = casAdministrationTools.setLogLevel(logger, null, null);
        assertEquals("DEBUG", reset.previousLevel(), reset::toString);
        assertEquals(changed.previousLevel(), reset.level());
        assertEquals("The level is not supported: LOUD", casAdministrationTools.setLogLevel(logger, "LOUD", null).reason());
        assertEquals("A logger name is required", casAdministrationTools.setLogLevel(" ", "INFO", null).reason());
    }

    @Test
    @WithMockUser(roles = "MCP_OPERATOR")
    void verifyWriteToolsAskForConfirmation() {
        val logger = "org.apereo.cas.mcp.test." + StringUtils.remove(UUID.randomUUID().toString(), '-');
        val exchange = mock(McpSyncServerExchange.class);
        when(exchange.getClientCapabilities()).thenReturn(new McpSchema.ClientCapabilities(null, null, null,
            new McpSchema.ClientCapabilities.Elicitation(new McpSchema.ClientCapabilities.Elicitation.Form(), null)));

        when(exchange.createElicitation(any())).thenReturn(new McpSchema.ElicitResult(McpSchema.ElicitResult.Action.DECLINE, null));
        val declined = assertThrows(CasMcpOperationNotConfirmedException.class, () -> casAdministrationTools.setLogLevel(logger, "DEBUG", exchange));
        assertTrue(declined.getMessage().contains("decline"), declined::getMessage);
        verify(exchange).createElicitation(argThat(request -> request.message().contains(logger) && request.message().contains("DEBUG")));
        val audited = findAuditedOperation("loggerName", logger);
        assertEquals(CasMcpOperation.Outcome.NOT_CONFIRMED, audited.outcome());
        assertFalse(audited.arguments().containsKey("exchange"));

        when(exchange.createElicitation(any())).thenReturn(new McpSchema.ElicitResult(McpSchema.ElicitResult.Action.ACCEPT,
            Map.of(CasMcpConfirmationInterceptor.CONFIRM_FIELD, false)));
        assertThrows(CasMcpOperationNotConfirmedException.class, () -> casAdministrationTools.setLogLevel(logger, "DEBUG", exchange));

        when(exchange.createElicitation(any())).thenThrow(new IllegalStateException("Timed out"));
        val failed = assertThrows(CasMcpOperationNotConfirmedException.class, () -> casAdministrationTools.setLogLevel(logger, "DEBUG", exchange));
        assertTrue(failed.getMessage().contains("Timed out"), failed::getMessage);

        doReturn(new McpSchema.ElicitResult(McpSchema.ElicitResult.Action.ACCEPT, Map.of(CasMcpConfirmationInterceptor.CONFIRM_FIELD, true)))
            .when(exchange).createElicitation(any());
        val changed = casAdministrationTools.setLogLevel(logger, "DEBUG", exchange);
        assertEquals("DEBUG", changed.level(), changed::toString);
        assertEquals(CasMcpOperation.Outcome.SUCCESS, findAuditedOperation("loggerName", logger).outcome());

        val unsupported = mock(McpSyncServerExchange.class);
        when(unsupported.getClientCapabilities()).thenReturn(new McpSchema.ClientCapabilities(null, null, null, null));
        val reset = casAdministrationTools.setLogLevel(logger, null, unsupported);
        assertEquals("DEBUG", reset.previousLevel(), reset::toString);
        verify(unsupported, never()).createElicitation(any());
        verify(unsupported).loggingNotification(argThat(notification -> notification.level() == McpSchema.LoggingLevel.WARNING
            && notification.data().contains(logger)));

        val request = JsonMapper.builder().build().writeValueAsString(new McpSchema.JSONRPCRequest(McpSchema.JSONRPC_VERSION,
            McpSchema.METHOD_ELICITATION_CREATE, "1", new CasMcpConfirmationInterceptor.ConfirmationRequest("Go ahead?", Map.of("type", "object"), null)));
        assertTrue(request.contains("\"mode\":\"form\"") && request.contains("\"requestedSchema\"") && !request.contains("_meta"), request);
    }

    @Test
    @WithMockUser(roles = {"MCP_ADMIN", "MCP_OPERATOR"})
    void verifyRevokeConsentDecisions() throws Throwable {
        val username = "casuser-" + UUID.randomUUID();
        val decisions = new ArrayList<Long>();
        for (var i = 0; i < 2; i++) {
            val serviceUrl = newServiceUrl();
            val decision = consentDecisionBuilder.build(RegisteredServiceTestUtils.getService(serviceUrl),
                newRegisteredService(serviceUrl, Map.of(), new ReturnAllAttributeReleasePolicy()),
                username, Map.of("mail", List.of("casuser@apereo.org")));
            decisions.add(consentRepository.storeConsentDecision(decision).getId());
        }
        assertEquals(1, casConsentAdministrationTools.revokeConsentDecisions(username, decisions.getFirst(), null).revoked());
        assertEquals("No consent decision of the person has this id",
            casConsentAdministrationTools.revokeConsentDecisions(username, decisions.getFirst(), null).reason());
        assertEquals(1, casConsentAdministrationTools.revokeConsentDecisions(username, null, null).revoked());
        assertEquals(0, casConsentTools.findConsentDecisions(username).count());
    }

    @Test
    @WithMockUser(roles = "MCP_OPERATOR")
    void verifyRemoveMultifactorDevices() {
        val username = "casuser-" + UUID.randomUUID();
        val trustRecord = MultifactorAuthenticationTrustRecord.newInstance(username, "Paris", "device-fingerprint");
        trustRecord.setId(ThreadLocalRandom.current().nextLong(1, Integer.MAX_VALUE));
        trustRecord.setRecordKey("record-key-" + username);
        mfaTrustEngine.save(trustRecord);
        assertEquals("No trusted device of the person has this id",
            casTrustedDeviceAdministrationTools.removeTrustedDevices(username, trustRecord.getId() + 1, null).reason());
        assertEquals(1, casTrustedDeviceAdministrationTools.removeTrustedDevices(username, trustRecord.getId(), null).removed());
        verify(mfaTrustEngine).remove("record-key-" + username);

        val accountId = ThreadLocalRandom.current().nextLong(1, Integer.MAX_VALUE);
        oneTimeTokenCredentialRepository.save(OneTimeTokenAccount.builder()
            .id(accountId)
            .username(username)
            .name("Work phone")
            .secretKey("secret-otp-key")
            .validationCode(918273)
            .scratchCodes(List.of())
            .registrationDate(ZonedDateTime.now(Clock.systemUTC()))
            .build());
        assertEquals("No one-time password device of the person has this id",
            casOneTimeTokenAdministrationTools.removeOneTimeTokenAccounts(username, accountId + 1, null).reason());
        assertEquals(1, casOneTimeTokenAdministrationTools.removeOneTimeTokenAccounts(username, accountId, null).removed());
        verify(oneTimeTokenCredentialRepository).delete(accountId);
        assertEquals(1, casOneTimeTokenAdministrationTools.removeOneTimeTokenAccounts(username, null, null).removed());
        verify(oneTimeTokenCredentialRepository).delete(username);

        assertEquals(0, casWebAuthnAdministrationTools.removeWebAuthnDevices(username, null).removed());
        verify(webAuthnCredentialRepository).removeAllRegistrations(username);
    }

    @Test
    @WithMockUser(roles = {"MCP_ADMIN", "MCP_OPERATOR"})
    void verifyRevokeAccountAccess() {
        val username = "casuser-" + UUID.randomUUID();
        val trustRecord = MultifactorAuthenticationTrustRecord.newInstance(username, "Paris", "device-fingerprint");
        trustRecord.setId(ThreadLocalRandom.current().nextLong(1, Integer.MAX_VALUE));
        trustRecord.setRecordKey("record-key-" + username);
        mfaTrustEngine.save(trustRecord);
        oneTimeTokenCredentialRepository.save(OneTimeTokenAccount.builder()
            .id(ThreadLocalRandom.current().nextLong(1, Integer.MAX_VALUE))
            .username(username)
            .name("Work phone")
            .secretKey("secret-otp-key")
            .validationCode(918273)
            .scratchCodes(List.of())
            .registrationDate(ZonedDateTime.now(Clock.systemUTC()))
            .build());
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest(), new MockHttpServletResponse()));
        try {
            val kept = casAccountAccessAdministrationTools.revokeAccountAccess(username, false, null, null);
            assertEquals(1, Objects.requireNonNull(kept.trustedDevices()).removed(), kept::toString);
            assertNotNull(kept.sessions());
            assertNotNull(kept.oauthTokens());
            assertNull(kept.webAuthnDevices());
            assertNull(kept.oneTimeTokenAccounts());
            assertTrue(kept.skipped().isEmpty(), kept::toString);
            assertEquals(1, casOneTimeTokenTools.findOneTimeTokenAccounts(username).count());

            val removed = casAccountAccessAdministrationTools.revokeAccountAccess(username, true, null, null);
            assertTrue(removed.multifactorRegistrationsRemoved());
            assertEquals(1, Objects.requireNonNull(removed.oneTimeTokenAccounts()).removed(), removed::toString);
            assertNotNull(removed.webAuthnDevices());
            verify(webAuthnCredentialRepository).removeAllRegistrations(username);
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    @WithMockUser(roles = "MCP_OPERATOR")
    void verifyRotateSigningKeys() {
        val rotated = casOidcAdministrationTools.rotateSigningKeys("rotate", null);
        assertNull(rotated.reason(), rotated::toString);
        assertFalse(rotated.keys().isEmpty());
        verify(oidcJsonWebKeystoreRotationService, atLeastOnce()).rotate();
        assertNull(casOidcAdministrationTools.rotateSigningKeys("REVOKE", null).reason());
        verify(oidcJsonWebKeystoreRotationService, atLeastOnce()).revoke();
        assertEquals("The action must be rotate or revoke", casOidcAdministrationTools.rotateSigningKeys("delete", null).reason());
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyLintServices() {
        val pattern = "^https://lint-" + UUID.randomUUID() + "\\.example\\.org/.*";
        val first = RegisteredServiceTestUtils.getRegisteredService(pattern);
        val second = RegisteredServiceTestUtils.getRegisteredService(pattern);
        second.setAccessStrategy(new DefaultRegisteredServiceAccessStrategy(false, false));
        second.setExpirationPolicy(new DefaultRegisteredServiceExpirationPolicy(false, LocalDate.now(ZoneOffset.UTC).minusDays(1)));
        servicesManager.save(first);
        servicesManager.save(second);

        val clientId = "client-" + UUID.randomUUID();
        val client = newOAuthClient(clientId);
        client.setTokenEndpointAuthenticationMethod("client_secret_basic");
        client.setClientSecrets(new ArrayList<>());
        client.setSupportedGrantTypes(new HashSet<>(Set.of(OAuth20GrantTypes.CLIENT_CREDENTIALS.getType())));
        client.setSupportedResponseTypes(new HashSet<>(Set.of(OAuth20ResponseTypes.CODE.getType())));
        val duplicate = newOAuthClient(clientId);
        servicesManager.save(client);
        servicesManager.save(duplicate);
        val slow = RegisteredServiceTestUtils.getRegisteredService("^https://slow-" + UUID.randomUUID() + "\\.example\\.org/(.*a){12}$");
        servicesManager.save(slow);

        val report = casServiceLintTools.lintServices();
        assertTrue(report.checkedServices() >= 4, report::toString);
        assertEquals(report.count(), report.findings().size());
        assertEquals(CasServiceLintTools.SEVERITY_ERROR, report.findings().getFirst().severity(), report::toString);
        assertLintFinding(report, "DUPLICATE_SERVICE_ID", first.getId(), second.getId());
        assertLintFinding(report, "DUPLICATE_CLIENT_ID", client.getId(), duplicate.getId());
        assertLintFinding(report, "CLIENT_WITHOUT_SECRET", client.getId());
        assertLintFinding(report, "GRANT_RESPONSE_MISMATCH", client.getId());
        assertLintFinding(report, "EXPIRED_SERVICE", second.getId());
        assertLintFinding(report, "DISABLED_SERVICE", second.getId());
        assertLintFinding(report, "SLOW_SERVICE_ID", slow.getId());
        assertTrue(report.findings().stream().noneMatch(finding -> "SLOW_SERVICE_ID".equals(finding.check())
            && finding.services().stream().anyMatch(service -> service.id() == first.getId())), report::toString);
        servicesManager.delete(slow);
        assertTrue(report.findings().stream().noneMatch(finding -> "CLIENT_WITHOUT_SECRET".equals(finding.check())
            && finding.services().stream().anyMatch(service -> service.id() == duplicate.getId())), report::toString);
    }

    private static OAuthRegisteredService newOAuthClient(final String clientId) {
        val client = new OAuthRegisteredService();
        client.setId(ThreadLocalRandom.current().nextLong(1, Integer.MAX_VALUE));
        client.setName("Client-" + client.getId());
        client.setServiceId("^https://client-" + client.getId() + "\\.example\\.org/.*");
        client.setClientId(clientId);
        return client;
    }

    private static void assertLintFinding(final CasServiceLintTools.ServiceLintReport report, final String check, final long... serviceIds) {
        assertTrue(report.findings().stream()
            .filter(finding -> check.equals(finding.check()))
            .anyMatch(finding -> Arrays.stream(serviceIds)
                .allMatch(id -> finding.services().stream().anyMatch(service -> service.id() == id))), () -> check + ": " + report);
    }

    @Test
    @WithMockUser(roles = {"MCP_ADMIN", "MCP_OPERATOR"})
    void verifyFindAndRevokeOAuthTokensOfPerson() throws Throwable {
        val username = "casuser-" + UUID.randomUUID();
        val client = "client-" + UUID.randomUUID();
        val otherClient = "client-" + UUID.randomUUID();
        addAccessToken(username, client);
        addAccessToken(username, otherClient);
        addAccessToken("someone-" + UUID.randomUUID(), client);

        assertEquals(2, casOAuthTools.findOAuthTokens(username, null).count());
        assertEquals(0, casOAuthTools.findOAuthTokens(username.toUpperCase(Locale.ROOT), null).count());
        val ofClient = casOAuthTools.findOAuthTokens(username, client);
        assertEquals(1, ofClient.count(), ofClient::toString);
        assertEquals(username, ofClient.tokens().getFirst().principal());
        assertEquals(2, casOAuthTools.findOAuthTokens(null, client).count());

        val revoked = casOAuthAdministrationTools.revokeOAuthTokens(username, client, null);
        assertEquals(1, revoked.accessTokens(), revoked::toString);
        assertEquals(List.of(otherClient), casOAuthTools.findOAuthTokens(username, null).tokens().stream()
            .map(CasOAuthTools.OAuthTokenSummary::clientId).toList());
        assertEquals(1, casOAuthTools.findOAuthTokens(null, client).count());
    }

    @Test
    void verifyTokensOfPersonAreQueriedByPrincipal() {
        val registry = mock(TicketRegistry.class);
        assertTrue(CasOAuthTools.findTokens(registry, "casuser", null).isEmpty());
        verify(registry).query(argThat(criteria -> OAuth20AccessToken.PREFIX.equals(criteria.getType()) && "casuser".equals(criteria.getPrincipal())));
        verify(registry).query(argThat(criteria -> OAuth20RefreshToken.PREFIX.equals(criteria.getType()) && "casuser".equals(criteria.getPrincipal())));
        verify(registry, never()).getTickets(any());
    }

    private void addAccessToken(final String username, final String clientId) throws Throwable {
        val authentication = CoreAuthenticationTestUtils.getAuthentication(username);
        val ticketGrantingTicket = new TicketGrantingTicketImpl(new DefaultUniqueTicketIdGenerator().getNewTicketId(TicketGrantingTicket.PREFIX),
            authentication, NeverExpiresExpirationPolicy.INSTANCE);
        val id = new DefaultUniqueTicketIdGenerator().getNewTicketId(OAuth20AccessToken.PREFIX);
        ticketRegistry.addTicket(new OAuth20DefaultAccessToken(id, RegisteredServiceTestUtils.getService("https://app.example.org/callback"),
            authentication, NeverExpiresExpirationPolicy.INSTANCE, ticketGrantingTicket, id, Set.of("openid"), clientId, Map.of(),
            OAuth20ResponseTypes.CODE, OAuth20GrantTypes.AUTHORIZATION_CODE, List.of()));
    }

    @Test
    @WithMockUser(roles = "MCP_OPERATOR")
    void verifyRevokeOAuthTokensRequiresCriteria() {
        assertEquals("A username or a client id is required", casOAuthAdministrationTools.revokeOAuthTokens(null, null, null).reason());
        val result = casOAuthAdministrationTools.revokeOAuthTokens("unknown-" + UUID.randomUUID(), null, null);
        assertEquals(0, result.accessTokens() + result.refreshTokens(), result::toString);
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyWriteToolsRequireOperatorRole() {
        assertThrows(AccessDeniedException.class, () -> casAdministrationTools.revokeSessions("casuser", null, null, null));
        assertThrows(AccessDeniedException.class, () -> casAdministrationTools.releaseThrottledLogins("casuser", null, null));
        assertThrows(AccessDeniedException.class, () -> casAdministrationTools.setServiceEnabled(1, false, null));
        assertThrows(AccessDeniedException.class, () -> casAdministrationTools.setLogLevel("org.apereo.cas", "DEBUG", null));
        assertThrows(AccessDeniedException.class, () -> casConsentAdministrationTools.revokeConsentDecisions("casuser", null, null));
        assertThrows(AccessDeniedException.class, () -> casTrustedDeviceAdministrationTools.removeTrustedDevices("casuser", null, null));
        assertThrows(AccessDeniedException.class, () -> casOneTimeTokenAdministrationTools.removeOneTimeTokenAccounts("casuser", null, null));
        assertThrows(AccessDeniedException.class, () -> casWebAuthnAdministrationTools.removeWebAuthnDevices("casuser", null));
        assertThrows(AccessDeniedException.class, () -> casOAuthAdministrationTools.revokeOAuthTokens("casuser", null, null));
        assertThrows(AccessDeniedException.class, () -> casOAuthAdministrationTools.rotateClientSecret("client", null, null, null));
        assertThrows(AccessDeniedException.class, () -> casAccountAccessAdministrationTools.revokeAccountAccess("casuser", false, null, null));
        assertThrows(AccessDeniedException.class, () -> casOidcAdministrationTools.rotateSigningKeys("rotate", null));
        assertThrows(AccessDeniedException.class, () -> casServiceAdministrationTools.saveServiceDefinition("{}", null));
        assertThrows(AccessDeniedException.class, () -> casSamlIdPAdministrationTools.refreshSamlMetadata("https://sp.example.org", null, null));
        assertThrows(AccessDeniedException.class, () -> casPasswordManagementAdministrationTools.unlockAccount("casuser", null));
        assertThrows(AccessDeniedException.class, () -> casNotificationAdministrationTools.sendTestNotification("casuser",
            CasNotificationAdministrationTools.NotificationChannel.EMAIL, "cas@example.org", null, null));
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyExplainExpiration() {
        val defaults = casTicketExpirationTools.explainExpiration(null);
        assertNull(defaults.reason(), defaults::toString);
        assertTrue(defaults.policies().stream().anyMatch(policy -> "TicketGrantingTicket".equals(policy.ticketType())), defaults::toString);
        assertTrue(defaults.policies().stream().noneMatch(CasTicketExpirationTools.TicketExpirationPolicy::overriddenByApplication));

        val serviceUrl = newServiceUrl();
        val registeredService = newRegisteredService(serviceUrl, Map.of(), new ReturnAllAttributeReleasePolicy());
        registeredService.setServiceTicketExpirationPolicy(new DefaultRegisteredServiceServiceTicketExpirationPolicy(5, "PT30S"));
        servicesManager.save(registeredService);
        val forService = casTicketExpirationTools.explainExpiration(String.valueOf(registeredService.getId()));
        assertEquals(registeredService.getId(), Objects.requireNonNull(forService.registeredService()).id());
        val serviceTicket = forService.policies().stream().filter(policy -> "ServiceTicket".equals(policy.ticketType())).findFirst().orElseThrow();
        assertTrue(serviceTicket.overriddenByApplication(), serviceTicket::toString);
        val ticketGrantingTicket = forService.policies().stream()
            .filter(policy -> "TicketGrantingTicket".equals(policy.ticketType())).findFirst().orElseThrow();
        assertFalse(ticketGrantingTicket.overriddenByApplication(), ticketGrantingTicket::toString);
        assertFalse(ticketGrantingTicket.builder().isBlank());
        assertEquals(30L, serviceTicket.timeToLiveSeconds());
        assertEquals(forService.policies().size(), casTicketExpirationTools.explainExpiration(serviceUrl + "/app").policies().size());
        assertNotNull(casTicketExpirationTools.explainExpiration("https://unknown-" + UUID.randomUUID() + ".example.org").reason());
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyDescribeLoginFlow() {
        val unknown = casWebflowTools.describeLoginFlow("unknown-" + UUID.randomUUID(), null);
        assertNotNull(unknown.reason());
        val login = casWebflowTools.describeLoginFlow(null, null);
        assertNotNull(login.startState(), login::toString);
        assertNull(login.reason(), login::toString);
        assertTrue(login.stateCount() > 0, login::toString);
        assertFalse(Objects.requireNonNull(login.states()).isEmpty());
        val start = casWebflowTools.describeLoginFlow("login", login.startState());
        assertEquals(login.startState(), Objects.requireNonNull(start.details()).getFirst().id(), start::toString);
        assertNotNull(casWebflowTools.describeLoginFlow("login", "^no-such-state$").reason());
        val slowPattern = casWebflowTools.describeLoginFlow("login", "^(.*a){12}$");
        assertTrue(Objects.requireNonNull(slowPattern.reason()).contains("too long"), slowPattern::toString);
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyPreviewValidationResponse() {
        val serviceUrl = newServiceUrl();
        servicesManager.save(newRegisteredService(serviceUrl, Map.of(), new ReturnAllAttributeReleasePolicy()));
        val cas3 = casValidationTools.previewValidationResponse("casuser", serviceUrl, null);
        assertTrue(cas3.allowed(), cas3::toString);
        assertEquals("casuser", cas3.user());
        assertEquals(List.of("casuser@apereo.org"), Objects.requireNonNull(cas3.attributes()).get("mail"));
        assertNotNull(cas3.authenticationAttributes());
        val cas1 = casValidationTools.previewValidationResponse("casuser", serviceUrl, CasValidationTools.ValidationProtocol.CAS1);
        assertEquals("casuser", cas1.user());
        assertNull(cas1.attributes());
        val saml1 = casValidationTools.previewValidationResponse("casuser", serviceUrl, CasValidationTools.ValidationProtocol.SAML1);
        assertFalse(saml1.allowed());
        assertNotNull(saml1.reason());
        val denied = newRegisteredService(newServiceUrl(), Map.of("memberOf", Set.of("nobody")), new ReturnAllAttributeReleasePolicy());
        servicesManager.save(denied);
        assertFalse(casValidationTools.previewValidationResponse("casuser", denied.getServiceId().replace(".*", "/app"), null).allowed());
        assertFalse(casValidationTools.previewValidationResponse("casuser", "https://unknown-" + UUID.randomUUID() + ".org", null).allowed());
    }

    @Test
    @WithMockUser(roles = {"MCP_ADMIN", "MCP_OPERATOR"})
    void verifySaveServiceDefinition() {
        val service = new OidcRegisteredService();
        service.setId(ThreadLocalRandom.current().nextLong(1, Integer.MAX_VALUE));
        service.setName("MCP-OIDC-" + service.getId());
        service.setServiceId("^https://oidc-" + service.getId() + ".example.org/.*");
        service.setClientId("client-" + service.getId());
        service.setClientSecret("mcp-oidc-secret-value");
        val webhook = "https://hooks:hook-password@hooks.example.org/notify?token=hook-token&mode=all";
        service.getProperties().put("webhookUrl", new DefaultRegisteredServiceProperty(webhook));
        servicesManager.save(service);

        val redacted = Objects.requireNonNull(casServiceManagementTools.findService(service.getId()));
        assertFalse(redacted.contains("mcp-oidc-secret-value"));
        assertFalse(redacted.contains("hook-password") || redacted.contains("hook-token"), redacted);
        assertTrue(redacted.contains("hooks.example.org/notify?token=<redacted>&mode=all"), redacted);
        val edited = redacted.replace(service.getName(), service.getName() + "-Edited");
        val saved = casServiceAdministrationTools.saveServiceDefinition(edited, null);
        assertTrue(saved.saved(), saved::toString);
        assertFalse(saved.created());
        val reloaded = (OidcRegisteredService) servicesManager.findServiceBy(service.getId());
        assertEquals(service.getName() + "-Edited", reloaded.getName());
        assertEquals("mcp-oidc-secret-value", reloaded.getClientSecrets().getFirst().getValue());
        assertEquals(webhook, reloaded.getProperties().get("webhookUrl").value());
        val editedAroundSecret = casServiceAdministrationTools.saveServiceDefinition(redacted.replace("hooks.example.org", "other.example.org"), null);
        assertFalse(editedAroundSecret.saved(), editedAroundSecret::toString);
        assertTrue(editedAroundSecret.errors().getFirst().contains("edited around"), editedAroundSecret::toString);

        val newId = ThreadLocalRandom.current().nextLong(Integer.MAX_VALUE, Long.MAX_VALUE);
        val created = casServiceAdministrationTools.saveServiceDefinition("""
            {"@class": "org.apereo.cas.services.CasRegisteredService", "serviceId": "^https://new-%s.example.org/.*", "name": "MCP-New", "id": %s}
            """.formatted(newId, newId), null);
        assertTrue(created.saved(), created::toString);
        assertTrue(created.created());
        assertNotNull(servicesManager.findServiceBy(newId));

        val orphan = casServiceAdministrationTools.saveServiceDefinition(redacted.replace("\"id\":" + service.getId(), "\"id\":" + (newId - 1)), null);
        assertFalse(orphan.saved(), orphan::toString);
        assertFalse(casServiceAdministrationTools.saveServiceDefinition("not json", null).saved());
        assertFalse(casServiceAdministrationTools.saveServiceDefinition("""
            {"@class": "org.apereo.cas.services.CasRegisteredService", "serviceId": "[", "name": "MCP-Bad", "id": 1}
            """, null).saved());
        val slowId = ThreadLocalRandom.current().nextLong(Integer.MAX_VALUE, Long.MAX_VALUE);
        val slow = casServiceAdministrationTools.saveServiceDefinition("""
            {"@class": "org.apereo.cas.services.CasRegisteredService", "serviceId": "^https://slow.example.org/(.*a){12}$", "name": "MCP-Slow", "id": %s}
            """.formatted(slowId), null);
        assertFalse(slow.saved(), slow::toString);
        assertEquals(List.of(CasServiceManagementTools.SLOW_PATTERN), slow.errors());
        assertNull(servicesManager.findServiceBy(slowId));
    }

    /**
     * Secrets are replaced by name, every value of a map of headers is, and URLs keep everything but their user information
     * and secret query parameters; arguments of MCP calls are recorded the same way, with ticket identifiers as references.
     */
    @Test
    void verifyRedaction() {
        val document = JsonMapper.builder().build().readTree("""
            {"clientSecret":"secret-one","bearerToken":"token-one","jwtAccessToken":true,
             "accessTokenExpirationPolicy":{"timeToKill":"PT1H"},
             "headers":{"Authorization":"Basic header-one","Content-Type":"application/json"},
             "endpoint":"https://user:password-one@api.example.org/v1?api_key=key-one&page=2",
             "sources":["ldap://cn=admin:password-two@ldap.example.org"]}
            """);
        CasMcpRedaction.redact(document);
        val redacted = document.toString();
        for (val secret : List.of("secret-one", "token-one", "header-one", "password-one", "key-one", "password-two", "application/json")) {
            assertFalse(redacted.contains(secret), redacted);
        }
        assertTrue(redacted.contains("PT1H") && redacted.contains("api.example.org/v1?api_key=<redacted>&page=2"), redacted);
        assertTrue(document.path("jwtAccessToken").asBoolean());

        assertEquals(CasMcpRedaction.REDACTED, CasMcpRedaction.redactArgument("token", "a.b.c"));
        assertEquals(CasMcpSessionReferences.of("TGT-1-mcp"), CasMcpRedaction.redactArgument("ticketId", "TGT-1-mcp"));
        val reference = CasMcpSessionReferences.of("TGT-2-mcp");
        assertEquals(reference, CasMcpRedaction.redactArgument("ticketId", reference));
        assertFalse(CasMcpRedaction.redactArgument("definition", "{\"clientSecret\":\"secret-two\"}").contains("secret-two"));
        assertEquals("casuser", CasMcpRedaction.redactArgument("username", "casuser"));
    }

    @Test
    void verifyServiceHistory() {
        val current = newRegisteredService(newServiceUrl(), Map.of(), new ReturnAllAttributeReleasePolicy());
        current.setName("MCP-History-Current");
        servicesManager.save(current);
        val older = newRegisteredService(newServiceUrl(), Map.of(), new ReturnAllAttributeReleasePolicy());
        older.setId(current.getId());
        older.setName("MCP-History-Older");
        older.setServiceId(current.getServiceId());
        val repository = mock(EntityHistoryRepository.class);
        when(repository.getHistory(any())).thenReturn(List.of(
            new HistoricalEntity(current, "2.0", LocalDateTime.now(ZoneOffset.UTC), "casadmin"),
            new HistoricalEntity(older, "1.0", LocalDateTime.now(ZoneOffset.UTC).minusDays(1), "casadmin")));
        val beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("objectVersionRepository", repository);
        val tools = new CasServiceHistoryTools(beanFactory.getBeanProvider(EntityHistoryRepository.class), servicesManager,
            new CasServiceManagementTools.RegisteredServiceParser(applicationContext));

        val history = tools.findServiceHistory(current.getId(), null);
        assertEquals(2, history.count());
        assertEquals("2.0", history.versions().getFirst().version());
        assertTrue(history.versions().getFirst().changedProperties().contains("name"), history::toString);
        assertTrue(history.versions().getLast().changedProperties().isEmpty());

        val diff = tools.diffServiceVersions(current.getId(), "1.0", "2.0");
        val name = diff.changes().stream().filter(change -> "name".equals(change.property())).findFirst().orElseThrow();
        assertEquals(CasServiceHistoryTools.ChangeKind.CHANGED, name.kind());
        assertEquals("MCP-History-Older", name.oldValue());
        assertEquals("MCP-History-Current", name.newValue());
        assertTrue(tools.diffServiceVersions(current.getId(), "2.0", null).changes().isEmpty());
        assertNotNull(tools.diffServiceVersions(current.getId(), "9.0", null).reason());
        assertNotNull(tools.findServiceHistory(Long.MAX_VALUE, null).reason());
    }

    @Test
    @WithMockUser(roles = {"MCP_ADMIN", "MCP_OPERATOR"})
    void verifyToolsWithoutTheirBackingServices() throws Exception {
        assertEquals("Service history is not configured", casServiceHistoryTools.findServiceHistory(1, null).reason());
        assertEquals("Service history is not configured", casServiceHistoryTools.diffServiceVersions(1, "1.0", null).reason());
        assertEquals("No geolocation service is configured", casGeoLocationTools.geolocateAddress("192.0.2.10").reason());
        assertEquals("A username or a client id is required", casOAuthTools.findOAuthTokens(null, " ").reason());
        assertEquals("Password management is not configured", casPasswordManagementTools.findAccountStatus("casuser").reason());
        assertEquals("Password management is not configured", casPasswordManagementAdministrationTools.unlockAccount("casuser", null).reason());
        assertEquals("OpenID Federation is not configured", casOidcFederationTools.resolveOidcTrustChain("https://rp.example.org").reason());
        assertEquals("Verifiable credential issuance is not configured",
            casVerifiableCredentialTools.findVerifiableCredentialStatus("casuser").reason());
        assertEquals("No group system is configured", casGroupMembershipTools.findGroupMemberships("casuser").reason());
        assertEquals("Heimdall is not configured", casHeimdallTools.checkAuthorization("casuser", "API", "GET", "/api", null, null, null).reason());
        val unknownEntityId = "https://sp-" + UUID.randomUUID() + ".example.org";
        assertEquals("No SAML2 service provider registration matches " + unknownEntityId,
            casSamlIdPAdministrationTools.refreshSamlMetadata(unknownEntityId, null, null).reason());
        val notification = casNotificationAdministrationTools.sendTestNotification("casuser",
            CasNotificationAdministrationTools.NotificationChannel.EMAIL, "cas@example.org", null, null);
        assertFalse(notification.sent(), notification::toString);
        assertNotNull(notification.reason(), notification::toString);

        val serviceUrl = newServiceUrl();
        servicesManager.save(newRegisteredService(serviceUrl, Map.of(), new ReturnAllAttributeReleasePolicy()));
        assertEquals("JWT service tickets are not configured", casJwtTokenTools.decodeJwtTicket("a.b.c", serviceUrl, null).reason());
        assertEquals(CasMcpRedaction.REDACTED, findAuditedOperation("service", serviceUrl).arguments().get("token"));
        assertTrue(casJwtTokenTools.decodeJwtTicket("a.b.c", "https://unknown-" + UUID.randomUUID() + ".org", null).reason().startsWith("No registered service"));

        assertNotNull(casX509Tools.inspectCertificate("not a certificate").reason());
        assertNotNull(casX509Tools.inspectCertificate("-----BEGIN PRIVATE KEY-----").reason());
        val pem = new ClassPathResource("mcp-x509-client.pem").getContentAsString(StandardCharsets.UTF_8);
        val inspection = casX509Tools.inspectCertificate(pem);
        assertEquals("X.509 authentication is not configured", inspection.reason());
        val certificate = inspection.certificates().getFirst();
        assertTrue(certificate.subject().contains("CN=casuser"), certificate::toString);
        assertEquals("1234abcd", certificate.serialNumber());
        assertTrue(certificate.subjectAlternativeNames().contains("1:casuser@apereo.org"), certificate::toString);
        assertEquals(List.of("digitalSignature", "keyEncipherment"), certificate.keyUsages());
        assertFalse(certificate.certificateAuthority());
        assertNotNull(certificate.sha256Fingerprint());
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyDescribeDeployment() {
        val deployment = casDeploymentTools.describeDeployment();
        assertFalse(deployment.casVersion().isBlank(), deployment::toString);
        assertFalse(deployment.serverName().isBlank());
        assertFalse(deployment.ticketRegistry().isBlank());
        assertTrue(deployment.features().contains("AI.mcp"), deployment::toString);
        assertFalse(deployment.attributeRepositories().isEmpty(), deployment::toString);
        assertTrue(deployment.mcpToolGroups().stream()
            .anyMatch(group -> "mcp-consent".equals(group.feature()) && group.active()
                && "CasFeatureModule.AI.mcp-consent.enabled".equals(group.property())), deployment::toString);
        assertTrue(deployment.mcpToolGroups().stream()
            .anyMatch(group -> "mcp-write".equals(group.feature()) && group.active()), deployment::toString);
        assertEquals(23, deployment.mcpToolGroups().size());
    }

    /**
     * More matching records than are returned are all counted, and the newest of them are returned, newest first. The
     * records are locked, so that they stay in the store however long ago their last failure was.
     */
    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyFindThrottledLoginsReturnsNewest() {
        val address = "198.51.100." + ThreadLocalRandom.current().nextInt(1, 250);
        val now = ZonedDateTime.now(Clock.systemUTC());
        val keys = IntStream.range(0, 105).mapToObj(index -> {
            val key = address + ";newest-" + UUID.randomUUID();
            throttledSubmissionsStore.put(ThrottledSubmission.builder()
                .id(String.valueOf(index))
                .key(key)
                .username("newest-" + index)
                .clientIpAddress(address)
                .value(now.minusSeconds(200 - index))
                .expiration(now.plusMinutes(5))
                .build());
            return key;
        }).toList();
        try {
            val result = casThrottleTools.findThrottledLogins(null, address);
            assertEquals(105, result.count(), result::toString);
            assertEquals(100, result.logins().size());
            assertEquals("newest-104", result.logins().getFirst().username());
            assertEquals("newest-5", result.logins().getLast().username());
        } finally {
            keys.forEach(throttledSubmissionsStore::remove);
        }
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyFindThrottledLogins() {
        val username = "throttled-" + UUID.randomUUID();
        val now = ZonedDateTime.now(Clock.systemUTC());
        throttledSubmissionsStore.put(ThrottledSubmission.builder()
            .id(UUID.randomUUID().toString())
            .key("192.0.2.20;" + username)
            .username(username)
            .clientIpAddress("192.0.2.20")
            .value(now.minusSeconds(30))
            .expiration(now.plusMinutes(5))
            .build());
        val otherAddress = "192.0.2." + ThreadLocalRandom.current().nextInt(100, 200);
        throttledSubmissionsStore.put(ThrottledSubmission.builder()
            .id(UUID.randomUUID().toString())
            .key(otherAddress + ";someone-" + username)
            .username("someone-" + username)
            .clientIpAddress(otherAddress)
            .value(now.minusSeconds(4))
            .build());

        val result = casThrottleTools.findThrottledLogins(' ' + username.toUpperCase(Locale.ENGLISH).replace('O', '\u00D6'), null);
        assertEquals(1, result.count(), result::toString);
        assertNull(result.reason());
        assertEquals(50, result.settings().failureThreshold());
        val login = result.logins().getFirst();
        assertEquals(username, login.username());
        assertTrue(login.throttled());
        assertNotNull(login.lockedUntil());

        val byAddress = casThrottleTools.findThrottledLogins(null, otherAddress);
        assertEquals(1, byAddress.count(), byAddress::toString);
        assertFalse(byAddress.logins().getFirst().throttled());
        assertNull(byAddress.logins().getFirst().lockedUntil());
    }

    /**
     * A failed MCP login is throttled by client address alone: its record is listed with the username it named, which is
     * not its username, so that finding that username does not list it.
     */
    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyFindThrottledLoginsShowsAttemptedUsername() {
        val address = "192.0.2." + ThreadLocalRandom.current().nextInt(200, 250);
        val attempted = "intruder-" + UUID.randomUUID();
        val key = "mcp;" + address;
        throttledSubmissionsStore.put(ThrottledSubmission.builder()
            .id(UUID.randomUUID().toString())
            .key(key)
            .clientIpAddress(address)
            .attemptedUsername(attempted)
            .failures(1)
            .value(ZonedDateTime.now(Clock.systemUTC()).minusSeconds(5))
            .build());
        try {
            val byAddress = casThrottleTools.findThrottledLogins(null, address);
            val login = byAddress.logins().stream()
                .filter(found -> attempted.equals(found.attemptedUsername()))
                .findFirst()
                .orElseThrow(() -> new AssertionError(byAddress.toString()));
            assertNull(login.username());
            assertEquals(address, login.clientIpAddress());
            assertEquals(0, casThrottleTools.findThrottledLogins(attempted, null).count());
        } finally {
            throttledSubmissionsStore.remove(key);
        }
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyFindAttributeSourcesAndDefinitions() {
        val sources = casAttributeTools.findAttributeSources("casuser");
        assertNull(sources.reason());
        assertTrue(sources.repositories().stream()
            .anyMatch(source -> source.found() && source.attributeNames().contains("mail")), sources::toString);
        assertNoSecrets(sources, "casuser@apereo.org");

        val key = "mcpEmployeeId" + UUID.randomUUID().toString().replace("-", StringUtils.EMPTY);
        attributeDefinitionStore.registerAttributeDefinition(DefaultAttributeDefinition.builder()
            .key(key)
            .name("urn:oid:" + key)
            .attribute("uid")
            .scoped(true)
            .script("groovy { return ['definition-secret'] }")
            .build());
        val definitions = casAttributeTools.findAttributeDefinitions(key.toUpperCase(Locale.ENGLISH));
        assertEquals(1, definitions.count(), definitions::toString);
        val definition = definitions.definitions().getFirst();
        assertEquals("urn:oid:" + key, definition.name());
        assertEquals("uid", definition.attribute());
        assertTrue(definition.scoped());
        assertTrue(definition.scripted());
        assertNoSecrets(definitions, "definition-secret");
        assertEquals(0, casAttributeTools.findAttributeDefinitions("no-such-definition-" + UUID.randomUUID()).count());
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyValidateServiceDefinition() {
        val serviceUrl = newServiceUrl();
        val existing = newRegisteredService(serviceUrl, Map.of(), new ReturnAllAttributeReleasePolicy());
        existing.setEvaluationOrder(100);
        servicesManager.save(existing);
        val candidateId = ThreadLocalRandom.current().nextLong(Integer.MAX_VALUE, Long.MAX_VALUE);
        val definition = """
            {
              "@class": "org.apereo.cas.services.CasRegisteredService",
              "serviceId": "%s/app.*",
              "name": "MCP-Candidate-%s",
              "id": %s,
              "evaluationOrder": 1
            }
            """.formatted(serviceUrl, candidateId, candidateId);
        val result = casServiceManagementTools.validateServiceDefinition(definition, List.of(serviceUrl + "/app/login", serviceUrl + "/other"));
        assertTrue(result.valid(), result::toString);
        assertEquals(candidateId, Objects.requireNonNull(result.service()).id());
        val app = result.urls().getFirst();
        assertTrue(app.matches());
        assertEquals(existing.getId(), Objects.requireNonNull(app.currentMatch()).id());
        assertEquals(CasServiceManagementTools.Winner.CANDIDATE, app.winner());
        val other = result.urls().getLast();
        assertFalse(other.matches());
        assertEquals(CasServiceManagementTools.Winner.EXISTING, other.winner());

        val replacing = casServiceManagementTools.validateServiceDefinition("""
            {"@class":"org.apereo.cas.services.CasRegisteredService","serviceId":"%s.*","name":"%s","id":%s}
            """.formatted(serviceUrl, existing.getName(), existing.getId()), null);
        assertTrue(replacing.warnings().stream().anyMatch(warning -> warning.startsWith("Saving would replace")), replacing::toString);
        assertTrue(replacing.warnings().stream().anyMatch(warning -> warning.startsWith("No application URLs")), replacing::toString);

        val unreadable = casServiceManagementTools.validateServiceDefinition("{\"serviceId\":", null);
        assertFalse(unreadable.valid());
        assertTrue(unreadable.errors().getFirst().startsWith("CAS cannot read"), unreadable::toString);

        val badPattern = casServiceManagementTools.validateServiceDefinition("""
            {"@class":"org.apereo.cas.services.CasRegisteredService","serviceId":"https://(unclosed","name":"Broken","id":5}
            """, null);
        assertFalse(badPattern.valid(), badPattern::toString);

        val slowPattern = casServiceManagementTools.validateServiceDefinition("""
            {"@class":"org.apereo.cas.services.CasRegisteredService","serviceId":"^https://slow.example.org/(.*a){12}$","name":"Slow","id":6}
            """, List.of("https://slow.example.org/" + "a".repeat(64) + '!'));
        assertFalse(slowPattern.valid(), slowPattern::toString);
        assertEquals(List.of(CasServiceManagementTools.SLOW_PATTERN), slowPattern.errors());
        assertTrue(slowPattern.urls().isEmpty(), slowPattern::toString);

        val slowForUrl = casServiceManagementTools.validateServiceDefinition("""
            {"@class":"org.apereo.cas.services.CasRegisteredService","serviceId":"^x{0}https://(.*a){12}$","name":"SlowForUrl","id":7}
            """, List.of("https://" + "a".repeat(64) + '!', "https://" + "a".repeat(12)));
        assertFalse(slowForUrl.valid(), slowForUrl::toString);
        assertTrue(slowForUrl.errors().getFirst().startsWith("The service id pattern takes too long to evaluate against"), slowForUrl::toString);
        assertEquals(1, slowForUrl.urls().size(), slowForUrl::toString);
        assertTrue(slowForUrl.urls().getFirst().matches(), slowForUrl::toString);
    }

    @Test
    @WithMockUser(username = "operator", roles = "MCP_ADMIN")
    void verifyExplainLogin() {
        val previousClientInfo = ClientInfoHolder.getClientInfo();
        val serviceUrl = newServiceUrl();
        servicesManager.save(newRegisteredService(serviceUrl, Map.of(), new ReturnAllAttributeReleasePolicy()));
        val deniedUrl = newServiceUrl();
        servicesManager.save(newRegisteredService(deniedUrl, Map.of("mail", Set.of("nobody@apereo.org")), new ReturnAllAttributeReleasePolicy()));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest(), new MockHttpServletResponse()));
        try {
            val explanation = casLoginExplanationTools.explainLogin("casuser", serviceUrl, null, null, null);
            assertEquals(CasLoginExplanationTools.Outcome.LOGIN_SUCCEEDS, explanation.outcome(), explanation::toString);
            assertEquals(List.of("access", "risk", "multifactor", "interrupt", "attributeRelease"),
                explanation.steps().stream().map(CasLoginExplanationTools.LoginStep::step).toList());
            assertEquals(CasLoginExplanationTools.StepStatus.SKIPPED, explanation.steps().get(1).status());
            assertEquals("casuser", explanation.steps().getLast().result().get("releasedUsername"));
            assertTrue(casMcpAuditor.getOperations().stream()
                .filter(operation -> serviceUrl.equals(operation.arguments().get("service")))
                .allMatch(operation -> "explainLogin".equals(operation.operation())));
            assertEquals("explainLogin", findAuditedOperation("service", serviceUrl).operation());

            val interrupted = casLoginExplanationTools.explainLogin("interrupted-" + UUID.randomUUID(), serviceUrl, null, null, null);
            assertEquals(CasLoginExplanationTools.Outcome.BLOCKED_BY_INTERRUPT, interrupted.outcome(), interrupted::toString);
            assertTrue(interrupted.interrupted());

            val denied = casLoginExplanationTools.explainLogin("casuser", deniedUrl, null, null, null);
            assertEquals(CasLoginExplanationTools.Outcome.ACCESS_DENIED, denied.outcome(), denied::toString);
            assertEquals(1, denied.steps().size());

            val unregistered = casLoginExplanationTools.explainLogin("casuser", "https://unknown.example.net/" + UUID.randomUUID(), null, null, null);
            assertEquals(CasLoginExplanationTools.Outcome.SERVICE_NOT_REGISTERED, unregistered.outcome());

            val risky = casLoginExplanationTools.explainLogin("unknown-" + UUID.randomUUID(), serviceUrl, "198.51.100.7", "curl", null);
            assertEquals(Boolean.TRUE, risky.risky(), risky::toString);
            assertEquals(CasLoginExplanationTools.StepStatus.TRIGGERED, risky.steps().get(1).status());
            assertEquals(TestMultifactorAuthenticationProvider.ID, risky.multifactorProvider(), risky::toString);
        } finally {
            RequestContextHolder.resetRequestAttributes();
            ClientInfoHolder.setClientInfo(previousClientInfo);
        }
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyCompletionsAndServiceResource() {
        val settings = casSettingResources.completeSettingName("server.na");
        assertTrue(settings.values().contains("cas.server.name"), settings::toString);
        assertTrue(casSettingResources.completeSettingName("s").values().isEmpty());

        val registeredService = newRegisteredService(newServiceUrl(), Map.of(), new ReturnAllAttributeReleasePolicy());
        servicesManager.save(registeredService);
        val serviceId = String.valueOf(registeredService.getId());
        assertTrue(casServiceResources.completeServiceId(serviceId).values().contains(serviceId));
        assertTrue(casServiceResources.completeServiceId(registeredService.getName()).values().contains(serviceId));

        val definition = casServiceResources.describeService(serviceId);
        assertEquals(registeredService.getServiceId(), JsonPath.read(definition, "$.serviceId"), definition);
        assertTrue(casServiceResources.describeService("not-a-number").contains("A registered service id is a number"));
        assertTrue(casServiceResources.describeService("-5").contains("No registered service has id"));
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyFindService() {
        val registeredService = RegisteredServiceTestUtils.getRegisteredService("https://tools.example.org/" + UUID.randomUUID());
        registeredService.getProperties().put("jwtAsServiceTicketSigningKey", new DefaultRegisteredServiceProperty("secret-signing-key"));
        registeredService.getProperties().put("accessTokenAsJwtSigningKeyEnabled", new DefaultRegisteredServiceProperty("true"));
        servicesManager.save(registeredService);
        val result = casServiceManagementTools.findService(registeredService.getId());
        assertNotNull(result);
        assertFalse(result.contains("secret-signing-key"), result);
        assertTrue(result.contains("<redacted>"), result);
        assertTrue(result.contains("accessTokenAsJwtSigningKeyEnabled"), result);
        assertEquals(registeredService.getId(), JsonPath.<Number>read(result, "$.id").longValue());
        assertEquals(registeredService.getServiceId(), JsonPath.read(result, "$.serviceId"));
        assertNull(casServiceManagementTools.findService(-1));
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyFindTicket() throws Throwable {
        val ticketId = new DefaultUniqueTicketIdGenerator().getNewTicketId(TicketGrantingTicket.PREFIX);
        val ticketGrantingTicket = new TicketGrantingTicketImpl(ticketId,
            CoreAuthenticationTestUtils.getAuthentication("casuser", Map.<String, List<Object>>of("memberOf", List.of("secret-group"))),
            NeverExpiresExpirationPolicy.INSTANCE);
        ticketRegistry.addTicket(ticketGrantingTicket);
        val result = casTicketRegistryTools.findTicket(ticketId, null);
        assertEquals("TicketGrantingTicketImpl", result.type(), result::toString);
        assertEquals(TicketGrantingTicket.PREFIX, result.prefix());
        assertEquals(Boolean.FALSE, result.expired());
        assertEquals(Boolean.TRUE, result.root());
        assertEquals(CasMcpSessionReferences.of(ticketId), result.sessionReference());
        val authentication = Objects.requireNonNull(result.authentication());
        assertEquals("casuser", authentication.principal());
        val attributeNames = new HashSet<String>(authentication.principalAttributeNames());
        attributeNames.addAll(authentication.authenticationAttributeNames());
        assertTrue(attributeNames.contains("memberOf"), result::toString);
        assertNoSecrets(result, "secret-group");
        assertNotNull(casTicketRegistryTools.findTicket(UUID.randomUUID().toString(), null).reason());
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyFindPerson() {
        val username = "casuser-" + UUID.randomUUID();
        val person = casPersonDirectoryTools.findPerson(username);
        assertEquals(username, person.id());
        assertNull(person.reason());
        assertEquals(List.of("casuser@apereo.org"), person.attributes().get("mail"));
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyMatchService() {
        val serviceUrl = newServiceUrl();
        val registeredService = newRegisteredService(serviceUrl, Map.of(), new ReturnAllAttributeReleasePolicy());
        servicesManager.save(registeredService);
        val result = casServiceManagementTools.matchService(serviceUrl + "/login");
        assertNotNull(result);
        assertEquals(registeredService.getId(), new RegisteredServiceJsonSerializer(applicationContext).from(result).getId());
        assertNull(casServiceManagementTools.matchService("https://unknown.example.net/" + UUID.randomUUID()));
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyFindSessions() throws Throwable {
        val username = "casuser-" + UUID.randomUUID();
        val ticketIds = new HashSet<String>();
        for (var i = 0; i < 2; i++) {
            val ticketId = new DefaultUniqueTicketIdGenerator().getNewTicketId(TicketGrantingTicket.PREFIX);
            ticketRegistry.addTicket(new TicketGrantingTicketImpl(ticketId,
                CoreAuthenticationTestUtils.getAuthentication(username), NeverExpiresExpirationPolicy.INSTANCE));
            ticketIds.add(ticketId);
        }
        val result = casTicketRegistryTools.findSessions(username);
        assertEquals(username, result.username());
        assertEquals(2L, result.count());
        val sessions = result.sessions();
        val references = ticketIds.stream().map(CasMcpSessionReferences::of).collect(Collectors.toSet());
        assertEquals(references, sessions.stream().map(CasTicketRegistryTools.SessionSummary::sessionReference).collect(Collectors.toSet()));
        assertNotNull(sessions.getFirst().authenticationHandlers());
        assertTrue(ticketIds.stream().noneMatch(result.toString()::contains), result::toString);

        val reference = references.iterator().next();
        val byReference = casTicketRegistryTools.findTicket(reference, username);
        assertEquals(reference, byReference.sessionReference(), byReference::toString);
        assertTrue(ticketIds.stream().noneMatch(byReference.toString()::contains), byReference::toString);
        assertEquals("A session reference can only be looked up with the username of the person",
            casTicketRegistryTools.findTicket(reference, null).reason());
        assertNotNull(casTicketRegistryTools.findTicket(reference, "someone-else").reason());
        assertNull(casSingleLogoutTools.previewLogout(reference, username).reason());
        assertEquals(0L, casTicketRegistryTools.findSessions("unknown-" + UUID.randomUUID()).count());
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyEvaluateAccess() {
        val allowedUrl = newServiceUrl();
        servicesManager.save(newRegisteredService(allowedUrl,
            Map.of("mail", Set.of("casuser@apereo.org")), new ReturnAllAttributeReleasePolicy()));
        val allowed = casServiceAccessTools.evaluateAccess("casuser", allowedUrl);
        assertTrue(allowed.accessAllowed());
        assertNull(allowed.reason());

        val disabledUrl = newServiceUrl();
        val disabledService = newRegisteredService(disabledUrl, Map.of(), new ReturnAllAttributeReleasePolicy());
        disabledService.setAccessStrategy(new DefaultRegisteredServiceAccessStrategy(false, true));
        servicesManager.save(disabledService);
        val disabled = casServiceAccessTools.evaluateAccess("casuser", disabledUrl);
        assertFalse(disabled.accessAllowed());
        assertNotNull(disabled.reason());
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyPreviewAttributeReleaseForUnknownService() {
        val result = casServiceAccessTools.previewAttributeRelease("casuser", "https://unknown.example.net/" + UUID.randomUUID());
        assertFalse(result.accessAllowed());
        assertNull(result.releasedAttributes());
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifySearchServices() {
        val marker = "tools-search-" + UUID.randomUUID();
        val first = newRegisteredService("https://" + marker + "-1.example.org", Map.of(), new ReturnAllAttributeReleasePolicy());
        val second = newRegisteredService("https://" + marker + "-2.example.org", Map.of(), new ReturnAllAttributeReleasePolicy());
        servicesManager.save(first);
        servicesManager.save(second);
        val result = casServiceManagementTools.searchServices(marker.toUpperCase(Locale.ENGLISH));
        assertEquals(2, result.count());
        val byId = casServiceManagementTools.searchServices(String.valueOf(first.getId()));
        assertTrue(byId.services().stream().anyMatch(service -> service.id() == first.getId()));
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyFindSessionsWithAttribute() throws Throwable {
        val group = "group-" + UUID.randomUUID();
        val ticketId = new DefaultUniqueTicketIdGenerator().getNewTicketId(TicketGrantingTicket.PREFIX);
        ticketRegistry.addTicket(new TicketGrantingTicketImpl(ticketId,
            CoreAuthenticationTestUtils.getAuthentication("casuser-" + UUID.randomUUID(),
                Map.<String, List<Object>>of("memberOf", List.of(group))), NeverExpiresExpirationPolicy.INSTANCE));
        assertEquals(1, casTicketRegistryTools.findSessionsWithAttribute("memberOf", group).count());
        assertEquals(0, casTicketRegistryTools.findSessionsWithAttribute("memberOf", "missing-" + group).count());
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyFindAuditRecordsForUnknownUser() {
        val result = casAuditTools.findAuditRecords("unknown-" + UUID.randomUUID(), null, null);
        assertEquals(0, result.count());
        assertNotNull(result.since());
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyFindConsentDecisionsForUnknownUser() {
        val result = casConsentTools.findConsentDecisions("unknown-" + UUID.randomUUID());
        assertEquals(0, result.count());
        assertNull(result.reason());
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyEvaluateMultifactorTriggers() {
        val serviceUrl = newServiceUrl();
        val registeredService = newRegisteredService(serviceUrl, Map.of(), new ReturnAllAttributeReleasePolicy());
        val policy = new DefaultRegisteredServiceMultifactorPolicy();
        policy.setMultifactorAuthenticationProviders(Set.of(TestMultifactorAuthenticationProvider.ID));
        registeredService.setMultifactorAuthenticationPolicy(policy);
        servicesManager.save(registeredService);

        assertThrows(IllegalStateException.class,
            () -> casMultifactorAuthenticationTools.evaluateMultifactorTriggers("casuser", serviceUrl, null, null, null));
        val request = new MockHttpServletRequest();
        request.addParameter("authn_method", "something-else");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request, new MockHttpServletResponse()));
        try {
            val result = casMultifactorAuthenticationTools.evaluateMultifactorTriggers("casuser", serviceUrl, null, null, null);
            assertEquals(TestMultifactorAuthenticationProvider.ID, Objects.requireNonNull(result.provider()).id());
            assertFalse(result.triggers().isEmpty());
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
        val providers = casMultifactorAuthenticationTools.listMultifactorProviders().providers();
        assertTrue(providers.stream().anyMatch(provider -> TestMultifactorAuthenticationProvider.ID.equals(provider.id())));
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyEvaluateMultifactorTriggersForClient() {
        val serviceUrl = newServiceUrl();
        servicesManager.save(newRegisteredService(serviceUrl, Map.of(), new ReturnAllAttributeReleasePolicy()));
        val previousClientInfo = ClientInfoHolder.getClientInfo();
        val operator = new ClientInfo().setClientIpAddress("203.0.113.99");
        ClientInfoHolder.setClientInfo(operator);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest(), new MockHttpServletResponse()));
        try {
            val adaptive = casMultifactorAuthenticationTools.evaluateMultifactorTriggers("casuser", serviceUrl, "198.51.100.7", "Firefox", null);
            assertEquals(TestMultifactorAuthenticationProvider.ID, Objects.requireNonNull(adaptive.provider()).id(), adaptive::toString);
            val activated = adaptive.triggers().stream()
                .filter(trigger -> "ACTIVATED".equals(trigger.outcome()))
                .map(CasMultifactorAuthenticationTools.TriggerOutcome::trigger)
                .toList();
            assertEquals(1, activated.size(), adaptive::toString);
            assertTrue(activated.getFirst().startsWith("AdaptiveMultifactorAuthenticationTrigger"), adaptive::toString);
            assertEquals("Firefox", adaptive.client().get("userAgent"));
            assertSame(operator, ClientInfoHolder.getClientInfo());

            val unknown = casMultifactorAuthenticationTools.evaluateMultifactorTriggers("casuser", serviceUrl, " ", null, null);
            assertNull(unknown.provider(), unknown::toString);
            assertNull(unknown.client().get("clientIpAddress"));
            assertSame(operator, ClientInfoHolder.getClientInfo());
        } finally {
            RequestContextHolder.resetRequestAttributes();
            ClientInfoHolder.setClientInfo(previousClientInfo);
        }
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyFindOneTimeTokenAccounts() {
        val username = "casuser-" + UUID.randomUUID();
        oneTimeTokenCredentialRepository.save(OneTimeTokenAccount.builder()
            .id(ThreadLocalRandom.current().nextLong(1, Integer.MAX_VALUE))
            .username(username)
            .name("Work phone")
            .secretKey("secret-otp-key")
            .validationCode(918273)
            .scratchCodes(List.<Number>of(55667788, 99887766))
            .source("JSON")
            .registrationDate(ZonedDateTime.now(Clock.systemUTC()).minusDays(1))
            .build());
        val result = casOneTimeTokenTools.findOneTimeTokenAccounts(username);
        assertEquals(1, result.count(), result::toString);
        val account = result.accounts().getFirst();
        assertEquals("Work phone", account.name());
        assertEquals(2, account.scratchCodesLeft());
        assertEquals("JSON", account.source());
        assertNoSecrets(result, "secret-otp-key", "918273", "55667788", "99887766");
        assertEquals(0, casOneTimeTokenTools.findOneTimeTokenAccounts("unknown-" + UUID.randomUUID()).count());
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyFindWebAuthnDevices() throws Exception {
        val username = "casuser-" + UUID.randomUUID();
        val credentialId = "ibE9wQddsF806g8uL9hDzgwLJipKhS9esD07Jmj0N98";
        val userHandle = "dXNlci1oYW5kbGUtc2VjcmV0";
        val publicKey = "cHVibGljLWtleS1zZWNyZXQ";
        webAuthnCredentialRepository.addRegistrationByUsername(username, CredentialRegistration.builder()
            .registrationTime(Instant.now(Clock.systemUTC()))
            .credentialNickname("YubiKey 5")
            .transports(new TreeSet<>(Set.of(AuthenticatorTransport.USB)))
            .discoverable(Boolean.TRUE)
            .aaguid("ea9b8d66-4d01-1d21-3ce4-b6b48cb575d4")
            .credential(RegisteredCredential.builder()
                .credentialId(ByteArray.fromBase64Url(credentialId))
                .userHandle(ByteArray.fromBase64Url(userHandle))
                .publicKeyCose(ByteArray.fromBase64Url(publicKey))
                .signatureCount(7)
                .build())
            .userIdentity(UserIdentity.builder()
                .name(username)
                .displayName("CAS")
                .id(ByteArray.fromBase64Url(userHandle))
                .build())
            .build());
        val result = casWebAuthnTools.findWebAuthnDevices(username);
        assertEquals(1, result.count(), result::toString);
        val device = result.devices().getFirst();
        assertEquals("YubiKey 5", device.nickname());
        assertEquals(List.of("usb"), device.transports());
        assertEquals(Boolean.TRUE, device.discoverable());
        assertEquals(7L, device.signatureCount());
        assertNoSecrets(result, credentialId, userHandle, publicKey);
        assertEquals(0, casWebAuthnTools.findWebAuthnDevices("unknown-" + UUID.randomUUID()).count());
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyFindPasswordlessAccount() {
        val username = "passwordless-" + UUID.randomUUID();
        val result = casPasswordlessTools.findPasswordlessAccount(username);
        val account = Objects.requireNonNull(result.account(), result::toString);
        assertEquals("j*****@example.org", account.email());
        assertEquals("********23", account.phone());
        assertTrue(account.requestPassword());
        assertEquals(List.of("Okta"), account.allowedDelegatedClients());
        assertNoSecrets(result, "jsmith@example.org", "3477464523", "attribute-secret");
        assertNotNull(casPasswordlessTools.findPasswordlessAccount("casuser").reason());
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyListIdentityProviders() {
        assertThrows(IllegalStateException.class, () -> casDelegatedAuthenticationTools.listIdentityProviders());
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest(), new MockHttpServletResponse()));
        try {
            val result = casDelegatedAuthenticationTools.listIdentityProviders();
            assertEquals(2, result.count(), result::toString);
            val providers = result.identityProviders();
            assertEquals(List.of("AnonymousClient", "Okta"), providers.stream().map(CasDelegatedAuthenticationTools.IdentityProvider::name).toList());
            val okta = providers.getLast();
            assertEquals("Okta Workforce", okta.displayName());
            assertEquals("CLIENT", okta.autoRedirectType());
            assertEquals("https://sso.example.org/cas/login?client_name=Okta", okta.callbackUrl());
            assertTrue(okta.type().startsWith("IndirectClient"), okta::toString);
            assertNoSecrets(result, "delegated-client-secret");
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyFindAuthorizableResources() {
        val result = casHeimdallTools.findAuthorizableResources("API");
        assertEquals(1, result.count(), result::toString);
        val resource = result.resources().getFirst();
        assertEquals("/api/.*", resource.pattern());
        assertEquals("GET", resource.method());
        assertEquals(List.of("read"), resource.actions());
        assertEquals(List.of("JdbcAuthorizationPolicy"), resource.policies());
        assertEquals(List.of("owner"), resource.propertyNames());
        assertNoSecrets(result, "jdbc-secret", "jdbc:hsqldb:mem:heimdall", "owner-secret");

        val unknown = casHeimdallTools.findAuthorizableResources("unknown");
        assertNotNull(unknown.reason());
        assertEquals(List.of("API"), unknown.knownNamespaces());
        assertNull(casHeimdallTools.findAuthorizableResources(null).reason());
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyDescribeSetting() {
        val setting = casSettingResources.describeSetting("cas.server.name");
        assertTrue(setting.contains("\"module\":\"cas-server-core\""), setting);
        assertTrue(setting.contains("\"defined\":false"), setting);
        assertTrue(setting.contains("\"required\":true"), setting);
        assertTrue(casSettingResources.describeSetting("cas.unknown.setting").contains("No setting is named"));
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifySearchSettings() {
        val all = casSettingTools.searchSettings("Server NAME", null);
        assertEquals(2, all.count(), all::toString);
        assertFalse(all.truncated());
        val names = all.settings().stream().map(CasSettingTools.SettingSummary::name).toList();
        assertEquals(List.of("cas.server.name", "spring.ai.mcp.server.name"), names);

        val core = casSettingTools.searchSettings("server name", "cas-server-core");
        assertEquals(1, core.count(), core::toString);
        val setting = core.settings().getFirst();
        assertEquals("cas://settings/cas.server.name", setting.uri());
        assertEquals("cas-server-core", setting.module());
        assertEquals("Full name of the CAS server.", setting.description());

        assertNotNull(casSettingTools.searchSettings("ab", null).reason());
        assertEquals(0, casSettingTools.searchSettings("no-such-setting", null).count());
    }

    @Test
    @WithMockUser(username = "operator", roles = "MCP_ADMIN")
    void verifyCallsAreAudited() {
        val username = "audited-" + UUID.randomUUID();
        casPersonDirectoryTools.findPerson(username);
        val success = findAuditedOperation("username", username);
        assertEquals("findPerson", success.operation());
        assertEquals("operator", success.operator());
        assertEquals(CasMcpOperation.Outcome.SUCCESS, success.outcome());

        val serviceUrl = newServiceUrl();
        assertThrows(IllegalStateException.class,
            () -> casMultifactorAuthenticationTools.evaluateMultifactorTriggers(username, serviceUrl, null, null, null));
        val failure = findAuditedOperation("service", serviceUrl);
        assertEquals("evaluateMultifactorTriggers", failure.operation());
        assertEquals(CasMcpOperation.Outcome.FAILED, failure.outcome());

        val settingName = "cas.audited." + UUID.randomUUID();
        casSettingResources.describeSetting(settingName);
        assertEquals(CasSettingResources.SETTING_URI_TEMPLATE, findAuditedOperation("name", settingName).operation());
    }

    @Test
    @WithMockUser(username = "intruder", roles = "USER")
    void verifyDeniedCallsAreAudited() {
        val username = "denied-" + UUID.randomUUID();
        assertThrows(AccessDeniedException.class, () -> casPersonDirectoryTools.findPerson(username));
        val denied = findAuditedOperation("username", username);
        assertEquals("intruder", denied.operator());
        assertEquals(CasMcpOperation.Outcome.DENIED, denied.outcome());
    }

    @Test
    void verifyAuditResolvers() {
        val operation = new CasMcpOperation("operator", "findPerson", Map.of("username", "casuser"), CasMcpOperation.Outcome.DENIED);
        assertEquals("operator", operation.getAuditablePrincipal());
        val audit = mock(Audit.class);
        when(audit.action()).thenReturn(CasMcpAuditor.AUDIT_ACTION);
        val joinPoint = mock(JoinPoint.class);
        when(joinPoint.getArgs()).thenReturn(new Object[]{operation});
        val actionResolver = new CasMcpOperationAuditActionResolver();
        assertEquals("MCP_TOOL_CALL_DENIED", actionResolver.resolveFrom(joinPoint, operation, audit));
        assertEquals("MCP_TOOL_CALL_FAILED", actionResolver.resolveFrom(joinPoint, new IllegalStateException(), audit));
        val resourceResolver = new CasMcpOperationAuditResourceResolver(MessageSanitizer.disabled());
        assertEquals("operation=findPerson, arguments={username=casuser}", resourceResolver.resolveFrom(joinPoint, operation)[0]);
        assertEquals("operation=findPerson, arguments={username=casuser}", resourceResolver.resolveFrom(joinPoint, new IllegalStateException())[0]);
        val sanitizing = new CasMcpOperationAuditResourceResolver(message -> message.replace("casuser", "*******"));
        assertEquals("operation=findPerson, arguments={username=*******}", sanitizing.resolveFrom(joinPoint, operation)[0]);
        val withClient = new CasMcpOperation("agent", "findPerson", Map.of(), CasMcpOperation.Outcome.SUCCESS, "mcp-agent");
        assertEquals("operation=findPerson, arguments={}, client=mcp-agent", resourceResolver.resolveFrom(joinPoint, withClient)[0]);
    }

    private CasMcpOperation findAuditedOperation(final String argument, final String value) {
        return casMcpAuditor.getOperations()
            .stream()
            .filter(operation -> value.equals(operation.arguments().get(argument)))
            .reduce((first, second) -> second)
            .orElseThrow(() -> new AssertionError("No audited MCP call has " + argument + '=' + value));
    }

    private static void assertNoSecrets(final Object result, final String... secrets) {
        val rendered = result.toString();
        for (val secret : secrets) {
            assertFalse(rendered.contains(secret), () -> "Tool result must not contain " + secret + ": " + rendered);
        }
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyPreviewLogoutAndStatistics() throws Throwable {
        val ticketId = new DefaultUniqueTicketIdGenerator().getNewTicketId(TicketGrantingTicket.PREFIX);
        ticketRegistry.addTicket(new TicketGrantingTicketImpl(ticketId,
            CoreAuthenticationTestUtils.getAuthentication("casuser-" + UUID.randomUUID()), NeverExpiresExpirationPolicy.INSTANCE));
        val logout = casSingleLogoutTools.previewLogout(ticketId, null);
        assertEquals(0, logout.count());
        assertFalse(logout.singleLogoutDisabled());
        assertNotNull(casSingleLogoutTools.previewLogout("TGT-" + UUID.randomUUID(), null).reason());

        val statistics = casServerStatisticsTools.getRegistryStatistics();
        assertTrue(Objects.requireNonNull(statistics.singleSignOnSessions()) >= 1);
        assertNotNull(statistics.ticketRegistry());
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyFindAuthenticationEvents() throws Throwable {
        val username = "casuser-" + UUID.randomUUID();
        val now = Instant.now(Clock.systemUTC());
        val recent = new CasEvent();
        recent.setType("org.apereo.cas.support.events.ticket.CasTicketGrantingTicketCreatedEvent");
        recent.setPrincipalId(username);
        recent.setCreationTime(now.minus(Duration.ofHours(1)));
        recent.putClientIpAddress("192.0.2.10");
        recent.putAgent("Firefox");
        recent.putDeviceFingerprint("secret-device-fingerprint");
        casEventRepository.save(recent);
        val old = new CasEvent();
        old.setType("org.apereo.cas.support.events.authentication.CasAuthenticationTransactionFailureEvent");
        old.setPrincipalId(username);
        old.setCreationTime(now.minus(Duration.ofDays(10)));
        casEventRepository.save(old);
        val risky = new CasEvent();
        risky.setType("org.apereo.cas.support.events.authentication.adaptive.CasRiskyAuthenticationDetectedEvent");
        risky.setPrincipalId(username);
        risky.setCreationTime(now.minus(Duration.ofHours(2)));
        risky.put(CasEvent.FIELD_RISK_SCORE, "0.75");
        risky.put(CasEvent.FIELD_RISK_THRESHOLD, "0.6");
        risky.put(CasEvent.FIELD_RISK_CALCULATORS, "[{\"calculator\":\"ipAddress\",\"score\":1,\"weight\":3.0,\"decisive\":false}]");
        casEventRepository.save(risky);

        val result = casAuthenticationEventTools.findAuthenticationEvents(username, null);
        assertEquals(2, result.count(), result::toString);
        val event = result.events().getFirst();
        assertEquals("CasTicketGrantingTicketCreatedEvent", event.type());
        assertEquals("192.0.2.10", event.clientIpAddress());
        assertEquals("Firefox", event.userAgent());
        assertNull(event.riskScore());
        assertFalse(result.toString().contains("secret-device-fingerprint"));
        val riskyEvent = result.events().getLast();
        assertEquals(0, new BigDecimal("0.75").compareTo(Objects.requireNonNull(riskyEvent.riskScore())));
        assertEquals(Double.valueOf(0.6), riskyEvent.riskThreshold());
        assertEquals(List.of(new CasAuthenticationRiskTools.CalculatorScore("ipAddress", BigDecimal.ONE, 3, false)),
            riskyEvent.riskCalculators());
        assertEquals(3, casAuthenticationEventTools.findAuthenticationEvents(username, 30).count());
    }

    @Test
    void verifyFindAuthenticationEventsWhenEventsAreOff() {
        val repository = BeanSupplier.of(CasEventRepository.class).neverMatch().otherwiseProxy().get();
        val beanFactory = new StaticListableBeanFactory(Map.<String, Object>of(CasEventRepository.BEAN_NAME, repository));
        val tools = new CasAuthenticationEventTools(beanFactory.getBeanProvider(CasEventRepository.class));
        assertEquals("Authentication events are not recorded", tools.findAuthenticationEvents("casuser", null).reason());
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyFindTrustedDevices() {
        val username = "casuser-" + UUID.randomUUID();
        val trustRecord = MultifactorAuthenticationTrustRecord.newInstance(username, "Paris", "secret-device-fingerprint");
        trustRecord.setId(ThreadLocalRandom.current().nextLong(1, Integer.MAX_VALUE));
        trustRecord.setRecordKey("secret-record-key");
        trustRecord.setMultifactorAuthenticationProvider(TestMultifactorAuthenticationProvider.ID);
        trustRecord.expireIn(1, ChronoUnit.DAYS);
        mfaTrustEngine.save(trustRecord);

        val result = casTrustedDeviceTools.findTrustedDevices(username);
        assertEquals(1, result.count(), result::toString);
        val device = result.devices().getFirst();
        assertEquals(trustRecord.getName(), device.name());
        assertEquals(TestMultifactorAuthenticationProvider.ID, device.multifactorAuthenticationProvider());
        assertFalse(device.expired());
        assertNotNull(device.expirationDate());
        assertFalse(result.toString().contains("secret-device-fingerprint"));
        assertFalse(result.toString().contains("secret-record-key"));
        assertEquals(0, casTrustedDeviceTools.findTrustedDevices("unknown-" + UUID.randomUUID()).count());
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyFindSurrogateAccounts() {
        val result = casSurrogateTools.findSurrogateAccounts("casuser", null);
        assertFalse(result.anyAccount());
        assertEquals(List.of("banderson", "jsmith"), result.accounts());
        assertNull(result.service());

        val serviceUrl = newServiceUrl();
        val forService = casSurrogateTools.findSurrogateAccounts("casuser", serviceUrl);
        assertEquals(serviceUrl, forService.service());
        assertEquals(1, forService.count());

        val wildcard = casSurrogateTools.findSurrogateAccounts("surrogate-admin", StringUtils.EMPTY);
        assertTrue(wildcard.anyAccount());
        assertEquals(List.of("jsmith"), wildcard.accounts());
    }

    @Test
    void verifyEvaluationContext() {
        val serviceUrl = newServiceUrl();
        val registeredService = newRegisteredService(serviceUrl, Map.of(), new ReturnAllAttributeReleasePolicy());
        servicesManager.save(registeredService);
        val context = casMcpEvaluationContextFactory.build("casuser", serviceUrl + "/login");
        assertEquals(serviceUrl + "/login", context.service().getId());
        assertEquals(registeredService.getId(), Objects.requireNonNull(context.registeredService()).getId());
        assertEquals("casuser", context.principal().getId());
        assertEquals(List.of("casuser@apereo.org"), context.principal().getAttributes().get("mail"));
        assertEquals("casuser", context.authentication().getPrincipal().getId());
        assertEquals("casuser", context.credential().getId());
        assertNull(casMcpEvaluationContextFactory.build("casuser", "https://unknown.example.net/" + UUID.randomUUID()).registeredService());
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyPreviewInterrupt() {
        val serviceUrl = newServiceUrl();
        servicesManager.save(newRegisteredService(serviceUrl, Map.of(), new ReturnAllAttributeReleasePolicy()));
        val username = "interrupted-" + UUID.randomUUID();
        val interrupted = casInterruptTools.previewInterrupt(username, serviceUrl);
        val outcomes = interrupted.inquirers();
        assertEquals(List.of("FailingInquirer", "TermsInquirer"), outcomes.stream().map(CasInterruptTools.InquirerOutcome::inquirer).toList());
        assertEquals(List.of("FAILED", "INTERRUPT"), outcomes.stream().map(CasInterruptTools.InquirerOutcome::outcome).toList());
        assertEquals("Interrupt endpoint is unavailable", outcomes.getFirst().error());
        val interrupt = Objects.requireNonNull(interrupted.interrupt());
        assertEquals("Accept the terms of " + serviceUrl + " as " + username, interrupt.message());
        assertTrue(interrupt.block());
        assertEquals(Map.of("Terms", "https://terms.example.org"), interrupt.links());
        assertTrue(Objects.requireNonNull(interrupted.interruptPolicy()).enabled());

        val quiet = casInterruptTools.previewInterrupt("casuser", serviceUrl);
        assertNull(quiet.interrupt());
        assertEquals(List.of("FAILED", "NO_INTERRUPT", "NO_INTERRUPT"),
            quiet.inquirers().stream().map(CasInterruptTools.InquirerOutcome::outcome).toList());
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyEvaluateAuthenticationRisk() throws Throwable {
        val username = "casuser-" + UUID.randomUUID();
        for (var i = 0; i < 2; i++) {
            val event = new CasEvent();
            event.setType(CasTicketGrantingTicketCreatedEvent.class.getName());
            event.setPrincipalId(username);
            event.setCreationTime(Instant.now(Clock.systemUTC()).minus(Duration.ofHours(i + 1)));
            event.putClientIpAddress("192.0.2.10");
            event.putAgent("Firefox");
            casEventRepository.save(event);
        }
        val serviceUrl = newServiceUrl();
        val familiar = casAuthenticationRiskTools.evaluateAuthenticationRisk(username, serviceUrl, "192.0.2.10", "Firefox", null);
        assertEquals(0, BigDecimal.ZERO.compareTo(Objects.requireNonNull(familiar.score())), familiar::toString);
        assertEquals(Boolean.FALSE, familiar.risky());
        assertEquals(Double.valueOf(0.6), familiar.threshold());
        assertEquals(List.of("ipAddress", "userAgent"),
            familiar.calculators().stream().map(CasAuthenticationRiskTools.CalculatorScore::calculator).toList());
        assertTrue(familiar.calculators().stream().allMatch(entry -> entry.weight() == 1 && !entry.decisive()));

        val unfamiliar = casAuthenticationRiskTools.evaluateAuthenticationRisk(username, serviceUrl, "198.51.100.7", "curl", "48.85,2.35");
        assertEquals(0, BigDecimal.ONE.compareTo(Objects.requireNonNull(unfamiliar.score())), unfamiliar::toString);
        assertEquals(Boolean.TRUE, unfamiliar.risky());
        assertEquals("48.85,2.35", unfamiliar.client().get("geoLocation"));

        val unknown = casAuthenticationRiskTools.evaluateAuthenticationRisk("unknown-" + UUID.randomUUID(), serviceUrl, "192.0.2.10", "Firefox", null);
        assertEquals(Boolean.TRUE, unknown.risky());
    }

    @Test
    void verifyHttpExchangeHidesCallerInput() {
        assertThrows(IllegalStateException.class, () -> casMcpEvaluationContextFactory.currentHttpExchange());
        val request = new MockHttpServletRequest();
        request.addParameter("authn_method", "mfa-duo");
        request.addHeader("X-MFA-Provider", "mfa-duo");
        request.setCookies(new Cookie("TGC", "cookie-value"));
        request.setQueryString("authn_method=mfa-duo");
        val response = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request, response));
        try {
            val exchange = casMcpEvaluationContextFactory.currentHttpExchange();
            assertSame(response, exchange.response());
            val stripped = exchange.request();
            assertNull(stripped.getParameter("authn_method"));
            assertTrue(stripped.getParameterMap().isEmpty());
            assertFalse(stripped.getParameterNames().hasMoreElements());
            assertNull(stripped.getParameterValues("authn_method"));
            assertNull(stripped.getHeader("X-MFA-Provider"));
            assertFalse(stripped.getHeaders("X-MFA-Provider").hasMoreElements());
            assertFalse(stripped.getHeaderNames().hasMoreElements());
            assertEquals(-1, stripped.getIntHeader("X-MFA-Provider"));
            assertNull(stripped.getCookies());
            assertNull(stripped.getQueryString());
            assertEquals("unknown", stripped.getRemoteAddr());

            val client = CasMcpEvaluationContextFactory.CasMcpClient.of("198.51.100.7", "Firefox", "48.85,2.35");
            val forClient = casMcpEvaluationContextFactory.currentHttpExchange(client).request();
            assertEquals("Firefox", forClient.getHeader("user-agent"));
            assertEquals(List.of("User-Agent"), Collections.list(forClient.getHeaderNames()));
            assertNull(forClient.getHeader("X-MFA-Provider"));
            assertEquals("48.85,2.35", forClient.getParameter("geolocation"));
            assertNull(forClient.getParameter("authn_method"));
            assertEquals(Set.of("geolocation"), forClient.getParameterMap().keySet());
            assertEquals("198.51.100.7", forClient.getRemoteAddr());
            assertNull(forClient.getCookies());
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    @WithMockUser(roles = "MCP_ADMIN")
    void verifyFindUnknownTenant() {
        val result = casTenantTools.findTenant("unknown-" + UUID.randomUUID());
        assertNotNull(result.reason());
        assertNotNull(result.knownTenants());
    }

    @Test
    @WithMockUser(roles = "USER")
    void verifyToolsDenyUsersWithoutRole() {
        assertThrows(AccessDeniedException.class, () -> casServiceManagementTools.findService(1));
        assertThrows(AccessDeniedException.class, () -> casTicketRegistryTools.findTicket("TGT-1", null));
        assertThrows(AccessDeniedException.class, () -> casPersonDirectoryTools.findPerson("casuser"));
        assertThrows(AccessDeniedException.class, () -> casServiceManagementTools.matchService("https://mcp.example.org"));
        assertThrows(AccessDeniedException.class, () -> casTicketRegistryTools.findSessions("casuser"));
        assertThrows(AccessDeniedException.class, () -> casServiceAccessTools.evaluateAccess("casuser", "https://mcp.example.org"));
        assertThrows(AccessDeniedException.class, () -> casServiceAccessTools.previewAttributeRelease("casuser", "https://mcp.example.org"));
        assertThrows(AccessDeniedException.class, () -> casServiceManagementTools.searchServices("mcp"));
        assertThrows(AccessDeniedException.class, () -> casTicketRegistryTools.findSessionsWithAttribute("mail", "casuser@apereo.org"));
        assertThrows(AccessDeniedException.class, () -> casAuditTools.findAuditRecords("casuser", null, null));
        assertThrows(AccessDeniedException.class, () -> casConsentTools.findConsentDecisions("casuser"));
        assertThrows(AccessDeniedException.class, () -> casMultifactorAuthenticationTools.listMultifactorProviders());
        assertThrows(AccessDeniedException.class,
            () -> casMultifactorAuthenticationTools.evaluateMultifactorTriggers("casuser", "https://mcp.example.org", null, null, null));
        assertThrows(AccessDeniedException.class, () -> casOneTimeTokenTools.findOneTimeTokenAccounts("casuser"));
        assertThrows(AccessDeniedException.class, () -> casWebAuthnTools.findWebAuthnDevices("casuser"));
        assertThrows(AccessDeniedException.class, () -> casPasswordlessTools.findPasswordlessAccount("casuser"));
        assertThrows(AccessDeniedException.class, () -> casDelegatedAuthenticationTools.listIdentityProviders());
        assertThrows(AccessDeniedException.class, () -> casHeimdallTools.findAuthorizableResources("API"));
        assertThrows(AccessDeniedException.class, () -> casSettingResources.describeSetting("cas.server.name"));
        assertThrows(AccessDeniedException.class, () -> casSettingTools.searchSettings("server", null));
        assertThrows(AccessDeniedException.class, () -> casSingleLogoutTools.previewLogout("TGT-1", null));
        assertThrows(AccessDeniedException.class, () -> casServerStatisticsTools.getRegistryStatistics());
        assertThrows(AccessDeniedException.class, () -> casTenantTools.findTenant("unknown"));
        assertThrows(AccessDeniedException.class, () -> casAuthenticationEventTools.findAuthenticationEvents("casuser", null));
        assertThrows(AccessDeniedException.class, () -> casTrustedDeviceTools.findTrustedDevices("casuser"));
        assertThrows(AccessDeniedException.class, () -> casSurrogateTools.findSurrogateAccounts("casuser", null));
        assertThrows(AccessDeniedException.class, () -> casInterruptTools.previewInterrupt("casuser", "https://mcp.example.org"));
        assertThrows(AccessDeniedException.class,
            () -> casAuthenticationRiskTools.evaluateAuthenticationRisk("casuser", "https://mcp.example.org", "192.0.2.10", "Firefox", null));
        assertThrows(AccessDeniedException.class, () -> casDeploymentTools.describeDeployment());
        assertThrows(AccessDeniedException.class, () -> casThrottleTools.findThrottledLogins("casuser", null));
        assertThrows(AccessDeniedException.class, () -> casAttributeTools.findAttributeSources("casuser"));
        assertThrows(AccessDeniedException.class, () -> casAttributeTools.findAttributeDefinitions(null));
        assertThrows(AccessDeniedException.class, () -> casServiceManagementTools.validateServiceDefinition("{}", null));
        assertThrows(AccessDeniedException.class,
            () -> casLoginExplanationTools.explainLogin("casuser", "https://mcp.example.org", null, null, null));
        assertThrows(AccessDeniedException.class, () -> casServiceResources.describeService("1"));
        assertThrows(AccessDeniedException.class, () -> casServiceResources.completeServiceId("1"));
        assertThrows(AccessDeniedException.class, () -> casServiceResources.describeServiceHistory("1"));
        assertThrows(AccessDeniedException.class, () -> casServiceResources.completeServiceHistoryId("1"));
        assertThrows(AccessDeniedException.class, () -> casDeploymentResources.describeWebflow("login"));
        assertThrows(AccessDeniedException.class, () -> casDeploymentResources.completeFlowId("lo"));
        assertThrows(AccessDeniedException.class, () -> casDeploymentResources.describeMultifactorProviders());
        assertThrows(AccessDeniedException.class, () -> casDeploymentResources.describeHealth());
        assertThrows(AccessDeniedException.class, () -> casSettingResources.completeSettingName("cas.server"));
        assertThrows(AccessDeniedException.class, () -> casTicketExpirationTools.explainExpiration(null));
        assertThrows(AccessDeniedException.class, () -> casWebflowTools.describeLoginFlow(null, null));
        assertThrows(AccessDeniedException.class, () -> casValidationTools.previewValidationResponse("casuser", "https://mcp.example.org", null));
        assertThrows(AccessDeniedException.class, () -> casGeoLocationTools.geolocateAddress("192.0.2.10"));
        assertThrows(AccessDeniedException.class, () -> casOAuthTools.findOAuthTokens("casuser", null));
        assertThrows(AccessDeniedException.class, () -> casServiceHistoryTools.findServiceHistory(1, null));
        assertThrows(AccessDeniedException.class, () -> casServiceHistoryTools.diffServiceVersions(1, "1.0", null));
        assertThrows(AccessDeniedException.class, () -> casPasswordManagementTools.findAccountStatus("casuser"));
        assertThrows(AccessDeniedException.class, () -> casX509Tools.inspectCertificate("none"));
        assertThrows(AccessDeniedException.class, () -> casJwtTokenTools.decodeJwtTicket("none", "https://mcp.example.org", null));
        assertThrows(AccessDeniedException.class, () -> casHeimdallTools.checkAuthorization("casuser", "API", "GET", "/api", null, null, null));
        assertThrows(AccessDeniedException.class, () -> casOidcFederationTools.resolveOidcTrustChain("https://rp.example.org"));
        assertThrows(AccessDeniedException.class, () -> casVerifiableCredentialTools.findVerifiableCredentialStatus("casuser"));
        assertThrows(AccessDeniedException.class, () -> casGroupMembershipTools.findGroupMemberships("casuser"));
    }

    @Test
    void verifyToolsRequireAuthentication() {
        assertThrows(AuthenticationException.class, () -> casServiceManagementTools.findService(1));
        assertThrows(AuthenticationException.class, () -> casTicketRegistryTools.findTicket("TGT-1", null));
        assertThrows(AuthenticationException.class, () -> casPersonDirectoryTools.findPerson("casuser"));
        assertThrows(AuthenticationException.class, () -> casServiceAccessTools.evaluateAccess("casuser", "https://mcp.example.org"));
    }

    private static final class RecordingObservationHandler implements ObservationHandler<Observation.Context> {
        private final List<Throwable> errors = new CopyOnWriteArrayList<>();

        private final List<String> stopped = new CopyOnWriteArrayList<>();

        @Override
        public void onError(final Observation.Context context) {
            Optional.ofNullable(context.getError()).ifPresent(errors::add);
        }

        @Override
        public void onStop(final Observation.Context context) {
            Optional.ofNullable(context.getError()).ifPresent(errors::add);
            stopped.add(context.toString());
        }

        @Override
        public boolean supportsContext(final Observation.Context context) {
            return true;
        }
    }
}
