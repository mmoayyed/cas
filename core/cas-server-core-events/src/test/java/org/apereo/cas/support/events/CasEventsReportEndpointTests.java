package org.apereo.cas.support.events;

import module java.base;
import org.apereo.cas.authentication.CoreAuthenticationTestUtils;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.support.events.authentication.CasAuthenticationTransactionFailureEvent;
import org.apereo.cas.support.events.authentication.CasAuthenticationTransactionSuccessfulEvent;
import org.apereo.cas.support.events.dao.AbstractCasEventRepository;
import org.apereo.cas.support.events.dao.CasEvent;
import org.apereo.cas.support.events.web.CasEventsReportEndpoint;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.RandomUtils;
import org.apereo.cas.util.http.HttpUtils;
import org.apereo.cas.util.serialization.JacksonObjectMapperFactory;
import org.apereo.cas.util.spring.boot.SpringBootTestAutoConfigurations;
import lombok.val;
import org.apereo.inspektr.common.web.ClientInfo;
import org.apereo.inspektr.common.web.ClientInfoHolder;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.cloud.context.scope.refresh.RefreshScope;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * This is {@link CasEventsReportEndpointTests}.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@SpringBootTestAutoConfigurations
@AutoConfigureMockMvc
@SpringBootTest(classes = {
    CasEventsReportEndpointTests.CasEventsReportEndpointTestConfiguration.class,
    AbstractCasEventRepositoryTests.SharedTestConfiguration.class
}, properties = {
    "spring.security.user.name=casuser",
    "spring.security.user.password=Mellon",
    "management.endpoint.events.access=UNRESTRICTED",
    "management.endpoints.web.exposure.include=*"
}, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnableConfigurationProperties(CasConfigurationProperties.class)
@Tag("ActuatorEndpoint")
@ExtendWith(CasTestExtension.class)
class CasEventsReportEndpointTests {
    private static final ObjectMapper MAPPER = JacksonObjectMapperFactory.builder()
        .defaultTypingEnabled(true).build().toObjectMapper();

    @Autowired
    private ConfigurableApplicationContext applicationContext;

    @Autowired
    @Qualifier(CasEventRepository.BEAN_NAME)
    private CasEventRepository casEventRepository;

    @Autowired
    @Qualifier("mockMvc")
    private MockMvc mockMvc;

    @BeforeEach
    void initialize() {
        val request = new MockHttpServletRequest();
        request.setRemoteAddr("223.456.789.100");
        request.setLocalAddr("223.456.789.100");
        request.addHeader(HttpHeaders.USER_AGENT, "test");
        ClientInfoHolder.setClientInfo(ClientInfo.from(request));
    }

    @Test
    void verifyOperation() throws Throwable {
        publishEvent();
        Awaitility.await().untilAsserted(() -> assertFalse(casEventRepository.load().findAny().isEmpty()));

        mockMvc.perform(get("/actuator/events")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_NDJSON_VALUE)
                .headers(HttpUtils.createBasicAuthHeaders("casuser", "Mellon"))
            )
            .andExpect(status().isOk());
    }

    /**
     * Only the newest events are kept, newest first, and no more than the limit; an event without a timestamp is
     * ordered by its creation time.
     */
    @Test
    void verifyNewestEvents() {
        val start = Instant.now();
        val events = new ArrayList<CasEvent>();
        for (var minute = 0; minute < 5; minute++) {
            val created = start.plus(Duration.ofMinutes(minute));
            val event = new CasEvent().putEventId("event-" + minute).setCreationTime(created);
            events.add(minute == 3 ? event : event.putTimestamp(created.toEpochMilli()));
        }
        Collections.shuffle(events);
        val newest = CasEventsReportEndpoint.newest(events.stream(), 2);
        assertEquals(List.of("event-4", "event-3"), newest.stream().map(CasEvent::getEventId).toList());
        assertTrue(CasEventsReportEndpoint.newest(events.stream(), 0).isEmpty());
        assertEquals(5, CasEventsReportEndpoint.newest(events.stream(), 10).size());
    }

    @Test
    void verifyEventsSince() throws Throwable {
        mockMvc.perform(get("/actuator/events")
                .queryParam("limit", "5")
                .queryParam("since", Instant.now().minus(Duration.ofMinutes(5)).toString())
                .accept(MediaType.APPLICATION_JSON)
                .headers(HttpUtils.createBasicAuthHeaders("casuser", "Mellon")))
            .andExpect(request().asyncStarted());
        mockMvc.perform(get("/actuator/events")
                .queryParam("since", "yesterday")
                .accept(MediaType.APPLICATION_JSON)
                .headers(HttpUtils.createBasicAuthHeaders("casuser", "Mellon")))
            .andExpect(status().isBadRequest());
    }

    /**
     * Events of one principal, of one type, or both. Other tests of this class delete all events while it runs, so the
     * events are saved again before each read; saving the same events again does not add them twice.
     */
    @Test
    void verifyEventsOfPrincipalAndType() {
        val principal = UUID.randomUUID().toString();
        val type = UUID.randomUUID().toString();
        val events = List.of(
            new CasEvent().setPrincipalId(principal).setType(type).setCreationTime(Instant.now()).put(CasEvent.FIELD_RISK_SCORE, "0.90"),
            new CasEvent().setPrincipalId(principal).setType("other").setCreationTime(Instant.now()),
            new CasEvent().setPrincipalId(UUID.randomUUID().toString()).setType(type).setCreationTime(Instant.now()));
        Awaitility.await().untilAsserted(() -> {
            for (val event : events) {
                casEventRepository.save(event);
            }
            val ofType = readEvents(Map.of("principal", principal, "type", type));
            assertEquals(1, ofType.size());
            assertEquals("0.90", ofType.get(0).get("properties").get(CasEvent.FIELD_RISK_SCORE).asString());
            assertEquals(2, readEvents(Map.of("principal", principal)).size());
            assertEquals(2, readEvents(Map.of("type", type)).size());
        });
    }

    private JsonNode readEvents(final Map<String, String> parameters) throws Throwable {
        val builder = get("/actuator/events")
            .accept(MediaType.APPLICATION_JSON)
            .headers(HttpUtils.createBasicAuthHeaders("casuser", "Mellon"));
        parameters.forEach(builder::queryParam);
        val result = mockMvc.perform(builder).andExpect(request().asyncStarted()).andReturn();
        Awaitility.await().untilAsserted(() -> assertTrue(result.getResponse().getContentAsString().endsWith("]")));
        return MAPPER.readTree(result.getResponse().getContentAsString());
    }

    @Test
    void verifyAggregate() throws Throwable {
        publishEvent();
        Awaitility.await().untilAsserted(() -> assertFalse(casEventRepository.load().findAny().isEmpty()));
        mockMvc.perform(get("/actuator/events/aggregate")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_NDJSON_VALUE)
                .headers(HttpUtils.createBasicAuthHeaders("casuser", "Mellon")))
            .andExpect(status().isOk());
    }


    @Test
    void verifyImportOperationAsJson() throws Throwable {
        val event = new CasEvent()
            .setId(RandomUtils.nextLong(1, Long.MAX_VALUE))
            .setPrincipalId("casuser")
            .setType(CasAuthenticationTransactionFailureEvent.class.getSimpleName())
            .putClientIpAddress("127.0.0.1")
            .putServerIpAddress("127.0.0.2")
            .putAgent("Firefox")
            .putTimestamp(System.currentTimeMillis());
        val content = MAPPER.writeValueAsString(event);

        mockMvc.perform(post("/actuator/events")
                .with(csrf())
                .content(content)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_JSON)
                .headers(HttpUtils.createBasicAuthHeaders("casuser", "Mellon"))
            )
            .andExpect(status().isOk());

    }


    @Test
    void verifyBulkImportAsZip() throws Throwable {
        mockMvc.perform(delete("/actuator/events")
                .with(csrf())
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_JSON)
                .headers(HttpUtils.createBasicAuthHeaders("casuser", "Mellon"))
            )
            .andExpect(status().isOk());

        try (val out = new ByteArrayOutputStream(2048);
             val zipStream = new ZipOutputStream(out)) {
            val event = new CasEvent()
                .setId(RandomUtils.nextLong(1, Long.MAX_VALUE))
                .setPrincipalId("casuser")
                .putEventId(UUID.randomUUID().toString())
                .setType(CasAuthenticationTransactionFailureEvent.class.getSimpleName())
                .putClientIpAddress("127.0.0.1")
                .putServerIpAddress("127.0.0.2")
                .putAgent("Firefox")
                .setCreationTime(ZonedDateTime.now(Clock.systemUTC()).toInstant())
                .putTimestamp(System.currentTimeMillis());
            val content = MAPPER.writeValueAsString(event);
            val name = event.getEventId() + ".json";
            val entry = new ZipEntry(name);
            zipStream.putNextEntry(entry);

            val data = content.getBytes(StandardCharsets.UTF_8);
            zipStream.write(data, 0, data.length);
            zipStream.closeEntry();

            mockMvc.perform(post("/actuator/events")
                    .with(csrf())
                    .content(out.toByteArray())
                    .contentType(MediaType.APPLICATION_OCTET_STREAM_VALUE)
                    .accept(MediaType.APPLICATION_JSON)
                    .headers(HttpUtils.createBasicAuthHeaders("casuser", "Mellon"))
                )
                .andExpect(status().isOk());
        }
    }


    private void publishEvent() {
        val failureEvent = new CasAuthenticationTransactionFailureEvent(this,
            CollectionUtils.wrap("error", new FailedLoginException()),
            CollectionUtils.wrap(CoreAuthenticationTestUtils.getCredentialsWithSameUsernameAndPassword()), null);
        applicationContext.publishEvent(failureEvent);
        val successEvent = new CasAuthenticationTransactionSuccessfulEvent(this,
            CoreAuthenticationTestUtils.getCredentialsWithSameUsernameAndPassword(), null);
        applicationContext.publishEvent(successEvent);
    }

    /**
     * Has a context of its own, since the configuration is refreshed while the tests of the outer class may be running.
     * Its own tests share one mock repository and run one at a time.
     */
    @Nested
    @ResourceLock("mockCasEventRepository")
    class RefreshedConfigurationTests {
        @Autowired
        @Qualifier("refreshScope")
        private RefreshScope refreshScope;

        @Autowired
        @Qualifier("mockMvc")
        private MockMvc refreshedMvc;

        @MockitoBean(name = CasEventRepository.BEAN_NAME)
        private CasEventRepository eventRepository;

        /**
         * No report may finish before both have started, so the second one starts only if the first does not hold it up.
         */
        @Test
        void verifyReportsRunSideBySide() throws Throwable {
            val bothStarted = new CountDownLatch(2);
            val mayFinish = new CountDownLatch(1);
            when(eventRepository.aggregate()).thenAnswer(_ -> {
                bothStarted.countDown();
                mayFinish.await();
                return Stream.of(new CasEventAggregate(LocalDateTime.now(Clock.systemUTC()), "type", 1L, "CAS"));
            });
            refreshScope.refreshAll();
            try {
                val first = requestReport("/actuator/events/aggregate");
                val second = requestReport("/actuator/events/aggregate");
                assertTrue(bothStarted.await(10, TimeUnit.SECONDS));
                mayFinish.countDown();
                Awaitility.await().untilAsserted(() -> {
                    assertTrue(first.getResponse().getContentAsString().endsWith("}"));
                    assertTrue(second.getResponse().getContentAsString().endsWith("}"));
                });
            } finally {
                mayFinish.countDown();
            }
        }

        /**
         * Events are sent once the transaction has ended, so nothing is sent when it fails at the end.
         */
        @Test
        void verifyEventsAreSentAfterTransaction() throws Throwable {
            val failure = new IllegalStateException("Unable to end the transaction");
            when(eventRepository.load()).thenAnswer(_ -> Stream.of(new CasEvent().putEventId("event").setCreationTime(Instant.now())));
            doAnswer(invocation -> {
                invocation.<Consumer<Object>>getArgument(0).accept(null);
                throw failure;
            }).when(eventRepository).withTransaction(any());
            val result = requestReport("/actuator/events");
            assertSame(failure, result.getAsyncResult(Duration.ofSeconds(10).toMillis()));
            assertTrue(result.getResponse().getContentAsString().isEmpty());
            verify(eventRepository).load();
        }

        private MvcResult requestReport(final String path) throws Exception {
            return refreshedMvc.perform(get(path)
                    .accept(MediaType.APPLICATION_NDJSON_VALUE)
                    .headers(HttpUtils.createBasicAuthHeaders("casuser", "Mellon")))
                .andExpect(request().asyncStarted())
                .andReturn();
        }
    }

    @TestConfiguration(value = "CasEventsReportEndpointTestConfiguration", proxyBeanMethods = false)
    static class CasEventsReportEndpointTestConfiguration {
        @Bean
        public CasEventRepository casEventRepository() {
            return new AbstractCasEventRepository(CasEventRepositoryFilter.noOp()) {
                private final Collection<CasEvent> events = ConcurrentHashMap.newKeySet();

                @Override
                public CasEvent saveInternal(final CasEvent event) {
                    events.add(event);
                    return event;
                }

                @Override
                public void removeAll() {
                    events.clear();
                }

                @Override
                public Stream<CasEvent> load() {
                    return events.stream();
                }

                @Override
                public Stream<CasEventAggregate> aggregate(final Class type, final Duration start) {
                    val now = LocalDateTime.now(Clock.systemUTC());
                    return Stream.of(
                        new CasEventAggregate(now, "type1", 1L, "CAS"),
                        new CasEventAggregate(now, "type2", 1L, "CAS"),
                        new CasEventAggregate(now, "type3", 1L, "Shire"),
                        new CasEventAggregate(now, "type4", 1L, "Shire"));
                }
            };
        }
    }
}
