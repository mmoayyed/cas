package org.apereo.cas.oidc.token;

import module java.base;
import org.apereo.cas.oidc.OidcConfigurationContext;
import org.apereo.cas.oidc.OidcConstants;
import org.apereo.cas.services.DefaultRegisteredServiceUsernameProvider;
import org.apereo.cas.services.OidcRegisteredService;
import org.apereo.cas.services.RegisteredServiceUsernameAttributeProvider;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20TokenExchangeTypes;
import org.apereo.cas.support.oauth.profile.OAuth20UserProfile;
import org.apereo.cas.support.oauth.services.OAuthRegisteredService;
import org.apereo.cas.support.oauth.util.OAuth20Utils;
import org.apereo.cas.support.oauth.validator.token.OAuth20InteractionRequiredException;
import org.apereo.cas.support.oauth.validator.token.OAuth20InvalidTargetException;
import org.apereo.cas.support.oauth.validator.token.OAuth20TokenExchangeGrantTypeTokenRequestValidator;
import org.apereo.cas.support.oauth.validator.token.OAuth20TokenExchangeResolution;
import org.apereo.cas.support.oauth.web.OAuth20RequestParameterResolver;
import org.apereo.cas.ticket.TicketGrantingTicket;
import org.apereo.cas.token.JwtBuilder;
import org.apereo.cas.util.DigestUtils;
import org.apereo.cas.util.function.FunctionUtils;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.NumericDate;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link OidcTokenExchangeGrantTypeTokenRequestValidator}.
 *
 * @author Misagh Moayyed
 * @since 7.3.0
 */
public class OidcTokenExchangeGrantTypeTokenRequestValidator extends OAuth20TokenExchangeGrantTypeTokenRequestValidator<OidcConfigurationContext> {
    public OidcTokenExchangeGrantTypeTokenRequestValidator(
        final ObjectProvider<OidcConfigurationContext> configurationContext) {
        super(configurationContext);
    }

