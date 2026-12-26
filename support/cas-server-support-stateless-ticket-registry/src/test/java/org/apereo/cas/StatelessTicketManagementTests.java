package org.apereo.cas;

import module java.base;
import org.apereo.cas.authentication.AuthenticationHandler;
import org.apereo.cas.authentication.AuthenticationManager;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.authentication.Credential;
import org.apereo.cas.authentication.handler.support.SimpleTestUsernamePasswordAuthenticationHandler;
import org.apereo.cas.authentication.principal.Principal;
import org.apereo.cas.config.CasStatelessTicketRegistryAutoConfiguration;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.ticket.InvalidTicketException;
import org.apereo.cas.ticket.ProxyGrantingTicketImpl;
import org.apereo.cas.ticket.ProxyTicketImpl;
import org.apereo.cas.ticket.ServiceTicket;
import org.apereo.cas.ticket.Ticket;
import org.apereo.cas.ticket.TicketGrantingTicketImpl;
import org.apereo.cas.ticket.TransientSessionTicketImpl;
import org.apereo.cas.ticket.expiration.NeverExpiresExpirationPolicy;
import org.apereo.cas.ticket.proxy.ProxyTicket;
import org.apereo.cas.ticket.registry.DefaultEncodedTicket;
import org.apereo.cas.ticket.registry.compact.TicketCompactor;
import org.apereo.cas.ticket.tracking.TicketTrackingPolicy;
import org.apereo.cas.util.RandomUtils;
import org.apereo.cas.util.crypto.CipherExecutor;
import org.apereo.cas.validation.CasProtocolValidationSpecification;
import lombok.val;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.apache.logging.log4j.core.layout.PatternLayout;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.awaitility.Awaitility.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * This is {@link StatelessTicketManagementTests}.
 *
 * @author Misagh Moayyed
 * @since 7.0.0
 */
@Tag("CAS")
@ImportAutoConfiguration(CasStatelessTicketRegistryAutoConfiguration.class)
class StatelessTicketManagementTests extends AbstractCentralAuthenticationServiceTests {
    @Autowired
    @Qualifier("statelessTicketRegistryCipherExecutor")
    private CipherExecutor statelessTicketRegistryCipherExecutor;

    @Autowired
    @Qualifier("casSingleAuthenticationProtocolValidationSpecification")
    private CasProtocolValidationSpecification casSingleAuthenticationProtocolValidationSpecification;

    @Autowired
    @Qualifier("casAlwaysSatisfiedProtocolValidationSpecification")
    private CasProtocolValidationSpecification casAlwaysSatisfiedProtocolValidationSpecification;

    @Test
    void verifyStatelessCipher() {
        val value = UUID.randomUUID().toString();
        val encoded = statelessTicketRegistryCipherExecutor.encode(value.getBytes(StandardCharsets.UTF_8));
        val decoded = (byte[]) statelessTicketRegistryCipherExecutor.decode(encoded);
        assertEquals(value, new String(decoded, StandardCharsets.UTF_8));
    }

    /**
     * A stateless service ticket carries only the user's authentication, so one granted from a proxy-granting ticket would
     * pass for a ticket the user obtained by logging in: only proxy tickets are granted from it.
     *
     * @throws Throwable the throwable
     */
    @Test
    void verifyServiceTicketIsNotGrantedFromProxyGrantingTicket() throws Throwable {
        val ctx = CoreAuthenticationTestUtils.getAuthenticationResult(getAuthenticationSystemSupport());
        val ticketGrantingTicket = getCentralAuthenticationService().createTicketGrantingTicket(ctx);
        val serviceTicket = getCentralAuthenticationService().grantServiceTicket(ticketGrantingTicket.getId(), getService(), ctx);
        val proxyContext = CoreAuthenticationTestUtils.getAuthenticationResult(getAuthenticationSystemSupport());
        val proxyGrantingTicket = getCentralAuthenticationService().createProxyGrantingTicket(serviceTicket.getId(), proxyContext);
        assertThrows(InvalidTicketException.class,
            () -> getCentralAuthenticationService().grantServiceTicket(proxyGrantingTicket.getId(), getService(), ctx));
        val proxyTicket = getCentralAuthenticationService().grantProxyTicket(proxyGrantingTicket.getId(), getService());
        assertInstanceOf(ProxyTicket.class, getTicketRegistry().getTicket(proxyTicket.getId()));
    }

