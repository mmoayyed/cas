package org.apereo.cas.web.support;

import module java.base;
import org.apereo.cas.adaptors.ldap.LdapIntegrationTestsOperations;
import org.apereo.cas.config.CasLdapThrottlingAutoConfiguration;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.util.RandomUtils;
import org.apereo.cas.util.junit.EnabledIfListeningOnPort;
import com.unboundid.ldap.sdk.Attribute;
import com.unboundid.ldap.sdk.LDAPConnection;
import lombok.val;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.ldaptive.BindConnectionInitializer;
import org.ldaptive.Credential;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.NestedTestConfiguration;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link LdapThrottledSubmissionReceiverTests}.
 *
 * @author Misagh Moayyed
 * @since 6.6.0
 */
@SpringBootTest(classes = {
    CasLdapThrottlingAutoConfiguration.class,
    BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class
},
    properties = {
        "cas.authn.throttle.ldap.ldap-url=ldap://localhost:11389",
        "cas.authn.throttle.ldap.base-dn=ou=people,dc=example,dc=org",
        "cas.authn.throttle.ldap.search-filter=(cn={0})",
        "cas.authn.throttle.ldap.bind-dn=cn=admin,dc=example,dc=org",
        "cas.authn.throttle.ldap.bind-credential=P@ssw0rd",
        "cas.authn.throttle.ldap.account-locked-attribute=postalCode"
    })
@Tag("LdapAuthentication")
@ExtendWith(CasTestExtension.class)
@EnabledIfListeningOnPort(port = 11389)
class LdapThrottledSubmissionReceiverTests {
    private static final int LDAP_PORT = 11389;

    @Autowired
    @Qualifier("ldapThrottledSubmissionReceiver")
    private ThrottledSubmissionReceiver ldapThrottledSubmissionReceiver;
    
    @BeforeAll
    public static void bootstrap() throws Exception {
        val localhost = new LDAPConnection("localhost", LDAP_PORT,
            "cn=admin,dc=example,dc=org", "P@ssw0rd");
        LdapIntegrationTestsOperations.populateEntries(localhost,
            new ClassPathResource("ldif/openldap-throttle.ldif").getInputStream(),
            "ou=people,dc=example,dc=org",
            new BindConnectionInitializer("cn=admin,dc=example,dc=org", new Credential("P@ssw0rd")));
    }

    @BeforeEach
    void setClientInfo() {
        ClientInfoHolder.setClientInfo(ClientInfo.from(new MockHttpServletRequest()));
    }

    /**
     * A filter already enclosed in parentheses is used as configured, and with no account-locked value defined the
     * account gets the time of the lock as a generalized time, as the password policy expects.
     *
     * @throws Exception in case the directory cannot be read
     */
    @Test
    void verifyOperation() throws Exception {
        assertDoesNotThrow(() -> {
            val submission = ThrottledSubmission.builder().username("throttled").build();
            ldapThrottledSubmissionReceiver.receive(submission);
        });
        try (val connection = new LDAPConnection("localhost", LDAP_PORT, "cn=admin,dc=example,dc=org", "P@ssw0rd")) {
            val entry = connection.getEntry("cn=throttled,ou=people,dc=example,dc=org", "postalCode");
            val lockedAt = entry.getAttributeValue("postalCode");
            assertTrue(lockedAt.matches("\\d{14}Z"), lockedAt);
            val time = LocalDateTime.parse(lockedAt, DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'")).toInstant(ZoneOffset.UTC);
            assertTrue(Duration.between(time, Instant.now(Clock.systemUTC())).abs().toMinutes() < 5);
        }
    }

    /**
     * A throttle made in a tenant locks the account like any other, since a tenant authenticates against the
     * directory of CAS unless configured otherwise and any client can name a tenant: naming one must not avoid the lock.
     *
     * @throws Exception in case the directory cannot be read
     */
    @Test
    void verifyThrottleInTenantIsLocked() throws Exception {
        val cn = "tenant-" + RandomUtils.randomAlphabetic(8).toLowerCase(Locale.ROOT);
        val dn = "cn=%s,ou=people,dc=example,dc=org".formatted(cn);
        try (val connection = new LDAPConnection("localhost", LDAP_PORT, "cn=admin,dc=example,dc=org", "P@ssw0rd")) {
            connection.add(dn,
                new Attribute("objectClass", "top", "person", "organizationalPerson", "inetOrgPerson"),
                new Attribute("cn", cn), new Attribute("sn", cn), new Attribute("postalCode", "PostalCodeQuestion"));
            try {
                ldapThrottledSubmissionReceiver.receive(ThrottledSubmission.builder().username(cn).tenant("shire").build());
                assertNotEquals("PostalCodeQuestion", connection.getEntry(dn, "postalCode").getAttributeValue("postalCode"));
            } finally {
                connection.delete(dn);
            }
        }
    }

    @Test
    void verifySubmissionWithoutUsername() {
        assertDoesNotThrow(() -> ldapThrottledSubmissionReceiver.receive(ThrottledSubmission.builder().key("1.2.3.4").build()));
    }

    /**
     * A filter written without parentheses is enclosed in them, and a defined account-locked value is written as is.
     */
    @Nested
    @NestedTestConfiguration(NestedTestConfiguration.EnclosingConfiguration.OVERRIDE)
    @SpringBootTest(classes = {
        CasLdapThrottlingAutoConfiguration.class,
        BaseThrottledSubmissionHandlerInterceptorAdapterTests.SharedTestConfiguration.class
    },
        properties = {
            "cas.authn.throttle.ldap.ldap-url=ldap://localhost:11389",
            "cas.authn.throttle.ldap.base-dn=ou=people,dc=example,dc=org",
            "cas.authn.throttle.ldap.search-filter=cn={0}",
            "cas.authn.throttle.ldap.bind-dn=cn=admin,dc=example,dc=org",
            "cas.authn.throttle.ldap.bind-credential=P@ssw0rd",
            "cas.authn.throttle.ldap.account-locked-attribute=roomNumber",
            "cas.authn.throttle.ldap.account-locked-value=true"
        })
    @ExtendWith(CasTestExtension.class)
    class FilterWithoutParenthesesTests {
        @Autowired
        @Qualifier("ldapThrottledSubmissionReceiver")
        private ThrottledSubmissionReceiver ldapThrottledSubmissionReceiver;

        @Test
        void verifyOperation() throws Exception {
            ldapThrottledSubmissionReceiver.receive(ThrottledSubmission.builder().username("throttled").build());
            try (val connection = new LDAPConnection("localhost", LDAP_PORT, "cn=admin,dc=example,dc=org", "P@ssw0rd")) {
                val entry = connection.getEntry("cn=throttled,ou=people,dc=example,dc=org", "roomNumber");
                assertEquals("true", entry.getAttributeValue("roomNumber"));
            }
        }
    }
}
