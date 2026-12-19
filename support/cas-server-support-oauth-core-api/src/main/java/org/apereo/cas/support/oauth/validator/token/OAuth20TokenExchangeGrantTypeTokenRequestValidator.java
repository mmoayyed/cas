package org.apereo.cas.support.oauth.validator.token;

import module java.base;
import org.apereo.cas.audit.AuditableContext;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20TokenExchangeTypes;
import org.apereo.cas.support.oauth.profile.OAuth20UserProfile;
import org.apereo.cas.support.oauth.services.OAuthRegisteredService;
import org.apereo.cas.support.oauth.services.RegisteredServiceOAuthResourceMatcher;
import org.apereo.cas.support.oauth.services.RegisteredServiceOAuthTokenExchangePolicy;
import org.apereo.cas.support.oauth.trust.OAuth20TrustedIssuers;
import org.apereo.cas.support.oauth.util.OAuth20Utils;
import org.apereo.cas.support.oauth.validator.CertificateBoundAccessTokenRequiredException;
import org.apereo.cas.support.oauth.web.endpoints.OAuth20ConfigurationContext;
import org.apereo.cas.ticket.OAuth20Token;
import org.apereo.cas.util.function.FunctionUtils;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.oauth2.sdk.dpop.verifiers.InvalidDPoPProofException;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link OAuth20TokenExchangeGrantTypeTokenRequestValidator}.
 *
 * @author Misagh Moayyed
 * @since 7.1.0
 */
@Slf4j
public class OAuth20TokenExchangeGrantTypeTokenRequestValidator<T extends OAuth20ConfigurationContext> extends BaseOAuth20TokenRequestValidator<T> {
    public OAuth20TokenExchangeGrantTypeTokenRequestValidator(final ObjectProvider<T> configurationContext) {
        super(configurationContext);
    }