    /**
     * A stateless proxy ticket expands with only the authentication of the user, so the assertion of its validation has a
     * single authentication, as that of a service ticket does; the validation specification of {@code /serviceValidate}
     * must still refuse it, while that of {@code /proxyValidate} accepts it.
     *
     * @throws Throwable the throwable
     */
    @Test
    void verifyStatelessProxyTicketIsRefusedByServiceValidation() throws Throwable {
        val ctx = CoreAuthenticationTestUtils.getAuthenticationResult(getAuthenticationSystemSupport());
        val ticketGrantingTicket = getCentralAuthenticationService().createTicketGrantingTicket(ctx);
        val serviceTicket = getCentralAuthenticationService().grantServiceTicket(ticketGrantingTicket.getId(), getService(), ctx);
        val proxyContext = CoreAuthenticationTestUtils.getAuthenticationResult(getAuthenticationSystemSupport());
        val proxyGrantingTicket = getCentralAuthenticationService().createProxyGrantingTicket(serviceTicket.getId(), proxyContext);
        val proxyTicket = getCentralAuthenticationService().grantProxyTicket(proxyGrantingTicket.getId(), getService());
        assertTrue(proxyTicket.isStateless());

        val assertion = getCentralAuthenticationService().validateServiceTicket(proxyTicket.getId(), getService());
        assertEquals(1, assertion.getChainedAuthentications().size());
        val request = new MockHttpServletRequest();
        assertFalse(casSingleAuthenticationProtocolValidationSpecification.isSatisfiedBy(assertion, request));
        assertTrue(casAlwaysSatisfiedProtocolValidationSpecification.isSatisfiedBy(assertion, request));

        val serviceTicketAssertion = getCentralAuthenticationService().validateServiceTicket(
            getCentralAuthenticationService().grantServiceTicket(ticketGrantingTicket.getId(), getService(), ctx).getId(), getService());
        assertTrue(casSingleAuthenticationProtocolValidationSpecification.isSatisfiedBy(serviceTicketAssertion, request));
    }

    @Test
    void verifyGrantServiceTicketAndValidate() throws Throwable {
        val service = RegisteredServiceTestUtils.getService("eduPersonTest");
        val ctx = CoreAuthenticationTestUtils.getAuthenticationResult(getAuthenticationSystemSupport(), service);
        val ticketGrantingTicket = getCentralAuthenticationService().createTicketGrantingTicket(ctx);
        assertTrue(ticketGrantingTicket.isStateless());
        val serviceTicket = getCentralAuthenticationService().grantServiceTicket(ticketGrantingTicket.getId(), service, ctx);
        assertTrue(serviceTicket.isStateless());
        assertTrue(serviceTicket.getId().length() < TicketCompactor.MAXIMUM_TICKET_LENGTH);

        val validatedAssertion = getCentralAuthenticationService().validateServiceTicket(serviceTicket.getId(), service);
        assertNotNull(validatedAssertion);
        assertTrue(validatedAssertion.isStateless());
        assertEquals(1, validatedAssertion.getChainedAuthentications().size());
        assertTrue(validatedAssertion.getContext().containsKey(Principal.class.getName()));
        assertFalse(validatedAssertion.getContext().containsKey(TicketGrantingTicketImpl.class.getName()));

        val authentication = validatedAssertion.getPrimaryAuthentication();
        assertTrue(authentication.getSuccesses().containsKey(SimpleTestUsernamePasswordAuthenticationHandler.class.getSimpleName()));
        assertTrue(authentication.getAttributes().containsKey(AuthenticationHandler.SUCCESSFUL_AUTHENTICATION_HANDLERS));
        assertTrue(authentication.getAttributes().containsKey(AuthenticationManager.AUTHENTICATION_METHOD_ATTRIBUTE));
        assertTrue(authentication.getAttributes().containsKey(Credential.CREDENTIAL_TYPE_ATTRIBUTE));
        assertEquals("developer", authentication.getPrincipal().getId());
        val attributes = authentication.getPrincipal().getAttributes();
        assertTrue(attributes.containsKey("groupMembership"));
        assertTrue(attributes.containsKey("mail"));
        assertTrue(attributes.containsKey("uid"));
        assertTrue(attributes.containsKey("eduPersonAffiliation"));
        assertTrue(attributes.containsKey("binaryAttribute"));
    }

