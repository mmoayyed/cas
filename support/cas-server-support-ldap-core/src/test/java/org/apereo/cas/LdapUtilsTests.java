package org.apereo.cas;

import module java.base;
import org.apereo.cas.config.CasCoreScriptingAutoConfiguration;
import org.apereo.cas.config.CasCoreUtilAutoConfiguration;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.configuration.model.support.ldap.AbstractLdapAuthenticationProperties;
import org.apereo.cas.configuration.model.support.ldap.AbstractLdapProperties;
import org.apereo.cas.configuration.model.support.ldap.AbstractLdapSearchProperties;
import org.apereo.cas.configuration.model.support.ldap.LdapPasswordPolicyProperties;
import org.apereo.cas.configuration.model.support.ldap.LdapSearchEntryHandlersProperties;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.util.LdapConnectionFactory;
import org.apereo.cas.util.LdapUtils;
import org.apereo.cas.util.junit.EnabledIfListeningOnPort;
import org.apereo.cas.util.scripting.ScriptResourceCacheManager;
import org.apereo.cas.util.spring.ApplicationContextProvider;
import org.apereo.cas.util.spring.boot.SpringBootTestAutoConfigurations;
import com.google.common.collect.ArrayListMultimap;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.ldaptive.AnonymousBindRequest;
import org.ldaptive.BindConnectionInitializer;
import org.ldaptive.BindRequest;
import org.ldaptive.BindResponse;
import org.ldaptive.Connection;
import org.ldaptive.ConnectionFactory;
import org.ldaptive.Credential;
import org.ldaptive.DerefAliases;
import org.ldaptive.LdapAttribute;
import org.ldaptive.LdapEntry;
import org.ldaptive.LdapException;
import org.ldaptive.OperationHandle;
import org.ldaptive.ResultCode;
import org.ldaptive.SearchOperationHandle;
import org.ldaptive.SearchRequest;
import org.ldaptive.SearchResponse;
import org.ldaptive.SimpleBindRequest;
import org.ldaptive.ad.handler.ObjectGuidHandler;
import org.ldaptive.auth.AuthenticationCriteria;
import org.ldaptive.auth.AuthenticationHandlerResponse;
import org.ldaptive.auth.AuthenticationRequest;
import org.ldaptive.auth.AuthenticationResultCode;
import org.ldaptive.auth.SimpleBindAuthenticationHandler;
import org.ldaptive.auth.ext.ActiveDirectoryAuthenticationResponseHandler;
import org.ldaptive.extended.WhoAmIRequest;
import org.ldaptive.extended.WhoAmIResponseParser;
import org.ldaptive.handler.CaseChangeEntryHandler;
import org.ldaptive.sasl.GssApiBindRequest;
import org.ldaptive.sasl.Mechanism;
import org.ldaptive.sasl.QualityOfProtection;
import org.ldaptive.sasl.ScramBindRequest;
import org.ldaptive.sasl.SecurityStrength;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.StaticApplicationContext;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link LdapUtilsTests}.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@Tag("Ldap")
@ExtendWith(CasTestExtension.class)
@EnabledIfListeningOnPort(port = 10389)
@SpringBootTestAutoConfigurations
@SpringBootTest(classes = {
    CasCoreUtilAutoConfiguration.class,
    CasCoreScriptingAutoConfiguration.class
})
@EnableConfigurationProperties(CasConfigurationProperties.class)
class LdapUtilsTests {
    @Autowired
    private ConfigurableApplicationContext applicationContext;
    
    @Test
    void verifyGetBoolean() {
        val entry = new LdapEntry();
        entry.addAttributes(new LdapAttribute("attr1", "true"));
        entry.addAttributes(new LdapAttribute("attr2", StringUtils.EMPTY));
        var input = LdapUtils.getBoolean(entry, "attr1", Boolean.TRUE);
        assertTrue(input);

        input = LdapUtils.getBoolean(entry, "attr2", Boolean.TRUE);
        assertTrue(input);
    }

    @Test
    void verifyGetLong() {
        val entry = new LdapEntry();
        entry.addAttributes(new LdapAttribute("attr1", "100"));
        val input = LdapUtils.getLong(entry, "attr1", 0L);
        assertEquals(100, input);
    }

    @Test
    void verifyGetBinary() {
        val entry = new LdapEntry();
        val attr = new LdapAttribute("attr1", "100".getBytes(StandardCharsets.UTF_8));
        attr.setBinary(true);
        entry.addAttributes(attr);

        val input = LdapUtils.getString(entry, "attr1");
        assertEquals("100", input);
    }

