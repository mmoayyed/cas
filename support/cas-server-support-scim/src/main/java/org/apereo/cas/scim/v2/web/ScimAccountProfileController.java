package org.apereo.cas.scim.v2.web;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.scim.v2.ScimService;
import org.apereo.cas.ticket.registry.TicketRegistrySupport;
import org.apereo.cas.util.LoggingUtils;
import org.apereo.cas.util.serialization.JacksonObjectMapperFactory;
import org.apereo.cas.web.AbstractController;
import org.apereo.cas.web.cookie.CasCookieBuilder;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;

/**
 * The account of the signed-in user on the global SCIM server, read-only, for the account profile. The user is the one
 * the ticket-granting ticket cookie names, never anyone the request names, and only a few fields are returned: the user
 * name, name, emails, phone numbers, groups and when the account was created and last changed.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@RequiredArgsConstructor
@ResponseBody
@Tag(name = "SCIM")
@Slf4j
public class ScimAccountProfileController extends AbstractController {
    /**
     * The path the account profile reads the SCIM account from.
     */
    public static final String ENDPOINT_SCIM_ACCOUNT = "/account/scim";

    private static final ObjectMapper MAPPER = JacksonObjectMapperFactory.builder()
        .defaultTypingEnabled(false).build().toObjectMapper();

    private final CasConfigurationProperties casProperties;

    private final ObjectProvider<ScimService> scimService;

    private final ObjectProvider<CasCookieBuilder> ticketGrantingTicketCookieGenerator;

    private final ObjectProvider<TicketRegistrySupport> ticketRegistrySupport;

    /**
     * The signed-in user's account on the global SCIM server: {@code active}, {@code inactive}, {@code missing}, or
     * {@code error} when the server cannot be asked, with the account's fields when there is one.
     *
     * @param request the request, carrying the ticket-granting ticket cookie
     * @return the account, unauthorized when no one is signed in, or not found when no global SCIM server is defined
     */
    @GetMapping(path = ENDPOINT_SCIM_ACCOUNT, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "The signed-in user's account on the global SCIM server, read-only")
    public ResponseEntity<Map<String, Object>> account(final HttpServletRequest request) {
        if (!casProperties.getScim().isEnabled() || StringUtils.isBlank(casProperties.getScim().getTarget())) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).cacheControl(CacheControl.noStore()).build();
        }
        val ticketGrantingTicketId = ticketGrantingTicketCookieGenerator.getObject().retrieveCookieValue(request);
        val authentication = StringUtils.isBlank(ticketGrantingTicketId)
            ? null
            : ticketRegistrySupport.getObject().getAuthenticationFrom(ticketGrantingTicketId);
        if (authentication == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).cacheControl(CacheControl.noStore()).build();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(lookUp(authentication.getPrincipal().getId()));
    }

    /**
     * The user's account on the global SCIM server, trimmed to the fields the account profile shows.
     *
     * @param username the user name
     * @return the status and, when there is an account, its fields
     */
    private Map<String, Object> lookUp(final String username) {
        val result = new LinkedHashMap<String, Object>();
        val scim = scimService.getObject();
        try (val requestBuilder = scim.getScimRequestBuilder(Optional.empty())) {
            val response = scim.findUser(requestBuilder, username);
            if (!response.isSuccess()) {
                result.put("status", "error");
            } else if (response.getResource().getTotalResults() == 0) {
                result.put("status", "missing");
            } else {
                val user = response.getResource().getListedResources().getFirst();
                result.put("status", user.isActive().orElse(Boolean.TRUE) ? "active" : "inactive");
                result.putAll(fieldsOf(MAPPER.readValue(user.toString(), Map.class)));
            }
        } catch (final Exception e) {
            LoggingUtils.warn(LOGGER, e);
            result.put("status", "error");
        }
        return result;
    }

    /**
     * The fields of a SCIM user resource the account profile shows, with the primary email first.
     *
     * @param resource the user resource, as the SCIM server returned it
     * @return the fields that have a value
     */
    private static Map<String, Object> fieldsOf(final Map<?, ?> resource) {
        val fields = new LinkedHashMap<String, Object>();
        Optional.ofNullable(resource.get("userName")).map(String::valueOf).ifPresent(value -> fields.put("userName", value));
        val name = resource.get("name") instanceof final Map<?, ?> names ? names : Map.of();
        Stream.of(name.get("formatted"),
                Stream.of(name.get("givenName"), name.get("familyName")).filter(Objects::nonNull).map(String::valueOf)
                    .collect(Collectors.joining(" ")),
                resource.get("displayName"))
            .filter(Objects::nonNull)
            .map(String::valueOf)
            .filter(StringUtils::isNotBlank)
            .findFirst()
            .ifPresent(value -> fields.put("name", value));
        val emails = valuesOf(resource.get("emails"), "value", true);
        if (!emails.isEmpty()) {
            fields.put("emails", emails);
        }
        val phoneNumbers = valuesOf(resource.get("phoneNumbers"), "value", true);
        if (!phoneNumbers.isEmpty()) {
            fields.put("phoneNumbers", phoneNumbers);
        }
        val groups = valuesOf(resource.get("groups"), "display", false);
        if (!groups.isEmpty()) {
            fields.put("groups", groups);
        }
        if (resource.get("meta") instanceof final Map<?, ?> meta) {
            Optional.ofNullable(meta.get("created")).map(String::valueOf).ifPresent(value -> fields.put("created", value));
            Optional.ofNullable(meta.get("lastModified")).map(String::valueOf).ifPresent(value -> fields.put("lastModified", value));
        }
        return fields;
    }

    /**
     * The values of a multi-valued SCIM attribute, such as emails or groups. A group without a display name is named by
     * its value.
     *
     * @param attribute   the attribute, a list of complex values
     * @param key         the sub-attribute to read
     * @param primaryFirst whether the value marked primary goes first
     * @return the values
     */
    private static List<String> valuesOf(final Object attribute, final String key, final boolean primaryFirst) {
        if (!(attribute instanceof final List<?> entries)) {
            return List.of();
        }
        return entries.stream()
            .filter(Map.class::isInstance)
            .map(Map.class::cast)
            .sorted(Comparator.comparingInt(entry -> primaryFirst && Boolean.TRUE.equals(entry.get("primary")) ? 0 : 1))
            .map(entry -> Optional.ofNullable(entry.get(key)).orElseGet(() -> entry.get("value")))
            .filter(Objects::nonNull)
            .map(String::valueOf)
            .filter(StringUtils::isNotBlank)
            .toList();
    }
}
