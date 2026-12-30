package org.apereo.cas.support.events.web;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.support.events.CasEventRepository;
import org.apereo.cas.support.events.dao.CasEvent;
import org.apereo.cas.web.BaseCasRestActuatorEndpoint;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import lombok.val;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.endpoint.Access;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link CasEventsReportEndpoint}.
 *
 * @author Misagh Moayyed
 * @since 5.3.0
 */
@Endpoint(id = "events", defaultAccess = Access.NONE)
@EnableTransactionManagement(proxyTargetClass = false)
@Transactional(transactionManager = CasEventRepository.TRANSACTION_MANAGER_EVENTS)
public class CasEventsReportEndpoint extends BaseCasRestActuatorEndpoint {
    /**
     * Runs each report on a thread of its own, so a long report or a slow client holds up no other. It is never shut
     * down with the bean: after the configuration is refreshed, requests still reach the endpoint created at startup.
     */
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    private final ObjectProvider<CasEventRepository> eventRepositoryProvider;

    public CasEventsReportEndpoint(final CasConfigurationProperties casProperties,
                                   final ConfigurableApplicationContext applicationContext,
                                   final ObjectProvider<CasEventRepository> eventRepositoryProvider) {
        super(casProperties, applicationContext);
        this.eventRepositoryProvider = eventRepositoryProvider;
    }

    /**
     * Delete all events response entity.
     *
     * @return the response entity
     */
    @DeleteMapping
    @Operation(summary = "Delete all CAS events in the event repository")
    public ResponseEntity deleteAllEvents() {
        eventRepositoryProvider.getObject().removeAll();
        return ResponseEntity.ok().build();
    }

    /**
     * Collect the newest CAS events, newest first. Only as many events as asked for are held at a time, so the whole
     * event store is never sorted; with a start time, only the events created since then are read.
     *
     * @param response the response
     * @param limit    how many of the newest events to return
     * @param since    an ISO-8601 instant, such as {@code 2026-12-08T10:00:00Z}; only events created at or after it
     * @return the events, or a bad request when the start time cannot be read
     * @throws Exception the exception
     */
    @GetMapping(produces = {
        MediaType.APPLICATION_JSON_VALUE,
        MEDIA_TYPE_SPRING_BOOT_V2_JSON,
        MEDIA_TYPE_SPRING_BOOT_V3_JSON,
        MediaType.APPLICATION_FORM_URLENCODED_VALUE,
        MEDIA_TYPE_CAS_YAML,
        MediaType.APPLICATION_NDJSON_VALUE
    })
    @SuppressWarnings("FutureReturnValueIgnored")
    @Operation(summary = "Provide a report of the newest CAS events in the event repository",
        parameters = {
            @Parameter(name = "limit", required = false, description = "Limit the number of events to fetch"),
            @Parameter(name = "since", required = false, description = "Only fetch events created at or after this ISO-8601 instant"),
            @Parameter(name = "principal", required = false, description = "Only fetch events of this principal"),
            @Parameter(name = "type", required = false, description = "Only fetch events of this type, as the fully qualified event class name")
        })
    public ResponseEntity<ResponseBodyEmitter> events(
        final HttpServletResponse response,
        @RequestParam(required = false, defaultValue = "1000")
        final int limit,
        @RequestParam(required = false)
        @Nullable final String since,
        @RequestParam(required = false)
        @Nullable final String principal,
        @RequestParam(required = false)
        @Nullable final String type)
            throws Exception {
        val start = parseSince(since);
        if (StringUtils.isNotBlank(since) && start.isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        val emitter = new ResponseBodyEmitter();
        executor.submit(() -> {
            try {
                val events = read(start, principal, type, limit);
                emitter.send("[".getBytes(StandardCharsets.UTF_8), MediaType.APPLICATION_JSON);
                for (var index = 0; index < events.size(); index++) {
                    if (index > 0) {
                        emitter.send(",".getBytes(StandardCharsets.UTF_8), MediaType.APPLICATION_JSON);
                    }
                    emitter.send(events.get(index), MediaType.APPLICATION_JSON);
                }
                emitter.send("]".getBytes(StandardCharsets.UTF_8), MediaType.APPLICATION_JSON);
                emitter.complete();
            } catch (final Exception e) {
                emitter.completeWithError(e);
            }
        });
        return ResponseEntity.ok(emitter);
    }

    /**
     * Reads the newest events and writes them as JSON within the transaction, which ends before anything is sent, so a
     * slow client never holds a database connection.
     *
     * @param start     the start time, if any
     * @param principal the principal, if any
     * @param type      the event type, if any
     * @param limit     how many of the newest events to read
     * @return the events as JSON, newest first
     */
    private List<byte[]> read(final Optional<ZonedDateTime> start, @Nullable final String principal,
                              @Nullable final String type, final int limit) {
        val events = new ArrayList<byte[]>();
        val repository = eventRepositoryProvider.getObject();
        repository.withTransaction(_ -> {
            try (val stream = load(repository, start, principal, type)) {
                newest(stream, limit).stream().map(MAPPER::writeValueAsBytes).forEach(events::add);
            }
        });
        return events;
    }

    private static Stream<? extends CasEvent> load(final CasEventRepository repository, final Optional<ZonedDateTime> start,
                                                   @Nullable final String principal, @Nullable final String type) {
        val since = start.orElse(null);
        if (StringUtils.isNotBlank(principal) && StringUtils.isNotBlank(type)) {
            return since == null ? repository.getEventsOfTypeForPrincipal(type, principal)
                : repository.getEventsOfTypeForPrincipal(type, principal, since);
        }
        if (StringUtils.isNotBlank(principal)) {
            return since == null ? repository.getEventsForPrincipal(principal) : repository.getEventsForPrincipal(principal, since);
        }
        if (StringUtils.isNotBlank(type)) {
            return since == null ? repository.getEventsOfType(type) : repository.getEventsOfType(type, since);
        }
        return since == null ? repository.load() : repository.load(since);
    }

    private static Optional<ZonedDateTime> parseSince(@Nullable final String since) {
        if (StringUtils.isBlank(since)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Instant.parse(since.trim()).atZone(ZoneOffset.UTC));
        } catch (final DateTimeParseException e) {
            return Optional.empty();
        }
    }

