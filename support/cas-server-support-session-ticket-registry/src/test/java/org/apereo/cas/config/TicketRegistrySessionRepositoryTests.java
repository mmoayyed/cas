package org.apereo.cas.config;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.session.TicketRegistrySession;
import org.apereo.cas.session.TicketRegistrySessionRepository;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.ticket.InvalidTicketException;
import org.apereo.cas.ticket.Ticket;
import org.apereo.cas.ticket.TicketFactory;
import org.apereo.cas.ticket.TransientSessionTicket;
import org.apereo.cas.ticket.TransientSessionTicketFactory;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.util.spring.DirectObjectProvider;
import org.apereo.cas.util.spring.boot.SpringBootTestAutoConfigurations;
import org.apereo.cas.web.CasWebSecurityConfigurer;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.session.autoconfigure.SessionAutoConfiguration;
import org.springframework.boot.session.autoconfigure.SessionsEndpointAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import jakarta.servlet.http.HttpSession;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * This is {@link TicketRegistrySessionRepositoryTests}.
 *
 * @author Misagh Moayyed
 * @since 7.3.0
 */
@SpringBootTest(classes = {

    TicketRegistrySessionRepositoryTests.TicketRegistrySessionRepositoryTestConfiguration.class,
    CasCoreUtilAutoConfiguration.class,
    CasCoreScriptingAutoConfiguration.class,
    CasCoreAuthenticationAutoConfiguration.class,
    CasCoreTicketsAutoConfiguration.class,
    CasCoreNotificationsAutoConfiguration.class,
    CasCoreServicesAutoConfiguration.class,
    CasCoreWebAutoConfiguration.class,
    CasCoreLogoutAutoConfiguration.class,
    CasCoreAutoConfiguration.class,
    CasWebAppAutoConfiguration.class,
    CasCoreWebflowAutoConfiguration.class,
    CasCoreMultifactorAuthenticationWebflowAutoConfiguration.class,
    CasCoreCookieAutoConfiguration.class,
    CasCoreValidationAutoConfiguration.class,
    CasCoreMultifactorAuthenticationAutoConfiguration.class,
    CasCoreMultitenancyAutoConfiguration.class,
    CasThemesAutoConfiguration.class,
    CasTicketRegistrySessionAutoConfiguration.class,

    SessionAutoConfiguration.class,
    SessionsEndpointAutoConfiguration.class
},
    properties = {
        "management.endpoints.web.exposure.include=*",
        "cas.monitor.endpoints.endpoint.defaults.access=ANONYMOUS",
        "management.endpoint.sessions.access=UNRESTRICTED"
    }
)
@SpringBootTestAutoConfigurations
@EnableConfigurationProperties(CasConfigurationProperties.class)
@ExtendWith(CasTestExtension.class)
@Tag("Web")
class TicketRegistrySessionRepositoryTests {

    @Autowired
    @Qualifier("mockMvc")
    private MockMvc mockMvc;

    @Autowired
    @Qualifier("sessionRepository")
    private FindByIndexNameSessionRepository<TicketRegistrySession> sessionRepository;

    @Autowired
    @Qualifier(TicketFactory.BEAN_NAME)
    private TicketFactory ticketFactory;

    @Autowired
    @Qualifier(TicketRegistry.BEAN_NAME)
    private TicketRegistry ticketRegistry;

    @Test
    void verifySaveOperation() throws Exception {
        mockMvc.perform(get("/session/set"))
            .andExpect(status().isOk())
            .andExpect(content().string("set"));
        mockMvc.perform(get("/session/invalidate"))
            .andExpect(status().isOk());
        mockMvc.perform(get("/session/get"))
            .andExpect(status().isOk());


    }

