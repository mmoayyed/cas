package org.apereo.cas.support.oauth.services;

import module java.base;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.configuration.support.DurationCapable;
import org.apereo.cas.configuration.support.RegularExpressionCapable;
import org.apereo.cas.services.RegisteredService;
import org.apereo.cas.util.RegexUtils;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.experimental.Accessors;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;

/**
 * This is {@link DefaultRegisteredServiceOAuthTokenExchangePolicy}.
 *
 * @author Misagh Moayyed
 * @since 7.1.0
 */
@Getter
@Setter
@EqualsAndHashCode
@AllArgsConstructor
@NoArgsConstructor
@JsonTypeInfo(use = JsonTypeInfo.Id.CLASS)
@ToString
@JsonInclude(JsonInclude.Include.NON_DEFAULT)
@Accessors(chain = true)
@Slf4j
public class DefaultRegisteredServiceOAuthTokenExchangePolicy implements RegisteredServiceOAuthTokenExchangePolicy {
    @Serial
    private static final long serialVersionUID = 1415436756392637729L;

    @RegularExpressionCapable
    private Set<String> allowedResources;

    @RegularExpressionCapable
    private Set<String> allowedAudience;

    @RegularExpressionCapable
    private Set<String> allowedTokenTypes;

    @RegularExpressionCapable
    private Set<String> allowedActorTokenTypes;

    @RegularExpressionCapable
    private Map<String, List<String>> requiredActorTokenAttributes;

    @RegularExpressionCapable
    private Set<String> allowedSubjectClientIds;

    @RegularExpressionCapable
    private Set<String> allowedActorClientIds;

    private Set<String> allowedSubjectIssuers;

    private Set<String> allowedSubjectAudiences;

    private boolean requireActorToken;

    private boolean allowRefreshTokenSubject;

    private @Nullable String allowedActorsAttribute;

    @DurationCapable
    private @Nullable String maxTimeToLive;

    private Map<String, String> idJagAudiences;

    @RegularExpressionCapable
    private Map<String, List<String>> idJagAllowedScopes;

    @Override
    public boolean isTokenExchangeAllowed(final RegisteredService registeredService, final Set<String> resources,
                                          final Set<String> audience, final String requestedType) {
        val allowedExchange = isTargetAllowed(resources, audience) && isTokenTypeAllowed(requestedType);
        if (!allowedExchange) {
            LOGGER.warn("Token exchange is not allowed for service [{}] for resource [{}], audience [{}] or requested token type[{}]",
                registeredService.getName(), resources, audience, requestedType);
        }
        return allowedExchange;
    }

    @Override
    public boolean isTargetAllowed(final Set<String> resources, final Set<String> audience) {
        val audienceAllowed = allowedAudience == null || (!audience.isEmpty()
            && audience.stream().allMatch(aud -> allowedAudience.stream().anyMatch(pattern -> matches(pattern, aud))));
        return isResourceAllowed(resources) && audienceAllowed;
    }

    @Override
    public boolean isIdJagAllowed(final RegisteredService registeredService, final Set<String> resources,
                                  final String audience, final String requestedType) {
        val allowed = isIdJagTargetAllowed(resources, audience) && isTokenTypeAllowed(requestedType);
        if (!allowed) {
            LOGGER.warn("Identity assertion grant is not allowed for service [{}] for resource [{}], audience [{}] or requested token type [{}]",
                registeredService.getName(), resources, audience, requestedType);
        }
        return allowed;
    }

    /**
     * Whether an ID-JAG may be issued for the audience and resources: the audience must be one of
     * {@link #idJagAudiences}, compared exactly, and the resources must be allowed as for any token exchange.
     * The audiences the policy defines for other token exchanges do not apply: an ID-JAG is issued for another
     * authorization server.
     *
     * @param resources the requested resources
     * @param audience  the requested audience
     * @return true/false
     */
    @Override
    public boolean isIdJagTargetAllowed(final Set<String> resources, final String audience) {
        return idJagAudiences != null && idJagAudiences.containsKey(audience) && isResourceAllowed(resources);
    }

    @Override
    public boolean definesIdJagAudiences() {
        return idJagAudiences != null && !idJagAudiences.isEmpty();
    }

    @Override
    public @Nullable String getIdJagClientId(final String audience) {
        return idJagAudiences == null ? null : StringUtils.trimToNull(idJagAudiences.get(audience));
    }

