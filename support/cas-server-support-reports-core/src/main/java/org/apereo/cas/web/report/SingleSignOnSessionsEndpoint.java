package org.apereo.cas.web.report;

import module java.base;
import org.apereo.cas.authentication.CoreAuthenticationUtils;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.logout.slo.SingleLogoutRequestExecutor;
import org.apereo.cas.ticket.AuthenticationAwareTicket;
import org.apereo.cas.ticket.IdleExpirationPolicy;
import org.apereo.cas.ticket.Ticket;
import org.apereo.cas.ticket.TicketCatalog;
import org.apereo.cas.ticket.TicketDefinition;
import org.apereo.cas.ticket.TicketGrantingTicket;
import org.apereo.cas.ticket.proxy.ProxyGrantingTicket;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.ticket.registry.TicketRegistryQueryCriteria;
import org.apereo.cas.util.DateTimeUtils;
import org.apereo.cas.util.ISOStandardDateFormat;
import org.apereo.cas.util.LoggingUtils;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.web.BaseCasRestActuatorEndpoint;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.With;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.endpoint.Access;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

/**
 * SSO Report web controller that produces JSON data for the view.
 *
 * @author Misagh Moayyed
 * @author Dmitriy Kopylenko
 * @since 4.1
 */
@Slf4j
@ToString
@Getter
@Endpoint(id = "ssoSessions", defaultAccess = Access.NONE)
public class SingleSignOnSessionsEndpoint extends BaseCasRestActuatorEndpoint {
    private static final ISOStandardDateFormat DATE_FORMAT = new ISOStandardDateFormat(ZoneOffset.UTC);

    private static final String STATUS = "status";

    private static final String TICKET_GRANTING_TICKET = "ticketGrantingTicket";

    private static final String MESSAGE_FEATURE_SUPPORTED_TICKET_REGISTRY =
        "The functionality provided here requires that the underlying "
            + "ticket registry and store is able to store, maintain and return a collection tickets that represent the single sign-on session. "
            + "You will not be able to collect and review sessions, if the ticket registry does not have this capability";

    private final ObjectProvider<TicketRegistry> ticketRegistryProvider;

    private final ObjectProvider<SingleLogoutRequestExecutor> singleLogoutRequestExecutor;

    private final ObjectProvider<TicketCatalog> ticketCatalogProvider;

    public SingleSignOnSessionsEndpoint(
        final ObjectProvider<TicketRegistry> ticketRegistry,
        final ConfigurableApplicationContext applicationContext,
        final CasConfigurationProperties casProperties,
        final ObjectProvider<SingleLogoutRequestExecutor> singleLogoutRequestExecutor,
        final ObjectProvider<TicketCatalog> ticketCatalog) {
        super(casProperties, applicationContext);
        this.ticketRegistryProvider = ticketRegistry;
        this.singleLogoutRequestExecutor = singleLogoutRequestExecutor;
        this.ticketCatalogProvider = ticketCatalog;
    }

    /**
     * Gets sso sessions for user: the sessions of that exact user id, case included, even when the registry also returns
     * those of the user id spelled in another case.
     *
     * @param username the username
     * @return the sso sessions for user
     */
    @GetMapping(path = "/users/{username}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Get all single sign-on sessions for username. " + MESSAGE_FEATURE_SUPPORTED_TICKET_REGISTRY,
        parameters = @Parameter(name = "username", required = true, in = ParameterIn.PATH, description = "The username to look up"))
    public Map<String, Object> getSsoSessionsForUser(@PathVariable final String username) {
        val sessionsMap = new HashMap<String, Object>();
        val activeSsoSessions = readInTicketTransaction(() -> {
            try (val sessions = ticketRegistryProvider.getObject().getSessionsFor(username)) {
                return sessions
                    .filter(ticket -> isTicketOf(username, ticket))
                    .sorted(Comparator.comparing(Ticket::getId))
                    .map(TicketGrantingTicket.class::cast)
                    .map(tgt -> buildSingleSignOnSessionFromTicketGrantingTicket(SsoSessionReportOptions.ALL, tgt))
                    .toList();
            }
        });
        sessionsMap.put("activeSsoSessions", activeSsoSessions);
        return sessionsMap;
    }