    @Test
    void verifyDelete() throws Exception {
        val result = mockMvc.perform(get("/session/set")).andReturn();
        mockMvc.perform(get("/actuator/sessions")
                .queryParam("username", "casuser"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.sessions").exists());

        mockMvc.perform(get("/session/invalidate")
                .cookie(result.getResponse().getCookie("SESSION")))
            .andExpect(status().isOk())
            .andExpect(content().string("gone"));

        val renamedSession = sessionRepository.createSession();
        renamedSession.setId(UUID.randomUUID().toString());
        sessionRepository.save(renamedSession);
        mockMvc.perform(get("/actuator/sessions/" + renamedSession.getId()))
            .andExpect(status().isOk());

    }

    @Test
    void verifySessionFollowsStoredTicket() throws Throwable {
        val registry = mock(TicketRegistry.class);
        when(registry.getTicket(anyString(), eq(TransientSessionTicket.class))).thenThrow(new InvalidTicketException("TST-missing"));
        val addedTicket = mock(Ticket.class);
        when(addedTicket.getId()).thenReturn("TST-stored");
        when(registry.addTicket(any(Ticket.class))).thenReturn(addedTicket);
        val repository = new TicketRegistrySessionRepository(new DirectObjectProvider<>(registry), new DirectObjectProvider<>(ticketFactory));

        val session = repository.createSession();
        session.setAttribute("roles", new ArrayList<>(List.of("admin")));
        repository.save(session);
        assertEquals("TST-stored", session.getId());

        val captor = ArgumentCaptor.forClass(Ticket.class);
        verify(registry).addTicket(captor.capture());
        val storedTicket = (TransientSessionTicket) captor.getValue();
        assertTrue(storedTicket.getProperties().values().stream().filter(Objects::nonNull).allMatch(String.class::isInstance));

        doReturn(storedTicket).when(registry).getTicket("TST-stored", TransientSessionTicket.class);
        val foundSession = Objects.requireNonNull(repository.findById("TST-stored"));
        assertEquals(List.of("admin"), foundSession.getAttribute("roles"));
        assertEquals(session.getCreationTime(), foundSession.getCreationTime());
        assertEquals(session.getLastAccessedTime(), foundSession.getLastAccessedTime());

        val updatedTicket = mock(Ticket.class);
        when(updatedTicket.getId()).thenReturn("TST-updated");
        when(registry.updateTicket(any(Ticket.class))).thenReturn(updatedTicket);
        session.setAttribute("roles", new ArrayList<>(List.of("auditor")));
        repository.save(session);
        assertEquals("TST-updated", session.getId());
        verify(registry).updateTicket(storedTicket);
        assertEquals(List.of("auditor"), Objects.requireNonNull(repository.findById("TST-stored")).getAttribute("roles"));
    }

    /**
     * The sessions of a principal are found among the transient session tickets the registry is asked for, without
     * reading every ticket it holds.
     */
    @Test
    void verifyFindByPrincipalNameReadsOnlySessionTickets() throws Throwable {
        val registry = mock(TicketRegistry.class);
        when(registry.getTicket(anyString(), eq(TransientSessionTicket.class))).thenThrow(new InvalidTicketException("TST-missing"));
        when(registry.addTicket(any(Ticket.class))).thenAnswer(invocation -> invocation.getArgument(0));
        val repository = new TicketRegistrySessionRepository(new DirectObjectProvider<>(registry), new DirectObjectProvider<>(ticketFactory));

        val session = repository.createSession();
        session.setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, "casuser");
        repository.save(session);
        val other = repository.createSession();
        other.setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, "someone");
        repository.save(other);
        val captor = ArgumentCaptor.forClass(Ticket.class);
        verify(registry, times(2)).addTicket(captor.capture());

        when(registry.query(any())).thenAnswer(_ -> captor.getAllValues());
        val found = repository.findByPrincipalName("casuser");
        assertEquals(Set.of(TransientSessionTicketFactory.normalizeTicketId(session.getId())), found.keySet());
        verify(registry, never()).getTickets(any());
        verify(registry).query(argThat(criteria -> TransientSessionTicket.PREFIX.equals(criteria.getType()) && criteria.isDecode()));
    }

    @Test
    void verifySaveKeepsPropertiesOfSharedTicket() throws Throwable {
        val session = sessionRepository.createSession();
        session.setAttribute("roles", new ArrayList<>(List.of("admin")));
        session.setAttribute("locale", "en");
        sessionRepository.save(session);

        val ticket = ticketRegistry.getTicket(TransientSessionTicketFactory.normalizeTicketId(session.getId()), TransientSessionTicket.class);
        val propertyNames = Set.copyOf(ticket.getProperties().keySet());

        val loadedSession = Objects.requireNonNull(sessionRepository.findById(session.getId()));
        loadedSession.removeAttribute("locale");
        loadedSession.setAttribute("theme", "dark");
        sessionRepository.save(loadedSession);
        assertEquals(propertyNames, ticket.getProperties().keySet());

        val foundSession = Objects.requireNonNull(sessionRepository.findById(loadedSession.getId()));
        assertEquals(Set.of("roles", "theme"), foundSession.getAttributeNames());
        assertEquals(List.of("admin"), foundSession.getAttribute("roles"));
        assertEquals("dark", foundSession.getAttribute("theme"));
    }