    @Test
    void verifyEntry() throws Throwable {
        assertFalse(LdapUtils.isLdapConnectionUrl(new URI("https://github.com").toURL()));
        assertFalse(LdapUtils.containsResultEntry(null));
    }

    @Test
    void verifyFailsOp() throws Throwable {
        val factory = mock(ConnectionFactory.class);
        val wrapper = new LdapConnectionFactory(factory);
        when(factory.getConnectionConfig()).thenThrow(new IllegalArgumentException("fails"));
        when(factory.getConnection()).thenThrow(new IllegalArgumentException("fails"));
        assertFalse(wrapper.executePasswordModifyOperation(null, null, null, AbstractLdapProperties.LdapType.GENERIC));
        assertFalse(wrapper.executeModifyOperation(null, Map.of()));
        assertFalse(wrapper.executeAddOperation(new LdapEntry()));
        assertFalse(wrapper.executeDeleteOperation(new LdapEntry()));
        wrapper.close();
    }

    @Test
    void verifyScriptedFilter() {
        val appCtx = new StaticApplicationContext();
        appCtx.refresh();
        ApplicationContextProvider.holdApplicationContext(appCtx);
        assertThrows(RuntimeException.class,
            () -> LdapUtils.newLdaptiveSearchFilter("classpath:LdapFilterQuery.groovy",
                List.of("p1", "p2"), List.of("v1", "v2")));

        ApplicationContextProvider.holdApplicationContext(applicationContext);
        var filter = LdapUtils.newLdaptiveSearchFilter("classpath:LdapFilterQuery.groovy",
            List.of("p1", "p2"), List.of("v1", "v2"));
        assertNotNull(filter);
        assertNotNull(filter.getFilter());
    }

    @Test
    void verifyScriptedFilterExpiringFromCache() {
        val cacheManager = mock(ScriptResourceCacheManager.class);
        when(cacheManager.containsKey(any())).thenReturn(Boolean.TRUE);
        val appCtx = new StaticApplicationContext();
        appCtx.getBeanFactory().registerSingleton(ScriptResourceCacheManager.BEAN_NAME, cacheManager);
        appCtx.refresh();
        try {
            ApplicationContextProvider.holdApplicationContext(appCtx);
            val filter = LdapUtils.newLdaptiveSearchFilter("classpath:LdapFilterQuery.groovy", List.of("p1"), List.of("v1"));
            assertEquals("uid=something", filter.getFilter());
        } finally {
            ApplicationContextProvider.holdApplicationContext(applicationContext);
        }
    }

    @Test
    void verifyFilterByIndex() {
        val filter = LdapUtils.newLdaptiveSearchFilter("cn={0}", List.of("casuser"));
        assertTrue(filter.getParameters().containsKey("0"));
        assertTrue(filter.getParameters().containsValue("casuser"));
    }

    @Test
    void verifyLdapAuthnAnon() {
        val ldap = new Ldap();
        ldap.setLdapUrl("ldap://localhost:10389");
        ldap.setBindDn("cn=Directory Manager");
        ldap.setBindCredential("password");
        ldap.setPrincipalAttributePassword("password");
        ldap.setDerefAliases(DerefAliases.FINDING.name());
        ldap.setFailFast(false);
        ldap.setType(AbstractLdapAuthenticationProperties.AuthenticationTypes.ANONYMOUS);
        assertThrows(IllegalArgumentException.class, () -> LdapUtils.newLdaptiveAuthenticator(ldap));
        ldap.setBaseDn("ou=people,dc=example,dc=org");
        assertThrows(IllegalArgumentException.class, () -> LdapUtils.newLdaptiveAuthenticator(ldap));
        ldap.setSearchFilter("cn=invalid-user");
        assertNotNull(LdapUtils.newLdaptiveAuthenticator(ldap));
        assertNotNull(LdapUtils.newLdaptiveConnectionConfig(ldap));
    }

    @Test
    void verifyLdapAuthnDirect() {
        val ldap = new Ldap();
        ldap.setLdapUrl("ldap://localhost:10389");
        ldap.setBindDn("cn=Directory Manager");
        ldap.setBindCredential("password");
        ldap.setBaseDn("ou=people,dc=example,dc=org|ou=users,dc=example,dc=org");
        ldap.setSearchFilter("cn=invalid-user");
        ldap.setDerefAliases(DerefAliases.FINDING.name());
        ldap.setFailFast(false);
        ldap.setType(AbstractLdapAuthenticationProperties.AuthenticationTypes.DIRECT);
        assertThrows(IllegalArgumentException.class, () -> LdapUtils.newLdaptiveAuthenticator(ldap));
        ldap.setDnFormat("cn=%s,dc=example,dc=org");
        assertNotNull(LdapUtils.newLdaptiveAuthenticator(ldap));
    }