    /**
     * Loggers may be asynchronous, as they are with the context selector of {@code cas-server-core-logging-api}, so the
     * warning reaches the appender on another thread. Both tickets are validated first and the warning for the long ticket
     * is awaited; since events are delivered in order, a warning for the ticket at the limit would have arrived before it.
     */
    @Test
    void verifyTicketsLongerThanMaximumLengthAreReported() {
        val compactor = applicationContext.getBean("serviceTicketCompactor", TicketCompactor.class);
        val messages = new CopyOnWriteArrayList<String>();
        val appender = new AbstractAppender("StatelessTicketManagementTestsAppender",
            null, PatternLayout.createDefaultLayout(), true, Property.EMPTY_ARRAY) {
            @Override
            public void append(final LogEvent event) {
                messages.add(event.getMessage().getFormattedMessage());
            }
        };
        appender.start();
        val context = LoggerContext.getContext(false);
        val loggerConfig = new LoggerConfig(TicketCompactor.class.getName(), Level.WARN, false);
        loggerConfig.addAppender(appender, Level.WARN, null);
        context.getConfiguration().addLogger(loggerConfig.getName(), loggerConfig);
        context.updateLoggers();
        try {
            val ticketPrefix = ServiceTicket.PREFIX + RandomUtils.randomAlphanumeric(8);
            val ticketAtLimit = ticketPrefix + '-' + RandomUtils.randomAlphanumeric((int) TicketCompactor.MAXIMUM_TICKET_LENGTH - ticketPrefix.length() - 1);
            assertEquals(TicketCompactor.MAXIMUM_TICKET_LENGTH, ticketAtLimit.length());
            compactor.validate(new DefaultEncodedTicket(ticketAtLimit, ticketPrefix));
            val longTicket = ticketAtLimit + 'A';
            compactor.validate(new DefaultEncodedTicket(longTicket, ticketPrefix));
            await().atMost(Duration.ofSeconds(10)).until(() -> messages.stream().anyMatch(message -> message.contains(ticketPrefix)));
            assertEquals(1, messages.stream().filter(message -> message.contains(ticketPrefix)).count());
            assertTrue(messages.stream().noneMatch(message -> message.contains(longTicket)));
        } finally {
            context.getConfiguration().removeLogger(loggerConfig.getName());
            appender.stop();
            context.updateLoggers();
        }
    }

    @ParameterizedTest
    @MethodSource("ticketProvider")
    void verifyTicketCompactors(final Ticket ticket) throws Throwable {
        val compactors = applicationContext.getBeansOfType(TicketCompactor.class).values();
        for (val compactor : compactors) {
            if (compactor.getTicketType().isAssignableFrom(ticket.getClass())) {
                if (compactor.getMaximumTicketLength() > 0) {
                    assertEquals(TicketCompactor.MAXIMUM_TICKET_LENGTH, compactor.getMaximumTicketLength());
                }
                val compacted = compactor.compact(ticket);
                assertNotNull(compacted);
                val expanded = compactor.expand(compacted);
                assertNotNull(expanded);
            }
        }
    }

    static Stream<Arguments> ticketProvider() {
        val service = RegisteredServiceTestUtils.getService("eduPersonTest");
        val authentication = RegisteredServiceTestUtils.getAuthentication(UUID.randomUUID().toString());
        val ticketGrantingTicket = new TicketGrantingTicketImpl(UUID.randomUUID().toString(), authentication, NeverExpiresExpirationPolicy.INSTANCE);
        val serviceTicket = ticketGrantingTicket.grantServiceTicket(UUID.randomUUID().toString(),
            service, NeverExpiresExpirationPolicy.INSTANCE, true, TicketTrackingPolicy.noOp());

        val properties = new HashMap<String, Serializable>(CoreAuthenticationTestUtils.getAttributes());
        properties.put("url", RegisteredServiceTestUtils.CONST_TEST_URL2);
        val transientTicket = new TransientSessionTicketImpl(UUID.randomUUID().toString(),
            NeverExpiresExpirationPolicy.INSTANCE, service, properties);
        val proxyGrantingTicket = new ProxyGrantingTicketImpl(UUID.randomUUID().toString(),
            service, ticketGrantingTicket, authentication, NeverExpiresExpirationPolicy.INSTANCE);
        val proxyTicket = new ProxyTicketImpl(UUID.randomUUID().toString(),
            ticketGrantingTicket, service, false, NeverExpiresExpirationPolicy.INSTANCE);

        return Stream.of(
            arguments(Named.of(ticketGrantingTicket.getPrefix() + ' ' + ticketGrantingTicket.getId(), ticketGrantingTicket)),
            arguments(Named.of(serviceTicket.getPrefix() + ' ' + serviceTicket.getId(), serviceTicket)),
            arguments(Named.of(transientTicket.getPrefix() + ' ' + transientTicket.getId(), transientTicket)),
            arguments(Named.of(proxyGrantingTicket.getPrefix() + ' ' + proxyGrantingTicket.getId(), proxyGrantingTicket)),
            arguments(Named.of(proxyTicket.getPrefix() + ' ' + proxyTicket.getId(), proxyTicket))
        );
    }
}