    /**
     * Requests that load the same session at the same time, such as a page and the resources it loads, keep what the
     * others stored: a request that changed no attribute does not write the session, and one that did writes only those
     * attributes. The resource requests here load the session before the page stores its flow execution and save it after.
     */
    @Test
    void verifySaveKeepsAttributesStoredByOtherRequests() {
        val session = sessionRepository.createSession();
        session.setAttribute("webflowConversationContainer", "login form");
        sessionRepository.save(session);

        val resourceRequest = Objects.requireNonNull(sessionRepository.findById(session.getId()));
        val themeRequest = Objects.requireNonNull(sessionRepository.findById(session.getId()));
        val pageRequest = Objects.requireNonNull(sessionRepository.findById(session.getId()));
        pageRequest.setAttribute("webflowConversationContainer", "login form with its flow execution");
        sessionRepository.save(pageRequest);

        resourceRequest.setLastAccessedTime(Instant.now());
        sessionRepository.save(resourceRequest);
        themeRequest.setAttribute("theme", "dark");
        sessionRepository.save(themeRequest);

        val foundSession = Objects.requireNonNull(sessionRepository.findById(session.getId()));
        assertEquals("login form with its flow execution", foundSession.getAttribute("webflowConversationContainer"));
        assertEquals("dark", foundSession.getAttribute("theme"));
        assertTrue(pageRequest.getChangedAttributeNames().isEmpty());
    }

    /**
     * A transient session ticket that the repository did not create as a session, such as one whose id another feature can
     * compute, is neither read as a session, nor listed among the sessions of a principal, nor deleted with a session, even
     * when the session cookie names it. A session the repository saved is found and deleted.
     *
     * @throws Throwable in case of failure
     */
    @Test
    void verifyOnlySessionTicketsAreFoundOrDeleted() throws Throwable {
        val principal = "casuser-" + UUID.randomUUID();
        val factory = (TransientSessionTicketFactory) ticketFactory.get(TransientSessionTicket.class);
        val properties = new HashMap<String, Serializable>();
        properties.put(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, principal);
        val foreign = factory.create(TransientSessionTicketFactory.normalizeTicketId(UUID.randomUUID().toString()), properties);
        ticketRegistry.addTicket(foreign);

        assertNull(sessionRepository.findById(foreign.getId()));
        assertTrue(sessionRepository.findByPrincipalName(principal).isEmpty());
        sessionRepository.deleteById(foreign.getId());
        assertNotNull(ticketRegistry.getTicket(foreign.getId()));

        val session = sessionRepository.createSession();
        session.setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, principal);
        sessionRepository.save(session);
        assertNotNull(sessionRepository.findById(session.getId()));
        assertEquals(1, sessionRepository.findByPrincipalName(principal).size());
        sessionRepository.deleteById(session.getId());
        assertNull(sessionRepository.findById(session.getId()));
        assertNull(ticketRegistry.getTicket(TransientSessionTicketFactory.normalizeTicketId(session.getId())));
        assertNotNull(ticketRegistry.getTicket(foreign.getId()));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TicketRegistrySessionRepositoryTestConfiguration {
        @Bean
        public CasWebSecurityConfigurer<Void> casEndpointConfigurer() {
            return new CasWebSecurityConfigurer<>() {
                @Override
                public List<String> getIgnoredEndpoints() {
                    return List.of("/session");
                }
            };
        }

        @RestController
        static class SessionTestController {

            @GetMapping("/session/set")
            public String setSession(final HttpSession session) {
                session.setAttribute("foo", "bar");
                session.setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, "casuser");
                return "set";
            }

            @GetMapping("/session/get")
            public String getSession(final HttpSession session) {
                return session.getId();
            }

            @GetMapping("/session/invalidate")
            public String invalidate(final HttpSession session) {
                session.invalidate();
                return "gone";
            }
        }
    }
}