    @Test
    void verifyActiveDirectoryPasswordPolicy() {
        val ldap = new Ldap();
        ldap.setLdapUrl("ldap://localhost:10389");
        ldap.setBindDn("cn=Directory Manager");
        ldap.setBindCredential("password");
        ldap.setBaseDn("ou=people,dc=example,dc=org");
        ldap.setSearchFilter("cn=user");
        ldap.setType(AbstractLdapAuthenticationProperties.AuthenticationTypes.AD);
        ldap.setDnFormat("cn=%s,dc=example,dc=org");
        val authenticator = LdapUtils.newLdaptiveAuthenticator(ldap);
        assertNotNull(authenticator);
        val passwordPolicy = new LdapPasswordPolicyProperties()
            .setType(AbstractLdapProperties.LdapType.AD);
        val configuration = LdapUtils.createLdapPasswordPolicyConfiguration(
            passwordPolicy, authenticator, ArrayListMultimap.create());
        assertNotNull(configuration);
        val responseHandler = Arrays.stream(authenticator.getResponseHandlers()).findFirst()
            .map(ActiveDirectoryAuthenticationResponseHandler.class::cast)
            .orElseThrow();
        assertNotNull(responseHandler.getExpirationPeriod());
        assertNotNull(responseHandler.getWarningPeriod());
    }

    @Test
    void verifyActiveDirectoryPasswordPolicyWithoutExpiration() {
        val ldap = new Ldap();
        ldap.setLdapUrl("ldap://localhost:10389");
        ldap.setBindDn("cn=Directory Manager");
        ldap.setBindCredential("password");
        ldap.setBaseDn("ou=people,dc=example,dc=org");
        ldap.setSearchFilter("cn=user");
        ldap.setType(AbstractLdapAuthenticationProperties.AuthenticationTypes.AD);
        ldap.setDnFormat("cn=%s,dc=example,dc=org");
        val authenticator = LdapUtils.newLdaptiveAuthenticator(ldap);
        assertNotNull(authenticator);
        val passwordPolicy = new LdapPasswordPolicyProperties()
            .setType(AbstractLdapProperties.LdapType.AD)
            .setPasswordExpirationNumberOfDays(-1);
        val configuration = LdapUtils.createLdapPasswordPolicyConfiguration(
            passwordPolicy, authenticator, ArrayListMultimap.create());
        assertNotNull(configuration);
        val responseHandler = Arrays.stream(authenticator.getResponseHandlers()).findFirst()
            .map(ActiveDirectoryAuthenticationResponseHandler.class::cast)
            .orElseThrow();
        assertNull(responseHandler.getExpirationPeriod());
        assertNotNull(responseHandler.getWarningPeriod());
    }
    
    @Test
    void verifyLdapAuthnActiveDirectory() {
        val ldap = new Ldap();
        ldap.setLdapUrl("ldap://localhost:10389");
        ldap.setBindDn("cn=Directory Manager");
        ldap.setBindCredential("password");
        ldap.setBaseDn("ou=people,dc=example,dc=org");
        ldap.setSearchFilter("cn=invalid-user");
        ldap.setDerefAliases(DerefAliases.FINDING.name());
        ldap.setPrincipalAttributePassword("password");
        ldap.setFailFast(false);
        ldap.setType(AbstractLdapAuthenticationProperties.AuthenticationTypes.AD);
        assertThrows(IllegalArgumentException.class, () -> LdapUtils.newLdaptiveAuthenticator(ldap));
        ldap.setDnFormat("cn=%s,dc=example,dc=org");
        assertNotNull(LdapUtils.newLdaptiveAuthenticator(ldap));
    }