    /**
     * Keep the requested scopes the policy grants in an ID-JAG for the audience: those that match one of the
     * {@link #idJagAllowedScopes} of the audience in full, case-sensitively, or all of them when the audience has no list.
     *
     * @param audience the requested audience
     * @param scopes   the requested scopes
     * @return the granted scopes
     */
    @Override
    public Set<String> filterIdJagScopes(final String audience, final Set<String> scopes) {
        val allowedScopes = idJagAllowedScopes == null ? null : idJagAllowedScopes.get(audience);
        return allowedScopes == null
            ? new LinkedHashSet<>(scopes)
            : scopes.stream()
                .filter(scope -> RegisteredServiceOAuthResourceMatcher.isResourceAllowed(allowedScopes, scope))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private boolean isResourceAllowed(final Set<String> resources) {
        return allowedResources == null
            || (!resources.isEmpty() && RegisteredServiceOAuthResourceMatcher.areResourcesAllowed(allowedResources, resources));
    }

    private boolean isTokenTypeAllowed(final String requestedType) {
        return allowedTokenTypes == null || allowedTokenTypes.stream().anyMatch(type -> matches(type, requestedType));
    }

    @Override
    public boolean isActorTokenTypeAllowed(final String actorTokenType) {
        return allowedActorTokenTypes == null || allowedActorTokenTypes.stream().anyMatch(type -> matches(type, actorTokenType));
    }

    @Override
    public boolean canSubjectTokenActAs(final Authentication subject, final Authentication actor, final String actorTokenType) {
        val actorTokenTypeAllowed = isActorTokenTypeAllowed(actorTokenType);

        val availableAttributes = new HashMap<>(actor.getAttributes());
        availableAttributes.putAll(actor.getPrincipal().getAttributes());

        val actorTokenAllowed = requiredActorTokenAttributes == null || requiredActorTokenAttributes
            .entrySet()
            .stream()
            .allMatch(entry -> {
                val requiredAttributeValues = entry.getValue();
                val actorAttributeValues = availableAttributes.get(entry.getKey());
                return actorAttributeValues != null && requiredAttributeValues.stream()
                    .allMatch(pattern -> actorAttributeValues.stream().anyMatch(value -> matches(pattern, Objects.toString(value, null))));
            });
        return actorTokenTypeAllowed && actorTokenAllowed && isActorAllowedForSubject(subject, actor);
    }

    /**
     * Whether the actor may act for the user the subject token names. When {@link #allowedActorsAttribute} is defined,
     * that principal attribute of the subject, as the subject token carries it, lists who may act for that user, and the
     * subject of the actor token must equal one of its values; a subject without the attribute has no one acting for it.
     * Authentication attributes are not consulted: some of them come from the request, such as the claims a client asks
     * for, so a client could otherwise name its own actors. Without the attribute name, any actor the rest of the policy
     * accepts may act for any user.
     *
     * @param subject the authentication of the subject token
     * @param actor   the authentication of the actor token
     * @return true/false
     */
    private boolean isActorAllowedForSubject(final Authentication subject, final Authentication actor) {
        if (StringUtils.isBlank(allowedActorsAttribute)) {
            return true;
        }
        val allowedActors = Objects.requireNonNullElseGet(subject.getPrincipal().getAttributes().get(allowedActorsAttribute), List::of);
        val actorId = actor.getPrincipal().getId();
        val allowed = allowedActors.stream().anyMatch(value -> Objects.equals(Objects.toString(value, null), actorId));
        if (!allowed) {
            LOGGER.warn("Actor [{}] is not listed by attribute [{}] of subject [{}] as allowed to act for it",
                actorId, allowedActorsAttribute, subject.getPrincipal().getId());
        }
        return allowed;
    }

    /**
     * Whether the client may exchange tokens issued to another client: the client id must match one of
     * {@link #allowedSubjectClientIds} in full, case-sensitively.
     *
     * @param subjectClientId the client the subject token was issued to
     * @return true/false
     */
    @Override
    public boolean isSubjectClientAllowed(final String subjectClientId) {
        return allowedSubjectClientIds != null
            && RegisteredServiceOAuthResourceMatcher.isResourceAllowed(allowedSubjectClientIds, subjectClientId);
    }

    /**
     * Whether the client may exchange tokens of a trusted issuer outside CAS, or present identity assertion grants it
     * issued: the issuer must be one of {@link #allowedSubjectIssuers}, exactly.
     *
     * @param issuer the issuer of the token
     * @return true/false
     */
    @Override
    public boolean isSubjectIssuerAllowed(final String issuer) {
        return allowedSubjectIssuers != null && allowedSubjectIssuers.contains(issuer);
    }

    /**
     * Whether a token of a trusted issuer outside CAS that names the audience is issued for this client: the audience
     * must be one of {@link #allowedSubjectAudiences}, exactly.
     *
     * @param audience the audience the token names
     * @return true/false
     */
    @Override
    public boolean isSubjectAudienceAllowed(final String audience) {
        return allowedSubjectAudiences != null && allowedSubjectAudiences.contains(audience);
    }

    /**
     * Whether the client may present actor tokens issued to another client: the client id must match one of
     * {@link #allowedActorClientIds} in full, case-sensitively.
     *
     * @param actorClientId the client the actor token was issued to
     * @return true/false
     */
    @Override
    public boolean isActorClientAllowed(final String actorClientId) {
        return allowedActorClientIds != null
            && RegisteredServiceOAuthResourceMatcher.isResourceAllowed(allowedActorClientIds, actorClientId);
    }

    /**
     * Whether the value matches the pattern in full, ignoring case. A pattern that matched any part of the value would let
     * {@code https://api\\.example\\.org} allow {@code https://api.example.org.evil.com}.
     *
     * @param pattern the pattern
     * @param value   the value
     * @return true/false
     */
    private static boolean matches(final String pattern, @Nullable final String value) {
        return StringUtils.isNotBlank(value) && RegexUtils.matches(RegexUtils.createPattern(pattern), value);
    }

    @Override
    public boolean definesAllowedAudience() {
        return allowedAudience != null;
    }

    @Override
    public boolean requiresActorToken() {
        return requireActorToken;
    }

    @Override
    public boolean allowsRefreshTokenSubject() {
        return allowRefreshTokenSubject;
    }
}