    /**
     * Ensure the device secret is the actor token. An ID token is accepted as the subject token only for native SSO,
     * along with the device secret it is bound to (OpenID Connect Native SSO for Mobile Apps 1.0, sections 4.1 and 4.3).
     * An ID token alone is no credential: any client that holds one could otherwise obtain tokens for its subject.
     *
     * @param requestParameterResolver the request parameter resolver
     * @param request                  the request
     * @throws Throwable the throwable
     */
    static void ensureDeviceSecretActorToken(final OAuth20RequestParameterResolver requestParameterResolver,
                                             final HttpServletRequest request)
            throws Throwable {
        val actorToken = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.ACTOR_TOKEN);
        val actorTokenType = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.ACTOR_TOKEN_TYPE)
            .map(OAuth20TokenExchangeTypes::from)
            .filter(OAuth20TokenExchangeTypes.DEVICE_SECRET::equals);
        FunctionUtils.throwIf(actorToken.isEmpty() || actorTokenType.isEmpty(),
            () -> new IllegalArgumentException("An ID token subject token requires the device secret as the actor token"));
    }

    @Override
    protected boolean validateInternal(final HttpServletRequest request, final HttpServletResponse response,
                                       final String grantType, final OAuth20UserProfile uProfile)
            throws Throwable {
        val requestParameterResolver = getConfigurationContext().getObject().getRequestParameterResolver();
        val subjectTokenType = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.SUBJECT_TOKEN_TYPE)
            .map(OAuth20TokenExchangeTypes::from);
        val identityAssertionGrant = isIdJagRequested(requestParameterResolver, request);
        val outsideSubject = findOutsideIssuer(
            requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.SUBJECT_TOKEN_TYPE).orElse(StringUtils.EMPTY),
            requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.SUBJECT_TOKEN).orElse(StringUtils.EMPTY)).isPresent();
        val nativeSso = !identityAssertionGrant && !outsideSubject
            && subjectTokenType.filter(OAuth20TokenExchangeTypes.ID_TOKEN::equals).isPresent();
        if (nativeSso) {
            ensureDeviceSecretActorToken(requestParameterResolver, request);
        }
        val valid = super.validateInternal(request, response, grantType, uProfile);
        if (valid && identityAssertionGrant) {
            verifyIdJagRequest(request, subjectTokenType.orElse(null), uProfile);
        }
        if (valid && nativeSso) {
            ensureConsentIsNotRequired(request, uProfile);
        }
        return valid;
    }

    /**
     * Whether the request asks for an Identity Assertion JWT Authorization Grant (ID-JAG).
     *
     * @param requestParameterResolver the request parameter resolver
     * @param request                  the request
     * @return true/false
     */
    static boolean isIdJagRequested(final OAuth20RequestParameterResolver requestParameterResolver, final HttpServletRequest request) {
        return requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.REQUESTED_TOKEN_TYPE)
            .filter(type -> Strings.CI.equals(type, OAuth20TokenExchangeTypes.ID_JAG.getType()))
            .isPresent();
    }

    /**
     * Verify a request for an Identity Assertion JWT Authorization Grant (ID-JAG; OAuth Identity Assertion Authorization
     * Grant, draft 06, section 4.3). It is issued to a confidential client, which always authenticates, whose users are
     * known by their principal id: the ID-JAG names the user by that id, the same for every client that asks for the
     * same authorization server (section 5.2), and OAuth tokens carry the user id of the application they were issued
     * to, so an application with pairwise or attribute-based user ids cannot obtain one. The subject token is an
     * identity assertion, an ID token CAS issued to the client (see {@link #verifyIdJagIdToken}), or one of the client's
     * refresh tokens, which the token exchange policy must allow as for any token exchange; access tokens and JWTs are
     * no identity assertions. ID-JAGs carry no actor yet: a request that presents an actor token, or a subject token that
     * names an actor, is refused, so that a delegated token never turns into a grant for its subject alone.
     *
     * @param request          the request
     * @param subjectTokenType the subject token type
     * @param userProfile      the authenticated client profile
     * @throws Throwable the throwable
     */
    protected void verifyIdJagRequest(final HttpServletRequest request, @Nullable final OAuth20TokenExchangeTypes subjectTokenType,
                                      final OAuth20UserProfile userProfile)
            throws Throwable {
        val configurationContext = getConfigurationContext().getObject();
        val requestParameterResolver = configurationContext.getRequestParameterResolver();
        val clientId = Objects.requireNonNullElseGet(OAuth20Utils.getClientIdFromAuthenticatedProfile(userProfile), userProfile::getId);
        val registeredService = Objects.requireNonNull(OAuth20TokenExchangeResolution.of(request)
            .registeredService(configurationContext.getServicesManager(), clientId));
        if (OAuth20Utils.isPublicClient(registeredService)) {
            throw new IllegalArgumentException("Public client %s cannot obtain an identity assertion grant".formatted(clientId));
        }
        if (!isPrincipalIdUsername(registeredService.getUsernameAttributeProvider())) {
            throw new IllegalArgumentException("Client %s does not know users by their principal id and cannot obtain an identity assertion grant"
                .formatted(clientId));
        }
        if (requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.ACTOR_TOKEN).isPresent()) {
            throw new IllegalArgumentException("An identity assertion grant is not issued with an actor token");
        }
        if (subjectTokenType == OAuth20TokenExchangeTypes.ID_TOKEN) {
            val subjectToken = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.SUBJECT_TOKEN)
                .orElseThrow(() -> new IllegalArgumentException("Subject token cannot be undefined"));
            verifyIdJagIdToken(request, subjectToken, clientId);
        } else if (subjectTokenType == OAuth20TokenExchangeTypes.REFRESH_TOKEN) {
            val subjectToken = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.SUBJECT_TOKEN)
                .orElseThrow(() -> new IllegalArgumentException("Subject token cannot be undefined"));
            val refreshToken = OAuth20TokenExchangeResolution.of(request).refreshToken(configurationContext.getTicketRegistry(),
                configurationContext.getAccessTokenJwtBuilder(), subjectToken);
            val authentication = refreshToken.getAuthentication();
            if (authentication == null) {
                throw new IllegalArgumentException("Subject refresh token names no user");
            }
            if (authentication.containsAttribute(OAuth20Constants.CLAIM_ACT)) {
                throw new IllegalArgumentException("An identity assertion grant is not issued for a delegated subject token");
            }
        } else {
            throw new IllegalArgumentException("An identity assertion grant is issued for an ID token or a refresh token, not for %s"
                .formatted(subjectTokenType));
        }
    }

    /**
     * Whether the user id an application knows users by is their principal id, unchanged: no username attribute
     * provider, or the default one with no canonicalization, scope, removal pattern or encryption.
     *
     * @param usernameProvider the username attribute provider of the application
     * @return true/false
     */
    private static boolean isPrincipalIdUsername(@Nullable final RegisteredServiceUsernameAttributeProvider usernameProvider) {
        return usernameProvider == null
            || (usernameProvider instanceof final DefaultRegisteredServiceUsernameProvider defaultProvider
            && Strings.CI.equals(StringUtils.defaultIfBlank(defaultProvider.getCanonicalizationMode(), "NONE"), "NONE")
            && !defaultProvider.isEncryptUsername()
            && StringUtils.isAllBlank(defaultProvider.getScope(), defaultProvider.getRemovePattern()));
    }

    /**
     * Verify an ID token presented for an Identity Assertion JWT Authorization Grant (section 4.3): CAS issued it, as
     * an ID token, to the requesting client, it has not expired, and the single sign-on session it was issued in is
     * still valid (see {@link #locateIdTokenSession}), so that signing out of CAS ends the grants a client can obtain with
     * it. It is verified with the keys of the client it was issued to; its audience must name the requesting client. An
     * ID token CAS issues carries the session identifier {@code sid} derived from its {@code jti}, which tells it apart
     * from other JWTs CAS signs with the same keys, such as access tokens, and a {@code typ} header that names another
     * kind of token is refused. An ID token that names an actor ({@code act}) is refused, as ID-JAGs carry none.
     *
     * @param request     the request
     * @param idToken     the ID token
     * @param clientId    the requesting client
     * @throws Throwable the throwable
     */
    protected void verifyIdJagIdToken(final HttpServletRequest request, final String idToken, final String clientId) throws Throwable {
        val claims = verifyIdToken(getConfigurationContext().getObject(), request, idToken);
        val type = JwtBuilder.parseHeader(idToken).getType();
        val jwtId = claims.getJwtId();
        if ((type != null && !Strings.CI.equals(type.getType(), "JWT"))
            || StringUtils.isBlank(jwtId)
            || !Objects.equals(claims.getClaimValueAsString(OidcConstants.CLAIM_SESSION_ID), DigestUtils.sha(jwtId))) {
            throw new IllegalArgumentException("Subject token is not an ID token");
        }
        if (claims.getExpirationTime() == null || !claims.getExpirationTime().isAfter(NumericDate.now())) {
            throw new IllegalArgumentException("Subject ID token has expired");
        }
        if (!claims.getAudience().contains(clientId) || !Objects.equals(claims.getStringClaimValue(OAuth20Constants.CLIENT_ID), clientId)) {
            throw new IllegalArgumentException("Subject ID token was not issued to client %s".formatted(clientId));
        }
        if (claims.hasClaim(OAuth20Constants.CLAIM_ACT)) {
            throw new IllegalArgumentException("An identity assertion grant is not issued for a delegated subject token");
        }
        locateIdTokenSession(getConfigurationContext().getObject(), request, claims);
    }

    /**
     * Locate the single sign-on session an ID token was issued in, which must still be valid. CAS derives the
     * {@code jti} of an ID token from the identifier of that session, one way, so the session is found among the valid
     * sessions of the user the ID token names; an ID token issued without a session, or whose session has ended, has
     * none. The session is read from the ticket registry once per request (see {@link OAuth20TokenExchangeResolution}).
     * A stateless ticket registry keeps no sessions to find, so ID tokens are not accepted there.
     *
     * @param configurationContext the configuration context
     * @param request              the request
     * @param claims               the verified ID token claims
     * @return the ticket-granting ticket
     * @throws Throwable the throwable
     */
    static TicketGrantingTicket locateIdTokenSession(final OidcConfigurationContext configurationContext, final HttpServletRequest request,
                                                     final JwtClaims claims)
            throws Throwable {
        val jwtId = claims.getJwtId();
        val subject = claims.getSubject();
        val session = OAuth20TokenExchangeResolution.of(request).<TicketGrantingTicket>resolve(OAuth20TokenExchangeResolution.SESSION, jwtId, () -> {
            try (var sessions = configurationContext.getTicketRegistry().getSessionsFor(subject)) {
                return sessions
                    .filter(TicketGrantingTicket.class::isInstance)
                    .map(TicketGrantingTicket.class::cast)
                    .filter(ticket -> !ticket.isExpired() && Objects.equals(DigestUtils.sha512(ticket.getId()), jwtId))
                    .findFirst()
                    .orElse(null);
            }
        });
        if (session == null) {
            throw new IllegalArgumentException("The single sign-on session of the subject ID token has ended");
        }
        return session;
    }

    /**
     * Ensure native SSO needs no consent of the end-user (OpenID Connect Native SSO for Mobile Apps 1.0, section 4.3). CAS
     * keeps no record of consent: an application that does not bypass the approval prompt asks for consent at every
     * sign-in, so it cannot receive tokens without the end-user, and is told to send the end-user through the
     * authorization endpoint with {@code interaction_required}.
     *
     * @param request     the request
     * @param userProfile the authenticated client profile
     * @throws Throwable the throwable
     */
    protected void ensureConsentIsNotRequired(final HttpServletRequest request, final OAuth20UserProfile userProfile) throws Throwable {
        val configurationContext = getConfigurationContext().getObject();
        val clientId = Objects.requireNonNullElseGet(OAuth20Utils.getClientIdFromAuthenticatedProfile(userProfile), userProfile::getId);
        val registeredService = Objects.requireNonNull(OAuth20TokenExchangeResolution.of(request)
            .registeredService(configurationContext.getServicesManager(), clientId));
        val bypassed = registeredService.isBypassApprovalPrompt()
            || configurationContext.getCasProperties().getAuthn().getOauth().getCore().isBypassApprovalPrompt();
        if (!bypassed) {
            throw new OAuth20InteractionRequiredException("Client %s asks for consent, which native SSO cannot obtain".formatted(clientId));
        }
    }

    /**
     * Whether subject tokens of the type may be issued outside CAS: a JWT, or the ID token of another OpenID provider.
     *
     * @param subjectTokenType the subject token type
     * @return true/false
     */
    @Override
    protected boolean isOutsideSubjectTokenType(final OAuth20TokenExchangeTypes subjectTokenType) {
        return subjectTokenType == OAuth20TokenExchangeTypes.ID_TOKEN || super.isOutsideSubjectTokenType(subjectTokenType);
    }

    @Override
    protected Set<String> getOwnIssuers() {
        val issuers = new HashSet<>(super.getOwnIssuers());
        issuers.add(getConfigurationContext().getObject().getIssuerService().determineIssuer(Optional.empty()));
        return issuers;
    }

    /**
     * The audiences by which a subject token issued outside CAS names this OpenID provider: its issuer and its token
     * endpoint, along with those of the OAuth server.
     *
     * @return the audiences
     */
    @Override
    protected Set<String> getOwnAudiences() {
        val issuer = getConfigurationContext().getObject().getIssuerService().determineIssuer(Optional.empty());
        val audiences = new HashSet<>(super.getOwnAudiences());
        audiences.add(issuer);
        audiences.add(issuer + '/' + OidcConstants.TOKEN_URL);
        audiences.add(issuer + '/' + OidcConstants.ACCESS_TOKEN_URL);
        return audiences;
    }

    /**
     * Whether the audience names a registered application or this OpenID provider, by its issuer, as native SSO
     * token exchange requests do (OpenID Connect Native SSO for Mobile Apps 1.0, section 4.1).
     *
     * @param audience the requested audience
     * @return true/false
     */
    @Override
    protected boolean isRegisteredAudience(final String audience) {
        return audience.equals(getConfigurationContext().getObject().getIssuerService().determineIssuer(Optional.empty()))
            || super.isRegisteredAudience(audience);
    }

    /**
     * Whether the token type can be issued to the client. An OpenID Connect application may also request an ID token.
     *
     * @param tokenType         the requested token type
     * @param registeredService the requesting registered service
     * @return true/false
     */
    @Override
    protected boolean isIssuableTokenType(final OAuth20TokenExchangeTypes tokenType, final OAuthRegisteredService registeredService) {
        return switch (tokenType) {
            case ID_TOKEN -> registeredService instanceof OidcRegisteredService;
            case ID_JAG -> registeredService instanceof OidcRegisteredService
                && registeredService.getTokenExchangePolicy() != null
                && registeredService.getTokenExchangePolicy().definesIdJagAudiences();
            default -> super.isIssuableTokenType(tokenType, registeredService);
        };
    }

    /**
     * Verify the requested targets. An Identity Assertion JWT Authorization Grant is issued for exactly one audience, an
     * authorization server the token exchange policy of the client lists, else {@code invalid_request} for more or
     * fewer audiences and {@code invalid_target} for one that is not listed (section 4.3); the requested resources are
     * allowed as for any token exchange. Other token types are verified as any token exchange is.
     *
     * @param registeredService  the requesting registered service
     * @param resources          the requested resources
     * @param audience           the requested audience
     * @param requestedTokenType the requested token type
     */
    @Override
    protected void verifyTargets(final OAuthRegisteredService registeredService, final Set<String> resources,
                                 final Set<String> audience, final OAuth20TokenExchangeTypes requestedTokenType) {
        if (requestedTokenType != OAuth20TokenExchangeTypes.ID_JAG) {
            super.verifyTargets(registeredService, resources, audience, requestedTokenType);
            return;
        }
        if (audience.size() != 1) {
            throw new IllegalArgumentException("An identity assertion grant is issued for exactly one audience");
        }
        val tokenExchangePolicy = Objects.requireNonNull(registeredService.getTokenExchangePolicy());
        val target = audience.iterator().next();
        if (!tokenExchangePolicy.isIdJagAllowed(registeredService, resources, target, requestedTokenType.getType())) {
            if (!tokenExchangePolicy.isIdJagTargetAllowed(resources, target)) {
                throw new OAuth20InvalidTargetException("Requested audience or resource is not authorized for client %s"
                    .formatted(registeredService.getClientId()));
            }
            throw new IllegalArgumentException("Token exchange policy of client %s does not allow the request".formatted(registeredService.getClientId()));
        }
    }

    /**
     * Resolve the client an ID token actor was issued to, from its claims verified with the keys of that client. The
     * device secret of native SSO names no client of its own: it is bound to the subject ID token.
     *
     * @param request        the request
     * @param actorTokenType the actor token type
     * @param actorToken     the actor token
     * @param userProfile    the authenticated client profile
     * @return the client the actor token was issued to, if this validator resolves the type
     * @throws Throwable the throwable
     */
    @Override
    protected Optional<String> extractActorClientId(final HttpServletRequest request, final OAuth20TokenExchangeTypes actorTokenType,
                                                    final String actorToken, final OAuth20UserProfile userProfile)
            throws Throwable {
        if (actorTokenType == OAuth20TokenExchangeTypes.ID_TOKEN) {
            val claims = verifyIdToken(getConfigurationContext().getObject(), request, actorToken);
            return Optional.of(claims.getStringClaimValue(OAuth20Constants.CLIENT_ID));
        }
        return super.extractActorClientId(request, actorTokenType, actorToken, userProfile);
    }

    /**
     * Verify an ID token with the keys of the client it was issued to, once per request: the claims are kept for the rest
     * of the request (see {@link OAuth20TokenExchangeResolution}), so the validator and the extractor verify it only once.
     *
     * @param configurationContext the configuration context
     * @param request              the request
     * @param idToken              the ID token
     * @return the verified claims
     * @throws Throwable the throwable
     */
    static JwtClaims verifyIdToken(final OidcConfigurationContext configurationContext, final HttpServletRequest request,
                                   final String idToken)
            throws Throwable {
        val resolution = OAuth20TokenExchangeResolution.of(request);
        return Objects.requireNonNull(resolution.resolve(OAuth20TokenExchangeResolution.ID_TOKEN_CLAIMS, idToken, () -> {
            val registeredService = resolution.registeredService(configurationContext.getServicesManager(),
                OAuth20Utils.extractClientIdFromToken(idToken));
            return configurationContext.getIdTokenSigningAndEncryptionService().decode(idToken, Optional.ofNullable(registeredService));
        }));
    }

    /**
     * Locate the registered service that owns the subject token. For native SSO, the ID token belongs to the client it was
     * issued to, and is verified with the keys of that client before it is accepted. A token of a trusted issuer outside
     * CAS, the ID token of another OpenID provider included, is verified as any such token is.
     *
     * @param request          the request
     * @param subjectTokenType the subject token type
     * @param subjectToken     the subject token
     * @param userProfile      the authenticated client profile
     * @return the registered service
     * @throws Throwable the throwable
     */
    @Override
    protected @Nullable OAuthRegisteredService extractRegisteredService(final HttpServletRequest request,
                                                                        final String subjectTokenType,
                                                                        final String subjectToken,
                                                                        final OAuth20UserProfile userProfile)
            throws Throwable {
        val configurationContext = getConfigurationContext().getObject();
        if (findOutsideIssuer(subjectTokenType, subjectToken).isPresent()) {
            return super.extractRegisteredService(request, subjectTokenType, subjectToken, userProfile);
        }
        if ((configurationContext.getDiscoverySettings().isNativeSsoSupported()
            || isIdJagRequested(configurationContext.getRequestParameterResolver(), request))
            && OAuth20TokenExchangeTypes.from(subjectTokenType) == OAuth20TokenExchangeTypes.ID_TOKEN) {
            verifyIdToken(configurationContext, request, subjectToken);
            return OAuth20TokenExchangeResolution.of(request).registeredService(configurationContext.getServicesManager(),
                OAuth20Utils.extractClientIdFromToken(subjectToken));
        }
        return super.extractRegisteredService(request, subjectTokenType, subjectToken, userProfile);
    }
}
