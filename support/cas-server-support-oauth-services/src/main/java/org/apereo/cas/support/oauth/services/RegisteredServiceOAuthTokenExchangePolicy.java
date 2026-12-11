package org.apereo.cas.support.oauth.services;

import module java.base;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.services.RegisteredService;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import org.jspecify.annotations.Nullable;

/**
 * This is {@link RegisteredServiceOAuthTokenExchangePolicy}.
 *
 * @author Misagh Moayyed
 * @since 7.1.0
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.CLASS)
public interface RegisteredServiceOAuthTokenExchangePolicy extends Serializable {

    /**
     * Determines whether token exchange is allowed.
     *
     * @param registeredService the registered service
     * @param resources         the resources
     * @param audience          the audience
     * @param requestedType     the requested token type
     * @return true /false
     */
    boolean isTokenExchangeAllowed(RegisteredService registeredService, Set<String> resources,
                                   Set<String> audience, String requestedType);

    /**
     * Whether the actor may act for the subject: the actor token type must be allowed, the actor must carry the required
     * attributes, and, when the policy names an attribute of the subject that lists who may act for that user, the
     * subject of the actor token must be among its values (RFC 8693, section 1.1).
     *
     * @param subject        the authentication of the subject token
     * @param actor          the authentication of the actor token
     * @param actorTokenType the actor token type
     * @return true/false
     */
    boolean canSubjectTokenActAs(Authentication subject, Authentication actor, String actorTokenType);

    /**
     * Whether the policy allows a token for the requested resources and audience. A refused target is reported as
     * {@code invalid_target}, any other refusal of the policy as {@code invalid_request} (RFC 8693, section 2.2.2).
     *
     * @param resources the requested resources
     * @param audience  the requested audience
     * @return true/false
     */
    default boolean isTargetAllowed(final Set<String> resources, final Set<String> audience) {
        return true;
    }

    /**
     * Whether the policy accepts actor tokens of the type, including the device secret of native SSO, which proves the
     * subject token rather than naming an actor.
     *
     * @param actorTokenType the actor token type
     * @return true/false
     */
    default boolean isActorTokenTypeAllowed(final String actorTokenType) {
        return true;
    }

    /**
     * Whether the client may exchange tokens issued to another client. A client always exchanges its own tokens;
     * tokens of other clients only when the policy lists them.
     *
     * @param subjectClientId the client the subject token was issued to
     * @return true/false
     */
    default boolean isSubjectClientAllowed(final String subjectClientId) {
        return false;
    }

    /**
     * Whether the client may exchange tokens of a trusted issuer outside CAS, or present identity assertion grants it
     * issued. CAS settings define which issuers are trusted at all; the policy lists those the client accepts.
     *
     * @param issuer the issuer of the token
     * @return true/false
     */
    default boolean isSubjectIssuerAllowed(final String issuer) {
        return false;
    }

    /**
     * Whether a token of a trusted issuer outside CAS that names the audience, other than this server, is issued for
     * this client, such as the client id the client has at that issuer, which the issuer puts in the ID tokens it issues
     * to it. A token naming only audiences of other clients is refused, so that a client cannot exchange tokens the
     * issuer issued to another one.
     *
     * @param audience the audience the token names
     * @return true/false
     */
    default boolean isSubjectAudienceAllowed(final String audience) {
        return false;
    }

    /**
     * Whether the client may present an actor token issued to another client. A client always acts with its own
     * tokens; with tokens of other clients only when the policy lists them.
     *
     * @param actorClientId the client the actor token was issued to
     * @return true/false
     */
    default boolean isActorClientAllowed(final String actorClientId) {
        return false;
    }

    /**
     * Whether the policy defines the audiences a token may be exchanged for. Without them, only registered
     * applications are accepted as an audience.
     *
     * @return true/false
     */
    default boolean definesAllowedAudience() {
        return false;
    }

    /**
     * Whether a token exchange must name an actor: the exchange is then delegation only, and a request without an actor
     * token, which would impersonate the subject, is refused. The device secret of native SSO is a proof of the subject
     * token rather than an actor, so it does not satisfy this.
     *
     * @return true/false
     */
    default boolean requiresActorToken() {
        return false;
    }

    /**
     * Whether the client may exchange its own refresh tokens. A refresh token is otherwise never a subject token: it is
     * kept by the client it was issued to and presented to CAS only, and exchanging it does not rotate it, so it is not
     * covered by the detection of reused refresh tokens that rotation provides. Refresh tokens of other clients are
     * refused even when they are allowed as subject clients.
     *
     * @return true/false
     */
    default boolean allowsRefreshTokenSubject() {
        return false;
    }

    /**
     * The longest an exchanged token may live, as an ISO-8601 duration or a number of seconds; the exchanged token never
     * outlives the subject token either. It applies to exchanged access, ID and refresh tokens, and to the refresh token
     * of native SSO.
     *
     * @return the maximum time to live, or null when there is none
     */
    default @Nullable String getMaxTimeToLive() {
        return null;
    }

    /**
     * Whether an Identity Assertion JWT Authorization Grant (ID-JAG) may be issued for the audience, an authorization
     * server the policy lists, along with the requested resources and token type (OAuth Identity Assertion Authorization
     * Grant, draft 06, section 4.3).
     *
     * @param registeredService the registered service
     * @param resources         the requested resources
     * @param audience          the requested audience
     * @param requestedType     the requested token type
     * @return true/false
     */
    default boolean isIdJagAllowed(final RegisteredService registeredService, final Set<String> resources,
                                   final String audience, final String requestedType) {
        return false;
    }

    /**
     * Whether an ID-JAG may be issued for the audience and the requested resources.
     *
     * @param resources the requested resources
     * @param audience  the requested audience
     * @return true/false
     */
    default boolean isIdJagTargetAllowed(final Set<String> resources, final String audience) {
        return false;
    }

    /**
     * Whether the policy lists authorization servers that ID-JAGs may be issued for.
     *
     * @return true/false
     */
    default boolean definesIdJagAudiences() {
        return false;
    }

    /**
     * The client id the application has at the authorization server an ID-JAG is issued for, which the ID-JAG names
     * (section 5.1).
     *
     * @param audience the audience
     * @return the client id, or null when the application has the same client id there
     */
    default @Nullable String getIdJagClientId(final String audience) {
        return null;
    }

    /**
     * The requested scopes an ID-JAG for the audience is granted. They are scopes of that authorization server, not of
     * CAS, so the scopes of the application do not apply.
     *
     * @param audience the audience
     * @param scopes   the requested scopes
     * @return the granted scopes
     */
    default Set<String> filterIdJagScopes(final String audience, final Set<String> scopes) {
        return Set.of();
    }
}