    @Override
    protected boolean validateInternal(final HttpServletRequest request, final HttpServletResponse response, final String grantType,
                                       final OAuth20UserProfile uProfile)
            throws Throwable {
        OAuth20TokenExchangeResolution.begin(request);
        val configurationContext = getConfigurationContext().getObject();
        val requestParameterResolver = configurationContext.getRequestParameterResolver();
        val subjectTokenType = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.SUBJECT_TOKEN_TYPE)
            .orElseThrow(() -> new IllegalArgumentException("Subject token type cannot be undefined"));
        val subjectToken = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.SUBJECT_TOKEN)
            .orElseThrow(() -> new IllegalArgumentException("Subject token cannot be undefined"));
        val requestedTokenType = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.REQUESTED_TOKEN_TYPE)
            .orElseGet(OAuth20TokenExchangeTypes.ACCESS_TOKEN::getType);
        val requestedType = OAuth20TokenExchangeTypes.from(requestedTokenType);

        val subjectRegisteredService = Objects.requireNonNull(extractRegisteredService(request, subjectTokenType, subjectToken, uProfile));

        val audit = AuditableContext.builder().registeredService(subjectRegisteredService).build();
        val accessResult = configurationContext.getRegisteredServiceAccessStrategyEnforcer().execute(audit);
        accessResult.throwExceptionIfNeeded();

        val authenticatedClientId = Objects.requireNonNullElseGet(
            OAuth20Utils.getClientIdFromAuthenticatedProfile(uProfile), uProfile::getId);
        val requestingClientId = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.CLIENT_ID)
            .orElse(authenticatedClientId);
        FunctionUtils.throwIf(!Objects.equals(authenticatedClientId, requestingClientId),
            () -> new IllegalArgumentException("Authenticated client %s cannot request a token exchange for client %s"
                .formatted(authenticatedClientId, requestingClientId)));

        val registeredService = OAuth20TokenExchangeResolution.of(request)
            .registeredService(configurationContext.getServicesManager(), authenticatedClientId);
        val requesterAudit = AuditableContext.builder().registeredService(registeredService).build();
        configurationContext.getRegisteredServiceAccessStrategyEnforcer().execute(requesterAudit).throwExceptionIfNeeded();

        if (!isGrantTypeSupportedBy(registeredService, getGrantType().getType(), true)) {
            LOGGER.warn("Requested grant type [{}] is not authorized by service definition [{}]",
                grantType, registeredService.getServiceId());
            return false;
        }
        FunctionUtils.throwIf(!isIssuableTokenType(requestedType, registeredService),
            () -> new IllegalArgumentException("Requested token type %s cannot be issued to client %s"
                .formatted(requestedTokenType, registeredService.getClientId())));
        val tokenExchangePolicy = registeredService.getTokenExchangePolicy();
        if (OAuth20TokenExchangeTypes.from(subjectTokenType) == OAuth20TokenExchangeTypes.REFRESH_TOKEN) {
            verifyRefreshTokenSubject(registeredService, subjectRegisteredService);
        }
        verifySubjectClient(registeredService, subjectRegisteredService);
        val outsideIssuer = findOutsideIssuer(subjectTokenType, subjectToken);
        if (outsideIssuer.isPresent()) {
            verifyOutsideSubject(request, registeredService, outsideIssuer.get(), requestedType);
        }

        val actorToken = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.ACTOR_TOKEN);
        val actorTokenType = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.ACTOR_TOKEN_TYPE).map(OAuth20TokenExchangeTypes::from);
        FunctionUtils.throwIf(actorToken.isPresent() && actorTokenType.isEmpty(),
            () -> new IllegalArgumentException("Actor token type cannot be undefined when actor token is provided"));
        if (actorToken.isPresent()) {
            extractActorClientId(request, actorTokenType.orElseThrow(), actorToken.get(), uProfile)
                .ifPresent(actorClientId -> verifyActorClient(registeredService, actorClientId));
        }
        val actorPresented = actorToken.isPresent() && actorTokenType.filter(type -> type != OAuth20TokenExchangeTypes.DEVICE_SECRET).isPresent();
        FunctionUtils.throwIf(tokenExchangePolicy != null && tokenExchangePolicy.requiresActorToken() && !actorPresented,
            () -> new IllegalArgumentException("Token exchange policy of client %s only allows delegation, with an actor token"
                .formatted(registeredService.getClientId())));

        val resources = requestParameterResolver.resolveRequestedResources(request);
        val audience = requestParameterResolver.resolveRequestedAudience(request);
        FunctionUtils.throwIf(!resources.stream().allMatch(RegisteredServiceOAuthResourceMatcher::isValidResource),
            () -> new OAuth20InvalidTargetException("Requested resource %s is not an absolute URI without a fragment".formatted(resources)));
        if (!registeredService.getAllowedResources().isEmpty()
            && !RegisteredServiceOAuthResourceMatcher.areResourcesAllowed(requestParameterResolver.resolveAllowedResources(registeredService), resources)) {
            throw new OAuth20InvalidTargetException("Requested resource is not authorized for client %s".formatted(registeredService.getClientId()));
        }
        verifyTargets(registeredService, resources, audience, requestedType);
        return true;
    }

    /**
     * The trusted issuer outside CAS of the subject token, if it claims one (see {@link OAuth20TrustedIssuers}): a JWT
     * whose {@code iss} is an issuer CAS settings trust, other than CAS itself, whose tokens are always resolved as the
     * tokens CAS issued. Nothing is verified yet.
     *
     * @param subjectTokenType the subject token type
     * @param subjectToken     the subject token
     * @return the trusted issuer
     */
    protected Optional<String> findOutsideIssuer(final String subjectTokenType, final String subjectToken) {
        val trustedIssuers = getConfigurationContext().getObject().getTrustedIssuers();
        if (trustedIssuers == null || trustedIssuers.isEmpty() || !isOutsideSubjectTokenType(OAuth20TokenExchangeTypes.from(subjectTokenType))) {
            return Optional.empty();
        }
        return trustedIssuers.findIssuer(subjectToken).filter(issuer -> !getOwnIssuers().contains(issuer));
    }

    /**
     * Whether subject tokens of the type may be issued outside CAS: a JWT.
     *
     * @param subjectTokenType the subject token type
     * @return true/false
     */
    protected boolean isOutsideSubjectTokenType(final OAuth20TokenExchangeTypes subjectTokenType) {
        return subjectTokenType == OAuth20TokenExchangeTypes.JWT;
    }

    /**
     * The issuers CAS itself issues tokens as.
     *
     * @return the issuers
     */
    protected Set<String> getOwnIssuers() {
        return Set.of(getConfigurationContext().getObject().getCasProperties().getServer().getPrefix());
    }

    /**
     * The audiences by which a subject token issued outside CAS names this server: its issuer and its token endpoint.
     *
     * @return the audiences
     */
    protected Set<String> getOwnAudiences() {
        val prefix = getConfigurationContext().getObject().getCasProperties().getServer().getPrefix();
        return Set.of(prefix,
            prefix + OAuth20Constants.BASE_OAUTH20_URL + '/' + OAuth20Constants.ACCESS_TOKEN_URL,
            prefix + OAuth20Constants.BASE_OAUTH20_URL + '/' + OAuth20Constants.TOKEN_URL);
    }

    /**
     * Verify a subject token issued by a trusted issuer outside CAS (RFC 8693, section 2.1, leaves its validation to
     * the server). The token exchange policy of the requesting client must list the issuer (see
     * {@link org.apereo.cas.support.oauth.services.RegisteredServiceOAuthTokenExchangePolicy#isSubjectIssuerAllowed(String)}),
     * checked before anything is fetched or verified. The token must be signed with the keys of that issuer and an
     * algorithm accepted for it, unexpired, name a subject, and name this server, or an audience the token exchange
     * policy of the requesting client lists (so never a token the issuer issued to another client), as its audience, as
     * the receiving server of identity chaining checks (OAuth Identity and Authorization Chaining Across Domains, section
     * 2.4.2). A token accepted only because it names this server must also name the client it was issued for, with
     * {@code client_id} or else {@code azp}: the requesting client, or a client whose tokens its token exchange policy
     * lets it exchange (see {@link #verifyOutsideSubjectClient}), so that a client trusting the same issuer cannot
     * exchange a token meant for another client of this server. A token that names an actor ({@code act}) is refused: what
     * the issuer delegated is not carried over. A token bound to a DPoP key or a client certificate ({@code cnf}) needs
     * the request to prove possession of it, as a bound token of CAS does (see
     * {@link #verifyTokenBinding(OAuth20Token, OAuth20UserProfile)}), and a public client, which proves nothing about
     * itself, may only exchange such a bound token, so that a leaked bearer token of the issuer cannot be exchanged by
     * whoever knows the client id. The verified claims are kept for the extractor
     * (see {@link OAuth20TokenExchangeResolution#OUTSIDE_SUBJECT_CLAIMS}).
     *
     * @param request           the request
     * @param registeredService the requesting registered service
     * @param issuer            the trusted issuer the token claims
     * @param subjectTokenType  the subject token type
     * @param subjectToken      the subject token
     * @param userProfile       the authenticated client profile
     * @throws Throwable the throwable
     */
    protected void verifyOutsideSubjectToken(final HttpServletRequest request, final OAuthRegisteredService registeredService,
                                             final String issuer, final OAuth20TokenExchangeTypes subjectTokenType,
                                             final String subjectToken, final OAuth20UserProfile userProfile)
            throws Throwable {
        val tokenExchangePolicy = registeredService.getTokenExchangePolicy();
        if (tokenExchangePolicy == null || !tokenExchangePolicy.isSubjectIssuerAllowed(issuer)) {
            throw new IllegalArgumentException("Client %s may not exchange tokens of issuer %s".formatted(registeredService.getClientId(), issuer));
        }
        val trustedIssuers = getConfigurationContext().getObject().getTrustedIssuers();
        val types = new HashSet<JOSEObjectType>();
        types.add(null);
        types.add(JOSEObjectType.JWT);
        if (subjectTokenType == OAuth20TokenExchangeTypes.JWT) {
            types.add(new JOSEObjectType("at+jwt"));
        }
        val claims = trustedIssuers.verify(subjectToken, types);
        val audiences = Optional.ofNullable(claims.getAudience()).orElseGet(List::of);
        if (audiences.stream().noneMatch(tokenExchangePolicy::isSubjectAudienceAllowed)) {
            val ownAudiences = getOwnAudiences();
            if (audiences.stream().noneMatch(ownAudiences::contains)) {
                throw new IllegalArgumentException("Subject token of issuer %s is not issued for this server or client %s"
                    .formatted(issuer, registeredService.getClientId()));
            }
            verifyOutsideSubjectClient(registeredService, tokenExchangePolicy, issuer, claims);
        }
        if (claims.getClaim(OAuth20Constants.CLAIM_ACT) != null) {
            throw new IllegalArgumentException("Subject token of issuer %s names an actor".formatted(issuer));
        }
        val confirmation = claims.getJSONObjectClaim(OAuth20Constants.CLAIM_CONFIRMATION);
        if (!OAuth20Utils.isConfirmationProven(confirmation, userProfile.getAttribute(OAuth20Constants.DPOP_CONFIRMATION),
            userProfile.getAttribute(OAuth20Constants.X509_CERTIFICATE_DIGEST))) {
            if (confirmation.containsKey(OAuth20Constants.CONFIRMATION_JWK_THUMBPRINT)) {
                throw new InvalidDPoPProofException("Subject token of issuer %s is bound to a DPoP key the request does not prove possession of"
                    .formatted(issuer));
            }
            if (confirmation.containsKey(OAuth20Constants.CONFIRMATION_CERTIFICATE_THUMBPRINT)) {
                throw new CertificateBoundAccessTokenRequiredException("Subject token of issuer %s is bound to a certificate the request does not present"
                    .formatted(issuer));
            }
            throw new IllegalArgumentException("Subject token of issuer %s is bound by a method this server does not support".formatted(issuer));
        }
        if (OAuth20Utils.isPublicClient(registeredService) && (confirmation == null || confirmation.isEmpty())) {
            throw new IllegalArgumentException("Public client %s may only exchange tokens of issuer %s that are bound to the request"
                .formatted(registeredService.getClientId(), issuer));
        }
        OAuth20TokenExchangeResolution.of(request).resolve(OAuth20TokenExchangeResolution.OUTSIDE_SUBJECT_CLAIMS, subjectToken, () -> claims);
    }

    /**
     * Verify a subject token of a trusted issuer outside CAS that names this server as its audience was issued for the
     * requesting client: its {@code client_id} claim, or else its {@code azp} claim, must name the requesting client or
     * a client the token exchange policy of the requesting client lists
     * (see {@link org.apereo.cas.support.oauth.services.RegisteredServiceOAuthTokenExchangePolicy#isSubjectClientAllowed(String)}).
     * A token that names no client is refused, as nothing ties it to the requesting client.
     *
     * @param registeredService   the requesting registered service
     * @param tokenExchangePolicy the token exchange policy of the requesting registered service
     * @param issuer              the issuer of the subject token
     * @param claims              the verified claims of the subject token
     * @throws Exception the exception
     */
    protected void verifyOutsideSubjectClient(final OAuthRegisteredService registeredService,
                                              final RegisteredServiceOAuthTokenExchangePolicy tokenExchangePolicy,
                                              final String issuer, final JWTClaimsSet claims)
            throws Exception {
        val clientId = StringUtils.defaultIfBlank(claims.getStringClaim(OAuth20Constants.CLIENT_ID),
            claims.getStringClaim(OAuth20Constants.CLAIM_AZP));
        if (StringUtils.isBlank(clientId)) {
            throw new IllegalArgumentException("Subject token of issuer %s for this server names no client".formatted(issuer));
        }
        if (!Strings.CS.equals(clientId, registeredService.getClientId()) && !tokenExchangePolicy.isSubjectClientAllowed(clientId)) {
            throw new IllegalArgumentException("Client %s may not exchange tokens of issuer %s issued for client %s"
                .formatted(registeredService.getClientId(), issuer, clientId));
        }
    }

    /**
     * Verify the request for a subject token of a trusted issuer outside CAS, which
     * {@link #verifyOutsideSubjectToken} accepted: no actor token is presented, as delegation by outside parties is not
     * carried, and only an access token, as its
     * identifier or as a JWT, is requested: refresh tokens, ID tokens and identity assertion grants are issued for the
     * sessions and users of CAS, and the token was issued in neither.
     *
     * @param request            the request
     * @param registeredService  the requesting registered service
     * @param issuer             the issuer of the subject token
     * @param requestedTokenType the requested token type
     */
    protected void verifyOutsideSubject(final HttpServletRequest request, final OAuthRegisteredService registeredService,
                                        final String issuer, final OAuth20TokenExchangeTypes requestedTokenType) {
        if (getConfigurationContext().getObject().getRequestParameterResolver().resolveRequestParameter(request, OAuth20Constants.ACTOR_TOKEN).isPresent()) {
            throw new IllegalArgumentException("A subject token of issuer %s is not exchanged with an actor token".formatted(issuer));
        }
        if (requestedTokenType != OAuth20TokenExchangeTypes.ACCESS_TOKEN && requestedTokenType != OAuth20TokenExchangeTypes.JWT) {
            throw new IllegalArgumentException("A subject token of issuer %s is exchanged for an access token only".formatted(issuer));
        }
    }

    /**
     * Verify the token exchange policy of the requesting client allows the requested audience, resources and token type.
     * Without allowed audiences in the policy, an audience must name a registered application
     * (see {@link #isRegisteredAudience(String)}). A refused audience or resource is {@code invalid_target}, any other
     * refusal of the policy {@code invalid_request} (RFC 8693, section 2.2.2).
     *
     * @param registeredService  the requesting registered service
     * @param resources          the requested resources
     * @param audience           the requested audience
     * @param requestedTokenType the requested token type
     */
    protected void verifyTargets(final OAuthRegisteredService registeredService, final Set<String> resources,
                                 final Set<String> audience, final OAuth20TokenExchangeTypes requestedTokenType) {
        val tokenExchangePolicy = registeredService.getTokenExchangePolicy();
        if ((tokenExchangePolicy == null || !tokenExchangePolicy.definesAllowedAudience())
            && !audience.stream().allMatch(this::isRegisteredAudience)) {
            throw new OAuth20InvalidTargetException("Requested audience %s names no registered application".formatted(audience));
        }
        if (tokenExchangePolicy != null
            && !tokenExchangePolicy.isTokenExchangeAllowed(registeredService, resources, audience, requestedTokenType.getType())) {
            if (!tokenExchangePolicy.isTargetAllowed(resources, audience)) {
                throw new OAuth20InvalidTargetException("Requested resource or audience is not authorized for client %s"
                    .formatted(registeredService.getClientId()));
            }
            throw new IllegalArgumentException("Token exchange policy of client %s does not allow the request".formatted(registeredService.getClientId()));
        }
    }

    /**
     * Verify the requesting client may exchange the subject token. A client exchanges its own tokens; tokens issued to
     * another client only when its token exchange policy lists that client
     * (see {@link org.apereo.cas.support.oauth.services.RegisteredServiceOAuthTokenExchangePolicy#isSubjectClientAllowed(String)}).
     * Anyone holding a token issued to another client could otherwise turn it into a token of their own.
     *
     * @param registeredService        the requesting registered service
     * @param subjectRegisteredService the registered service the subject token was issued to
     */
    protected void verifySubjectClient(final OAuthRegisteredService registeredService, final OAuthRegisteredService subjectRegisteredService) {
        val subjectClientId = subjectRegisteredService.getClientId();
        val tokenExchangePolicy = registeredService.getTokenExchangePolicy();
        if (!Objects.equals(subjectClientId, registeredService.getClientId())
            && (tokenExchangePolicy == null || !tokenExchangePolicy.isSubjectClientAllowed(subjectClientId))) {
            throw new IllegalArgumentException("Client %s may not exchange tokens issued to client %s"
                .formatted(registeredService.getClientId(), subjectClientId));
        }
    }

    /**
     * Whether the token type can be issued to the client. A token exchange issues access tokens, as identifiers or as JWTs,
     * and refresh tokens to applications that are given refresh tokens and may use the refresh token grant; a device
     * secret is never issued by a token exchange.
     *
     * @param tokenType         the requested token type
     * @param registeredService the requesting registered service
     * @return true/false
     */
    protected boolean isIssuableTokenType(final OAuth20TokenExchangeTypes tokenType, final OAuthRegisteredService registeredService) {
        return switch (tokenType) {
            case ACCESS_TOKEN, JWT -> true;
            case REFRESH_TOKEN -> registeredService.isGenerateRefreshToken()
                && isGrantTypeSupportedBy(registeredService, OAuth20GrantTypes.REFRESH_TOKEN.getType());
            default -> false;
        };
    }

    /**
     * Verify the requesting client may exchange a refresh token. A refresh token is a subject token only for the client
     * it was issued to, and only when that client's token exchange policy allows it
     * (see {@link org.apereo.cas.support.oauth.services.RegisteredServiceOAuthTokenExchangePolicy#allowsRefreshTokenSubject()}).
     * Refresh tokens are kept by their client and presented to CAS only, so the subject clients a policy lists do not
     * extend to them. A public client may not exchange its refresh tokens at all: they rotate on every refresh (RFC 9700,
     * section 4.14.2), and an exchange would leave the token it presents valid, so a stolen one could be replayed here.
     *
     * @param registeredService        the requesting registered service
     * @param subjectRegisteredService the registered service the refresh token was issued to
     */
    protected void verifyRefreshTokenSubject(final OAuthRegisteredService registeredService,
                                             final OAuthRegisteredService subjectRegisteredService) {
        val tokenExchangePolicy = registeredService.getTokenExchangePolicy();
        if (tokenExchangePolicy == null || !tokenExchangePolicy.allowsRefreshTokenSubject()) {
            throw new IllegalArgumentException("Token exchange policy of client %s does not allow refresh tokens as subject tokens"
                .formatted(registeredService.getClientId()));
        }
        if (OAuth20Utils.isPublicClient(registeredService)) {
            throw new IllegalArgumentException("Public client %s cannot exchange refresh tokens, which rotate on every refresh"
                .formatted(registeredService.getClientId()));
        }
        if (!Objects.equals(registeredService.getClientId(), subjectRegisteredService.getClientId())) {
            throw new IllegalArgumentException("Client %s cannot exchange a refresh token issued to client %s"
                .formatted(registeredService.getClientId(), subjectRegisteredService.getClientId()));
        }
    }

    /**
     * Verify the requesting client may act with the actor token. A client acts with its own tokens; with tokens issued to
     * another client only when its token exchange policy lists that client
     * (see {@link org.apereo.cas.support.oauth.services.RegisteredServiceOAuthTokenExchangePolicy#isActorClientAllowed(String)}).
     * The exchanged token would otherwise name any party whose token the client holds as its actor.
     *
     * @param registeredService the requesting registered service
     * @param actorClientId     the client the actor token was issued to
     */
    protected void verifyActorClient(final OAuthRegisteredService registeredService, final String actorClientId) {
        val tokenExchangePolicy = registeredService.getTokenExchangePolicy();
        if (!Objects.equals(actorClientId, registeredService.getClientId())
            && (tokenExchangePolicy == null || !tokenExchangePolicy.isActorClientAllowed(actorClientId))) {
            throw new IllegalArgumentException("Client %s may not act with tokens issued to client %s"
                .formatted(registeredService.getClientId(), actorClientId));
        }
    }

    /**
     * Whether the audience names a registered application, by its client id. Without allowed audiences in the token
     * exchange policy, a token is only exchanged for such an audience.
     *
     * @param audience the requested audience
     * @return true/false
     */
    protected boolean isRegisteredAudience(final String audience) {
        return OAuth20Utils.getRegisteredOAuthServiceByClientId(getConfigurationContext().getObject().getServicesManager(), audience) != null;
    }

    /**
     * Verify the request proves possession of the key or certificate the subject or actor token is bound to. A DPoP-bound
     * or certificate-bound token is of use only along with its proof (RFC 9449, RFC 8705), at the token exchange as
     * anywhere else.
     *
     * @param token       the subject or actor token
     * @param userProfile the authenticated client profile
     * @throws Exception the exception
     */
    protected void verifyTokenBinding(final OAuth20Token token, final OAuth20UserProfile userProfile) throws Exception {
        verifyBoundProofOfPossessionKey(token, OAuth20Constants.DPOP_CONFIRMATION, userProfile);
        val boundCertificate = token.getAuthentication() == null
            ? Optional.<String>empty()
            : OAuth20Utils.getBoundCertificateThumbprint(token);
        if (boundCertificate.isPresent() && !Objects.equals(boundCertificate.get(),
            Objects.toString(userProfile.getAttribute(OAuth20Constants.X509_CERTIFICATE_DIGEST), null))) {
            throw new CertificateBoundAccessTokenRequiredException("The token is bound to a certificate the request does not present");
        }
    }

    /**
     * Resolve the client the actor token was issued to (RFC 8693, section 2.1: the actor token is validated like the
     * subject token). An access token, as its identifier or as the JWT CAS issued for it, is resolved as the subject
     * token is (see {@link OAuth20Utils#resolveAccessToken}), and the request must prove possession of what it is bound to.
     * Other actor token types are left to the extractor, which refuses those it does not support. What is resolved is kept
     * for the extractor (see {@link OAuth20TokenExchangeResolution}).
     *
     * @param request        the request
     * @param actorTokenType the actor token type
     * @param actorToken     the actor token
     * @param userProfile    the authenticated client profile
     * @return the client the actor token was issued to, if this validator resolves the type
     * @throws Throwable the throwable
     */
    protected Optional<String> extractActorClientId(final HttpServletRequest request, final OAuth20TokenExchangeTypes actorTokenType,
                                                    final String actorToken, final OAuth20UserProfile userProfile)
            throws Throwable {
        val configurationContext = getConfigurationContext().getObject();
        return switch (actorTokenType) {
            case ACCESS_TOKEN, JWT -> {
                val accessToken = OAuth20TokenExchangeResolution.of(request).accessToken(configurationContext.getTicketRegistry(),
                    configurationContext.getAccessTokenJwtBuilder(), actorToken);
                verifyTokenBinding(accessToken, userProfile);
                yield Optional.of(accessToken.getClientId());
            }
            default -> Optional.empty();
        };
    }

    /**
     * Locate the registered service that owns the subject token. An access token, as its identifier or as the JWT CAS
     * issued for it, belongs to the client it was issued to; a JWT is verified with the keys of that client, and one
     * that cannot be verified or names no access token is refused
     * (see {@link OAuth20Utils#resolveAccessToken}). A refresh token, which a client may exchange only when its policy
     * allows it, belongs to the client it was issued to (see {@link OAuth20Utils#resolveRefreshToken}). The request must
     * prove possession of what the token is bound to (see {@link #verifyTokenBinding(OAuth20Token, OAuth20UserProfile)}).
     * What is resolved is kept for the extractor (see {@link OAuth20TokenExchangeResolution}). A token of a trusted
     * issuer outside CAS (see {@link #findOutsideIssuer(String, String)}) is verified
     * (see {@link #verifyOutsideSubjectToken}) and belongs to the requesting client, whose policy must list the issuer.
     *
     * @param request          the request
     * @param subjectTokenType the subject token type
     * @param subjectToken     the subject token
     * @param userProfile      the authenticated client profile
     * @return the registered service
     * @throws Throwable the throwable
     */
    protected @Nullable OAuthRegisteredService extractRegisteredService(final HttpServletRequest request,
                                                                        final String subjectTokenType,
                                                                        final String subjectToken,
                                                                        final OAuth20UserProfile userProfile)
            throws Throwable {
        val configurationContext = getConfigurationContext().getObject();
        val resolution = OAuth20TokenExchangeResolution.of(request);
        val outsideIssuer = findOutsideIssuer(subjectTokenType, subjectToken);
        if (outsideIssuer.isPresent()) {
            val clientId = Objects.requireNonNullElseGet(OAuth20Utils.getClientIdFromAuthenticatedProfile(userProfile), userProfile::getId);
            val registeredService = Objects.requireNonNull(resolution.registeredService(configurationContext.getServicesManager(), clientId),
                () -> "Client %s is not registered".formatted(clientId));
            verifyOutsideSubjectToken(request, registeredService, outsideIssuer.get(), OAuth20TokenExchangeTypes.from(subjectTokenType),
                subjectToken, userProfile);
            return registeredService;
        }
        return switch (OAuth20TokenExchangeTypes.from(subjectTokenType)) {
            case ACCESS_TOKEN, JWT -> {
                val accessToken = resolution.accessToken(configurationContext.getTicketRegistry(),
                    configurationContext.getAccessTokenJwtBuilder(), subjectToken);
                verifyTokenBinding(accessToken, userProfile);
                yield resolution.registeredService(configurationContext.getServicesManager(), accessToken.getClientId());
            }
            case REFRESH_TOKEN -> {
                val refreshToken = resolution.refreshToken(configurationContext.getTicketRegistry(),
                    configurationContext.getAccessTokenJwtBuilder(), subjectToken);
                verifyTokenBinding(refreshToken, userProfile);
                yield resolution.registeredService(configurationContext.getServicesManager(), refreshToken.getClientId());
            }
            default -> throw new IllegalArgumentException("Subject token type %s is not supported".formatted(subjectTokenType));
        };
    }

    @Override
    protected OAuth20GrantTypes getGrantType() {
        return OAuth20GrantTypes.TOKEN_EXCHANGE;
    }
}