    /**
     * Gets sso sessions for user.
     *
     * @param username the username
     * @param request  the request
     * @param response the response
     * @return the sso sessions for user
     */
    @DeleteMapping(path = "/users/{username}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Destroy all single sign-on sessions and remaining tickets for username, matched exactly, case included. "
        + MESSAGE_FEATURE_SUPPORTED_TICKET_REGISTRY,
        parameters = @Parameter(name = "username", required = true, in = ParameterIn.PATH, description = "The username to look up"))
    public Map<String, Object> destroySsoSessionsForUser(
        @PathVariable final String username,
        final HttpServletRequest request,
        final HttpServletResponse response) {
        return destroySsoSessions(new SsoSessionsRequest().withUsername(username), request, response);
    }

    /**
     * Gets sso sessions.
     *
     * @param ssoSessionsRequest the request
     * @return the sso sessions
     */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Get all single sign-on sessions with the given type. " + MESSAGE_FEATURE_SUPPORTED_TICKET_REGISTRY,
        parameters = {
            @Parameter(name = "type", in = ParameterIn.QUERY, description = "Type of sessions to retrieve (ALL, DIRECT, PROXIED)"),
            @Parameter(name = "username", in = ParameterIn.QUERY, description = "Username assigned to each session"),
            @Parameter(name = "from", schema = @Schema(type = "integer"), in = ParameterIn.QUERY, description = "Starting position/index of the query"),
            @Parameter(name = "count", schema = @Schema(type = "integer"), in = ParameterIn.QUERY, description = "Total number of sessions to return")
        })
    public Map<String, Object> getSsoSessions(
        @ModelAttribute final @Valid SsoSessionsRequest ssoSessionsRequest) {
        val sessionsMap = new HashMap<String, Object>();
        sessionsMap.put("activeSsoSessions", readInTicketTransaction(() -> {
            try (val sessions = getActiveSsoSessions(ssoSessionsRequest)) {
                return sessions.toList();
            }
        }));
        sessionsMap.put("totalSsoSessions", ticketRegistryProvider.getObject().sessionCount());
        return sessionsMap;
    }

    /**
     * Endpoint for destroying a single SSO Session.
     * This will also remove any "leftover" tickets that may be been
     * created for the principal attached to the ticket for which
     * the parent ticket is now gone/deleted.
     *
     * @param ticketGrantingTicketId the ticket granting ticket
     * @param request                the request
     * @param response               the response
     * @return result map
     */
    @DeleteMapping(path = "/{ticketGrantingTicketId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Remove single sign-on session for ticket id",
        parameters = @Parameter(name = "ticketGrantingTicketId", required = true, in = ParameterIn.PATH, description = "The ticket-granting ticket to remove"))
    public Map<String, Object> destroySsoSession(
        @PathVariable final String ticketGrantingTicketId,
        final HttpServletRequest request,
        final HttpServletResponse response) {
        val sessionsMap = new HashMap<String, Object>();
        try {
            val sloRequests = singleLogoutRequestExecutor.getObject().execute(ticketGrantingTicketId, request, response);
            sessionsMap.put(STATUS, HttpServletResponse.SC_OK);
            sessionsMap.put(TICKET_GRANTING_TICKET, ticketGrantingTicketId);
            sessionsMap.put("singleLogoutRequests", sloRequests);
        } catch (final Exception e) {
            LoggingUtils.error(LOGGER, e);
            sessionsMap.put(STATUS, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
            sessionsMap.put(TICKET_GRANTING_TICKET, ticketGrantingTicketId);
            sessionsMap.put("message", e.getMessage());
        }
        return sessionsMap;
    }

    /**
     * Destroy sso sessions map. With a username, the sessions of that exact user id are destroyed, and then the tickets
     * left for that exact user id, such as tokens that outlive the sessions; the sessions and tickets of the same user id
     * spelled in another case are left alone, as the sessions listed for a username are those of the exact user id.
     *
     * @param ssoSessionsRequest the sso sessions request
     * @param request            the request
     * @param response           the response
     * @return the map
     */
    @Operation(summary = "Remove single sign-on session for type and user",
        parameters = {
            @Parameter(name = "type", in = ParameterIn.QUERY, description = "Type of sessions to retrieve (ALL, DIRECT, PROXIED)"),
            @Parameter(name = "username", in = ParameterIn.QUERY,
                description = "Username assigned to each session, matched exactly, case included; its remaining tickets are removed as well"),
            @Parameter(name = "from", schema = @Schema(type = "integer"), in = ParameterIn.QUERY, description = "Starting position/index of the query"),
            @Parameter(name = "count", schema = @Schema(type = "integer"), in = ParameterIn.QUERY, description = "Total number of sessions to return")
        })
    @DeleteMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> destroySsoSessions(
        final @Valid SsoSessionsRequest ssoSessionsRequest,
        final HttpServletRequest request,
        final HttpServletResponse response) {

        if (StringUtils.isNotBlank(ssoSessionsRequest.getUsername())) {
            val sessionsMap = new HashMap<String, Object>();
            val ticketGrantingTickets = readInTicketTransaction(() -> {
                try (val sessions = ticketRegistryProvider.getObject().getSessionsFor(ssoSessionsRequest.getUsername())) {
                    var tickets = sessions.filter(ticket -> isTicketOf(ssoSessionsRequest.getUsername(), ticket));
                    if (ssoSessionsRequest.getFrom() > 0) {
                        tickets = tickets.skip(ssoSessionsRequest.getFrom());
                    }
                    if (ssoSessionsRequest.getCount() > 0) {
                        tickets = tickets.limit(ssoSessionsRequest.getCount());
                    }
                    return tickets.map(Ticket::getId).toList();
                }
            });
            ticketGrantingTickets.forEach(ticketId -> sessionsMap.put(ticketId, destroySsoSession(ticketId, request, response)));
            val deletedCount = sessionsMap.size() + deleteTicketsOfUser(ssoSessionsRequest.getUsername());
            sessionsMap.put("deleted", deletedCount);
            return sessionsMap;
        }

        val sessionsMap = new HashMap<String, Object>();
        val ticketGrantingTickets = readInTicketTransaction(() -> {
            try (val sessions = getActiveSsoSessions(ssoSessionsRequest)) {
                return sessions
                    .map(sso -> sso.get(SsoSessionAttributeKeys.TICKET_GRANTING_TICKET_ID.getAttributeKey()).toString())
                    .toList();
            }
        });
        ticketGrantingTickets.forEach(ticketGrantingTicket -> destroySsoSession(ticketGrantingTicket, request, response));
        sessionsMap.put(STATUS, HttpServletResponse.SC_OK);
        return sessionsMap;
    }

    /**
     * The enum SSO session report options.
     */
    @RequiredArgsConstructor
    @Getter
    enum SsoSessionReportOptions {

        /**
         * All sso session report options.
         */
        ALL("ALL"),
        /**
         * Proxied sso session report options.
         */
        PROXIED("PROXIED"),
        /**
         * Direct sso session report options.
         */
        DIRECT("DIRECT");

        private final String type;
    }

    /**
     * The enum Sso session attribute keys.
     */
    @Getter
    enum SsoSessionAttributeKeys {
        /**
         * Authenticated principal sso session attribute keys.
         */
        AUTHENTICATED_PRINCIPAL("authenticated_principal"),
        /**
         * Authentication date sso session attribute keys.
         */
        AUTHENTICATION_DATE("authentication_date"),
        /**
         * Creation date formatted sso session attribute keys.
         */
        CREATION_DATE_FORMATTED("creation_date_formatted"),
        /**
         * Last used date formatted sso session attribute keys.
         */
        LAST_USED_DATE_FORMATTED("last_used_date_formatted"),
        /**
         * Authentication date formatted sso session attribute keys.
         */
        AUTHENTICATION_DATE_FORMATTED("authentication_date_formatted"),
        /**
         * Ticket granting ticket id sso session attribute keys.
         */
        TICKET_GRANTING_TICKET_ID("ticket_granting_ticket"),
        /**
         * Authentication attributes sso session attribute keys.
         */
        AUTHENTICATION_ATTRIBUTES("authentication_attributes"),
        /**
         * Principal attributes sso session attribute keys.
         */
        PRINCIPAL_ATTRIBUTES("principal_attributes"),
        /**
         * Proxied by sso session attribute keys.
         */
        PROXIED_BY("proxied_by"),
        /**
         * Authenticated services sso session attribute keys.
         */
        AUTHENTICATED_SERVICES("authenticated_services"),
        /**
         * Is proxied sso session attribute keys.
         */
        IS_PROXIED("is_proxied"),
        /**
         * Remember me sso session attribute keys.
         */
        REMEMBER_ME("remember_me"),
        /**
         * Expiration policy sso session attribute keys.
         */
        EXPIRATION_POLICY("expiration_policy"),
        /**
         * Number of uses sso session attribute keys.
         */
        NUMBER_OF_USES("number_of_uses");

        private final String attributeKey;

        /**
         * Instantiates a new Sso session attribute keys.
         *
         * @param attributeKey the attribute key
         */
        SsoSessionAttributeKeys(final String attributeKey) {
            this.attributeKey = attributeKey;
        }
    }

    /**
     * The type Sso sessions request.
     */
    @Getter
    @Setter
    @AllArgsConstructor
    @NoArgsConstructor
    @With
    public static class SsoSessionsRequest implements Serializable {
        @Serial
        private static final long serialVersionUID = 9132400807103771828L;

        private String type = SsoSessionReportOptions.ALL.getType();

        private String username;

        private long from;

        private long count = 10_000L;
    }

    /**
     * Read from the ticket registry inside a ticket transaction and collect the result before it ends. A registry
     * backed by a database (JPA) streams its rows through a result set that only stays open while a transaction
     * does; outside one, the connection goes back to the pool and the result set is closed before it is read.
     * Sessions are destroyed after the transaction, so logout requests to applications do not hold it open.
     *
     * @param <T>    the type of the collected items
     * @param reader the reader
     * @return the collected items
     */
    private <T> List<T> readInTicketTransaction(final Supplier<List<T>> reader) {
        if (!applicationContext.containsBean(TicketRegistry.TICKET_TRANSACTION_MANAGER)) {
            return reader.get();
        }
        val transactionManager = applicationContext.getBean(TicketRegistry.TICKET_TRANSACTION_MANAGER, PlatformTransactionManager.class);
        val transactionTemplate = new TransactionTemplate(transactionManager);
        transactionTemplate.setReadOnly(true);
        return Objects.requireNonNullElseGet(transactionTemplate.execute(_ -> reader.get()), List::of);
    }

    /**
     * Delete the tickets of a user id, such as tokens, that remain once the user's sessions are destroyed. Each kind of
     * ticket that carries an authentication is asked for by user id, which registries answer from what they index by user
     * and may match regardless of case, and only the tickets whose user id is exactly the given one are deleted. The
     * registry's own removal of a user's tickets is not used for that reason: it matches the user id regardless of case.
     *
     * @param username the user id
     * @return the number of tickets deleted
     */
    private long deleteTicketsOfUser(final String username) {
        val registry = ticketRegistryProvider.getObject();
        val ticketIds = readInTicketTransaction(() -> ticketCatalogProvider.getObject()
            .findTicketImplementations(AuthenticationAwareTicket.class)
            .stream()
            .map(TicketDefinition::getPrefix)
            .distinct()
            .flatMap(prefix -> registry.query(new TicketRegistryQueryCriteria()
                .setType(prefix)
                .setPrincipal(username)
                .setDecode(true)).stream())
            .filter(Ticket.class::isInstance)
            .map(Ticket.class::cast)
            .filter(ticket -> isTicketOf(username, ticket))
            .map(Ticket::getId)
            .distinct()
            .toList());
        return ticketIds
            .stream()
            .mapToLong(ticketId -> FunctionUtils.doAndHandle(() -> (long) registry.deleteTicket(ticketId), _ -> 0L).get())
            .sum();
    }

    /**
     * Whether a ticket belongs to the user id exactly, case included. Registries may answer a query for a user id with the
     * tickets of the same user id spelled in another case, since they index user ids regardless of case, so every ticket
     * they return for a user is matched again.
     *
     * @param username the user id
     * @param ticket   the ticket
     * @return true if the ticket carries an authentication of that exact user id
     */
    private static boolean isTicketOf(final String username, final Ticket ticket) {
        return ticket instanceof final AuthenticationAwareTicket aware && aware.getAuthentication() != null
            && Strings.CS.equals(username, aware.getAuthentication().getPrincipal().getId());
    }

    private Stream<Map<String, Object>> getActiveSsoSessions(final SsoSessionsRequest ssoSessionsRequest) {
        val option = toReportOption(ssoSessionsRequest);
        return getNonExpiredTicketGrantingTickets(ssoSessionsRequest)
            .sorted(Comparator.comparing(TicketGrantingTicket::getId))
            .map(tgt -> buildSingleSignOnSessionFromTicketGrantingTicket(option, tgt));
    }

    private static SsoSessionReportOptions toReportOption(final SsoSessionsRequest ssoSessionsRequest) {
        return Optional.ofNullable(ssoSessionsRequest.getType()).map(SsoSessionReportOptions::valueOf).orElse(SsoSessionReportOptions.ALL);
    }

    private static Map<String, Object> buildSingleSignOnSessionFromTicketGrantingTicket(
        final SsoSessionReportOptions option,
        final TicketGrantingTicket tgt) {
        val authentication = tgt.getAuthentication();
        val principal = authentication.getPrincipal();
        val sso = new LinkedHashMap<String, Object>(SsoSessionAttributeKeys.values().length);
        sso.put(SsoSessionAttributeKeys.AUTHENTICATED_PRINCIPAL.getAttributeKey(), principal.getId());

        sso.put(SsoSessionAttributeKeys.AUTHENTICATION_DATE.getAttributeKey(), authentication.getAuthenticationDate());

        sso.put(SsoSessionAttributeKeys.AUTHENTICATION_DATE_FORMATTED.getAttributeKey(),
            DATE_FORMAT.format(DateTimeUtils.dateOf(authentication.getAuthenticationDate())));

        sso.put(SsoSessionAttributeKeys.CREATION_DATE_FORMATTED.getAttributeKey(),
            DATE_FORMAT.format(DateTimeUtils.dateOf(tgt.getCreationTime())));

        sso.put(SsoSessionAttributeKeys.LAST_USED_DATE_FORMATTED.getAttributeKey(),
            DATE_FORMAT.format(DateTimeUtils.dateOf(tgt.getLastTimeUsed())));

        sso.put(SsoSessionAttributeKeys.NUMBER_OF_USES.getAttributeKey(), tgt.getCountOfUses());
        sso.put(SsoSessionAttributeKeys.TICKET_GRANTING_TICKET_ID.getAttributeKey(), tgt.getId());
        sso.put(SsoSessionAttributeKeys.PRINCIPAL_ATTRIBUTES.getAttributeKey(), principal.getAttributes());
        sso.put(SsoSessionAttributeKeys.AUTHENTICATION_ATTRIBUTES.getAttributeKey(), authentication.getAttributes());

        val policyData = new LinkedHashMap<String, Object>();

        val expirationPolicy = tgt.getExpirationPolicy();
        if (expirationPolicy instanceof final IdleExpirationPolicy iep) {
            policyData.put("timeToIdle", iep.getTimeToIdle());
            Optional.ofNullable(iep.getIdleExpirationTime(tgt)).ifPresent(dt -> policyData.put("idleExpirationTime", dt));
        }
        policyData.put("timeToLive", expirationPolicy.getTimeToLive());
        policyData.put("clock", expirationPolicy.getClock().toString());
        policyData.put("name", expirationPolicy.getName());

        Optional.ofNullable(expirationPolicy.toMaximumExpirationTime(tgt)).ifPresent(dt -> policyData.put("maxExpirationTime", dt));

        sso.put(SsoSessionAttributeKeys.EXPIRATION_POLICY.getAttributeKey(), policyData);
        sso.put(SsoSessionAttributeKeys.REMEMBER_ME.getAttributeKey(),
            CoreAuthenticationUtils.isRememberMeAuthentication(authentication));
        if (option != SsoSessionReportOptions.DIRECT) {
            if (tgt.getProxiedBy() != null) {
                sso.put(SsoSessionAttributeKeys.IS_PROXIED.getAttributeKey(), Boolean.TRUE);
                sso.put(SsoSessionAttributeKeys.PROXIED_BY.getAttributeKey(), tgt.getProxiedBy().getId());
            } else {
                sso.put(SsoSessionAttributeKeys.IS_PROXIED.getAttributeKey(), Boolean.FALSE);
            }
        }

        val services = tgt.getServices();
        sso.put(SsoSessionAttributeKeys.AUTHENTICATED_SERVICES.getAttributeKey(), services);
        return sso;
    }

    /**
     * The single sign-on sessions the request pages through: the ticket-granting tickets and the proxy-granting tickets of
     * the registry, of the user when one is given, asked for by type and principal, which registries that keep tickets
     * apart by type or by user, such as Redis, answer without reading other tickets. The sessions of the requested kind
     * (direct, proxied or all) whose user id is exactly the one given, if any, are kept before the page is cut, so that
     * the page counts those sessions only. The page starts at {@code from} and holds at most {@code count} sessions. The
     * sessions of a user, which are few, are all asked for, since registries may match the user id regardless of case
     * before they count; otherwise each type is asked for no more sessions than the page ends with, which the registry
     * holds in memory, so a deep page costs as much as everything before it, and for all of them when that exceeds what
     * registries that count results with an integer, such as JPA, accept. Pages follow the order in which the registry returns
     * sessions, which need not be the same from one request to the next, and a registry that returns expired sessions it
     * has not removed yet can make a page shorter than {@code count}.
     *
     * @param ssoSessionsRequest the request
     * @return the sessions that have not expired
     */
    private Stream<TicketGrantingTicket> getNonExpiredTicketGrantingTickets(final SsoSessionsRequest ssoSessionsRequest) {
        val registry = ticketRegistryProvider.getObject();
        val option = toReportOption(ssoSessionsRequest);
        val username = ssoSessionsRequest.getUsername();
        val from = Math.max(0, ssoSessionsRequest.getFrom());
        val count = ssoSessionsRequest.getCount() > 0 ? ssoSessionsRequest.getCount() : Long.MAX_VALUE;
        val pageEnd = StringUtils.isBlank(username) && count <= Integer.MAX_VALUE - from ? from + count : 0;
        return Stream.of(TicketGrantingTicket.PREFIX, ProxyGrantingTicket.PROXY_GRANTING_TICKET_PREFIX)
            .flatMap(prefix -> registry.query(new TicketRegistryQueryCriteria()
                    .setType(prefix)
                    .setPrincipal(username)
                    .setDecode(true)
                    .setCount(pageEnd))
                .stream())
            .filter(TicketGrantingTicket.class::isInstance)
            .map(TicketGrantingTicket.class::cast)
            .filter(Predicate.not(Ticket::isExpired))
            .filter(ticket -> switch (option) {
                case PROXIED -> ticket.getProxiedBy() != null;
                case DIRECT -> ticket.getProxiedBy() == null;
                default -> true;
            })
            .filter(ticket -> StringUtils.isBlank(username) || isTicketOf(username, ticket))
            .skip(from)
            .limit(count);
    }

}