    /**
     * The newest events of a stream, newest first, holding no more than the given number of events at a time.
     *
     * @param stream the events
     * @param limit  how many to keep
     * @return the newest events
     */
    public static List<CasEvent> newest(final Stream<? extends CasEvent> stream, final int limit) {
        if (limit <= 0) {
            return List.of();
        }
        val oldestFirst = Comparator.comparingLong(CasEventsReportEndpoint::timeOf);
        val kept = new PriorityQueue<CasEvent>(oldestFirst);
        stream.forEach(event -> {
            kept.offer(event);
            if (kept.size() > limit) {
                kept.poll();
            }
        });
        return kept.stream().sorted(oldestFirst.reversed()).toList();
    }

    private static long timeOf(final CasEvent event) {
        if (event.getProperties().containsKey(CasEvent.FIELD_TIMESTAMP)) {
            return event.getTimestamp();
        }
        return event.getCreationTime() == null ? 0L : event.getCreationTime().toEpochMilli();
    }

    /**
     * Aggregate events.
     *
     * @return the response body emitter
     * @throws Exception the exception
     */
    @GetMapping(path = "/aggregate", produces = MediaType.APPLICATION_NDJSON_VALUE)
    @Operation(summary = "Provide an aggregated report of CAS events in the event repository")
    @SuppressWarnings("FutureReturnValueIgnored")
    public ResponseBodyEmitter aggregate() throws Exception {
        val emitter = new ResponseBodyEmitter();
        executor.submit(() -> {
            try {
                for (val aggregate : readAggregates()) {
                    emitter.send(aggregate, MediaType.APPLICATION_JSON);
                }
                emitter.complete();
            } catch (final Exception e) {
                emitter.completeWithError(e);
            }
        });
        return emitter;
    }

    private List<String> readAggregates() {
        try (val stream = eventRepositoryProvider.getObject().aggregate()) {
            return stream.map(MAPPER::writeValueAsString).toList();
        }
    }

    /**
     * Upload events.
     *
     * @param request the request
     * @return the response entity
     * @throws Exception the exception
     */
    @PostMapping(produces = {
        MediaType.APPLICATION_JSON_VALUE,
        MEDIA_TYPE_SPRING_BOOT_V2_JSON,
        MEDIA_TYPE_SPRING_BOOT_V3_JSON,
        MediaType.APPLICATION_FORM_URLENCODED_VALUE,
        MEDIA_TYPE_CAS_YAML
    })
    @Operation(summary = "Upload CAS events and store them into the event repository")
    public ResponseEntity uploadEvents(final HttpServletRequest request) throws Throwable {
        val contentType = request.getContentType();
        if (Strings.CI.equalsAny(MediaType.APPLICATION_OCTET_STREAM_VALUE, contentType)) {
            return importEventsAsStream(request);
        }
        return importSingleEvent(request);
    }

    private ResponseEntity<CasEvent> importSingleEvent(final HttpServletRequest request) throws Throwable {
        val eventRepository = eventRepositoryProvider.getObject();
        try (val in = request.getInputStream()) {
            val requestBody = IOUtils.toString(in, StandardCharsets.UTF_8);
            val casEvent = MAPPER.readValue(requestBody, CasEvent.class);
            eventRepository.save(CasEvent.from(casEvent).asNewEntity());
            return ResponseEntity.ok().build();
        }
    }

    private ResponseEntity<CasEvent> importEventsAsStream(final HttpServletRequest request) throws Throwable {
        try (val bais = new ByteArrayInputStream(IOUtils.toByteArray(request.getInputStream()));
             val zipIn = new ZipInputStream(bais)) {
            var entry = zipIn.getNextEntry();
            val eventRepository = eventRepositoryProvider.getObject();
            while (entry != null) {
                if (!entry.isDirectory() && !entry.getName().contains("..") && entry.getName().endsWith(".json")) {
                    val requestBody = IOUtils.toString(zipIn, StandardCharsets.UTF_8);
                    val casEvent = MAPPER.readValue(requestBody, CasEvent.class);
                    eventRepository.save(CasEvent.from(casEvent).asNewEntity());
                }
                zipIn.closeEntry();
                entry = zipIn.getNextEntry();
            }
        }
        return ResponseEntity.ok().build();
    }
}