    @Test
    void verifyPagedSearch() throws Throwable {
        val ldap = new Ldap();
        ldap.setBaseDn("ou=people,dc=example,dc=org");
        ldap.setLdapUrl("ldap://localhost:10389");
        ldap.setBindDn("cn=Directory Manager");
        ldap.setBindCredential("password");
        ldap.setSearchFilter("cn=invalid-user");

        var factory = new LdapConnectionFactory(LdapUtils.newLdaptiveConnectionFactory(ldap));
        var response = factory.executeSearchOperation(ldap.getBaseDn(),
            LdapUtils.newLdaptiveSearchFilter(ldap.getSearchFilter()), 10, "cn");
        assertNotNull(response);
        assertFalse(LdapUtils.containsResultEntry(response));
        factory.close();

        ldap.setDisablePooling(true);
        factory = new LdapConnectionFactory(LdapUtils.newLdaptiveConnectionFactory(ldap));
        response = factory.executeSearchOperation(ldap.getBaseDn(),
            LdapUtils.newLdaptiveSearchFilter(ldap.getSearchFilter()), 10, "cn");
        assertNotNull(response);
        assertFalse(LdapUtils.containsResultEntry(response));
        factory.close();
    }

    @Test
    void verifyComparePooling() throws Throwable {
        val ldap = new Ldap();
        ldap.setBaseDn("ou=people,dc=example,dc=org|ou=users,dc=example,dc=org");
        ldap.setLdapUrl("ldap://localhost:10389");
        ldap.setBindDn("cn=Directory Manager");
        ldap.setBindCredential("password");
        ldap.setSearchFilter("cn=invalid-user");
        ldap.getValidator().setType("compare");

        val factory = new LdapConnectionFactory(LdapUtils.newLdaptivePooledConnectionFactory(ldap));
        val response = factory.executeSearchOperation(ldap.getBaseDn(),
            LdapUtils.newLdaptiveSearchFilter(ldap.getSearchFilter()), 10, "cn");
        assertNotNull(response);
        assertFalse(LdapUtils.containsResultEntry(response));

        val config1 = LdapUtils.newLdaptiveConnectionConfig(ldap);
        assertNotNull(config1);
        Arrays.stream(LdapSearchEntryHandlersProperties.SearchEntryHandlerTypes.values())
            .forEach(type -> {
                val props = new LdapSearchEntryHandlersProperties();
                props.setType(type);
                props.getCaseChange().setAttributeNameCaseChange(CaseChangeEntryHandler.CaseChange.UPPER.name());
                props.getCaseChange().setDnCaseChange(CaseChangeEntryHandler.CaseChange.UPPER.name());
                props.getCaseChange().setAttributeValueCaseChange(CaseChangeEntryHandler.CaseChange.UPPER.name());
                ldap.getSearchEntryHandlers().add(props);
                val resolver = LdapUtils.newLdaptiveSearchEntryResolver(ldap, factory.getConnectionFactory());
                assertNotNull(resolver);
            });
        factory.close();
    }

    @Test
    void verifyConnectionConfig() throws Throwable {
        val ldap = new Ldap();
        ldap.setBaseDn("ou=people,dc=example,dc=org|ou=users,dc=example,dc=org");
        ldap.setLdapUrl("ldap://localhost:10389");
        ldap.setBindDn("cn=Directory Manager");
        ldap.setBindCredential("password");
        ldap.setSearchFilter("cn=invalid-user");

        Arrays.stream(AbstractLdapProperties.LdapConnectionStrategy.values()).forEach(strategy -> {
            ldap.setConnectionStrategy(strategy.toString());
            val config = LdapUtils.newLdaptiveConnectionConfig(ldap);
            assertNotNull(config);
        });

        ldap.setDerefAliases(DerefAliases.SEARCHING.name());
        ldap.setKeystoreType(KeyStore.getDefaultType());
        ldap.setKeystorePassword("changeit");
        ldap.setKeystore(new File(System.getenv("JAVA_HOME"), "jre/lib/security/cacerts").getCanonicalPath());
        val config = LdapUtils.newLdaptiveConnectionConfig(ldap);
        assertNotNull(config);

        Arrays.stream(Mechanism.values()).forEach(mechanism -> {
            ldap.setSaslMechanism(mechanism.name());
            ldap.setSaslRealm("cas");
            ldap.setSaslMutualAuth(Boolean.FALSE);
            ldap.setSaslAuthorizationId("123456");
            ldap.setSaslQualityOfProtection(QualityOfProtection.AUTH.name());
            ldap.setSaslSecurityStrength(SecurityStrength.MEDIUM.name());

            val config1 = LdapUtils.newLdaptiveConnectionConfig(ldap);
            val initializer = assertInstanceOf(BindConnectionInitializer.class, config1.getConnectionInitializers()[0]);
            assertEquals(mechanism, initializer.getBindSaslConfig().getMechanism());
            assertEquals("cas", initializer.getBindSaslConfig().getRealm());
        });
    }

    /**
     * A pooled connection that was opened with a SASL mechanism is reset with the same mechanism, never with a simple bind.
     */
    @Test
    void verifyPooledSaslConnectionRepeatsItsBind() throws Throwable {
        val ldap = new Ldap();
        ldap.setLdapUrl("ldap://localhost:10389");
        ldap.setBindDn("casuser");
        ldap.setBindCredential("password");
        ldap.setSaslMechanism(Mechanism.SCRAM_SHA_256.name());
        ldap.setMinPoolSize(0);
        ldap.setFailFast(false);
        val factory = LdapUtils.newLdaptivePooledConnectionFactory(ldap);
        try {
            val connection = mock(Connection.class);
            when(connection.operation(any(ScramBindRequest.class)))
                .thenReturn(BindResponse.builder().resultCode(ResultCode.SUCCESS).build())
                .thenThrow(new LdapException("Connection is closed"));
            assertTrue(factory.getPassivator().apply(connection));
            assertFalse(factory.getPassivator().apply(connection));
            verify(connection, never()).operation(any(BindRequest.class));
        } finally {
            factory.close();
        }
    }

    /**
     * Mechanisms that need no bind credential, such as Kerberos with a ticket, are reset too. Otherwise the connection
     * would stay with the user who signed in on it. Nobody signs in on a connection that only searches, so it is left alone.
     */
    @Test
    void verifyPooledSaslConnectionWithoutCredentialRepeatsItsBind() throws Throwable {
        val ldap = new Ldap();
        ldap.setLdapUrl("ldap://localhost:10389");
        ldap.setSaslMechanism(Mechanism.GSSAPI.name());
        ldap.setMinPoolSize(0);
        ldap.setFailFast(false);
        val factory = LdapUtils.newLdaptivePooledConnectionFactory(ldap);
        try {
            val connection = mock(Connection.class);
            when(connection.operation(any(GssApiBindRequest.class)))
                .thenReturn(BindResponse.builder().resultCode(ResultCode.SUCCESS).build());
            assertTrue(factory.getPassivator().apply(connection));
            verify(connection).operation(any(GssApiBindRequest.class));
        } finally {
            factory.close();
        }

        val search = new LdapSearch();
        search.setLdapUrl(ldap.getLdapUrl());
        search.setSaslMechanism(ldap.getSaslMechanism());
        search.setMinPoolSize(0);
        search.setFailFast(false);
        val searchFactory = LdapUtils.newLdaptivePooledConnectionFactory(search);
        try {
            val connection = mock(Connection.class);
            assertTrue(searchFactory.getPassivator().apply(connection));
            verify(connection, never()).operation(any(GssApiBindRequest.class));
        } finally {
            searchFactory.close();
        }
    }

    /**
     * A pooled connection that was opened without credentials is anonymous again after a user signed in on it, also when the
     * directory refuses the anonymous bind; one that does not answer is dropped.
     */
    @ParameterizedTest
    @EnumSource(AbstractLdapAuthenticationProperties.AuthenticationTypes.class)
    void verifyPooledAnonymousConnectionIsReset(final AbstractLdapAuthenticationProperties.AuthenticationTypes type) throws Throwable {
        val ldap = new Ldap();
        ldap.setLdapUrl("ldap://localhost:10389");
        ldap.setType(type);
        ldap.setMinPoolSize(1);
        ldap.setMaxPoolSize(1);
        val factory = LdapUtils.newLdaptivePooledConnectionFactory(ldap);
        try {
            try (val connection = factory.getConnection()) {
                val signedIn = connection.operation(new SimpleBindRequest("cn=Directory Manager", "password")).execute();
                assertTrue(signedIn.isSuccess());
                assertFalse(whoAmI(connection).isBlank());
            }
            try (val connection = factory.getConnection()) {
                assertTrue(whoAmI(connection).isBlank());
            }

            val connection = mock(Connection.class);
            val handle = mock(OperationHandle.class);
            when(connection.operation(any(AnonymousBindRequest.class))).thenReturn(handle);
            when(handle.execute())
                .thenReturn(BindResponse.builder().resultCode(ResultCode.INAPPROPRIATE_AUTHENTICATION).build())
                .thenThrow(new LdapException("Connection is closed"));
            assertTrue(factory.getPassivator().apply(connection));
            assertFalse(factory.getPassivator().apply(connection));
        } finally {
            factory.close();
        }
    }

    /**
     * Without credentials of its own, a direct bind reads the entry of the user on the connection the user signed in on,
     * and with the configured handlers.
     */
    @ParameterizedTest
    @EnumSource(value = AbstractLdapAuthenticationProperties.AuthenticationTypes.class, names = {"AD", "DIRECT"})
    void verifyEntryIsReadAsUser(final AbstractLdapAuthenticationProperties.AuthenticationTypes type) throws Throwable {
        val ldap = new Ldap();
        ldap.setLdapUrl("ldap://localhost:10389");
        ldap.setType(type);
        ldap.setDnFormat("cn=%s,dc=example,dc=org");
        ldap.setBaseDn("dc=example,dc=org");
        ldap.setSearchFilter("cn={user}");
        ldap.setMinPoolSize(0);
        ldap.setFailFast(false);
        val handlers = new LdapSearchEntryHandlersProperties();
        handlers.setType(LdapSearchEntryHandlersProperties.SearchEntryHandlerTypes.OBJECT_GUID);
        ldap.getSearchEntryHandlers().add(handlers);

        val authenticator = LdapUtils.newLdaptiveAuthenticator(ldap);
        val factory = ((SimpleBindAuthenticationHandler) authenticator.getAuthenticationHandler()).getConnectionFactory();
        try {
            val handle = mock(SearchOperationHandle.class, RETURNS_SELF);
            doReturn(SearchResponse.builder()
                .resultCode(ResultCode.SUCCESS)
                .entry(LdapEntry.builder().dn("cn=casuser,dc=example,dc=org").build())
                .build()).when(handle).execute();
            val connection = mock(Connection.class);
            when(connection.operation(any(SearchRequest.class))).thenReturn(handle);

            val criteria = new AuthenticationCriteria("cn=casuser,dc=example,dc=org",
                new AuthenticationRequest("casuser", new Credential("password")));
            val response = new AuthenticationHandlerResponse(BindResponse.builder().resultCode(ResultCode.SUCCESS).build(),
                AuthenticationResultCode.AUTHENTICATION_HANDLER_SUCCESS, connection);
            val entry = authenticator.getEntryResolver().resolve(criteria, response);
            assertEquals("cn=casuser,dc=example,dc=org", entry.getDn());
            verify(handle).onEntry(any(ObjectGuidHandler.class));
        } finally {
            factory.close();
        }
    }

    /**
     * With credentials of its own, by simple bind or SASL, a direct bind reads the entry with those.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void verifyEntryIsReadWithBindCredentials(final boolean saslBind) throws Throwable {
        val ldap = new Ldap();
        ldap.setLdapUrl("ldap://localhost:10389");
        ldap.setType(AbstractLdapAuthenticationProperties.AuthenticationTypes.DIRECT);
        ldap.setDnFormat("cn=%s,dc=example,dc=org");
        ldap.setBaseDn("dc=example,dc=org");
        ldap.setSearchFilter("cn={user}");
        ldap.setMinPoolSize(0);
        ldap.setFailFast(false);
        if (saslBind) {
            ldap.setSaslMechanism(Mechanism.EXTERNAL.name());
        } else {
            ldap.setBindDn("cn=Directory Manager");
            ldap.setBindCredential("password");
        }

        val authenticator = LdapUtils.newLdaptiveAuthenticator(ldap);
        val factory = ((SimpleBindAuthenticationHandler) authenticator.getAuthenticationHandler()).getConnectionFactory();
        try {
            val connection = mock(Connection.class);
            val criteria = new AuthenticationCriteria("cn=unknown,dc=example,dc=org",
                new AuthenticationRequest("unknown", new Credential("password")));
            val response = new AuthenticationHandlerResponse(BindResponse.builder().resultCode(ResultCode.SUCCESS).build(),
                AuthenticationResultCode.AUTHENTICATION_HANDLER_SUCCESS, connection);
            assertNull(authenticator.getEntryResolver().resolve(criteria, response));
            verifyNoInteractions(connection);
        } finally {
            factory.close();
        }
    }

    private static String whoAmI(final Connection connection) throws LdapException {
        return Strings.CI.removeStart(WhoAmIResponseParser.parse(connection.operation(new WhoAmIRequest()).execute()), "dn:");
    }

    private static final class Ldap extends AbstractLdapAuthenticationProperties {
        @Serial
        private static final long serialVersionUID = 7979417317490698363L;
    }

    private static final class LdapSearch extends AbstractLdapSearchProperties {
        @Serial
        private static final long serialVersionUID = 2650287451392210437L;
    }
}
