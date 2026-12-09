package org.apereo.cas.support.oauth.web.response.accesstoken.ext;

import module java.base;
import org.apereo.cas.audit.AuditableContext;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.authentication.DefaultAuthenticationBuilder;
import org.apereo.cas.authentication.credential.BasicIdentifiableCredential;
import org.apereo.cas.authentication.principal.NullPrincipal;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.support.oauth.OAuth20TokenExchangeTypes;
import org.apereo.cas.support.oauth.profile.DefaultOAuth20UserProfile;
import org.apereo.cas.support.oauth.profile.OAuth20UserProfile;
import org.apereo.cas.support.oauth.services.OAuthRegisteredService;
import org.apereo.cas.support.oauth.util.OAuth20Utils;
import org.apereo.cas.support.oauth.validator.token.OAuth20InvalidRequestException;
import org.apereo.cas.support.oauth.validator.token.OAuth20TokenExchangeResolution;
import org.apereo.cas.support.oauth.web.endpoints.OAuth20ConfigurationContext;
import org.apereo.cas.ticket.OAuth20Token;
import org.apereo.cas.ticket.Ticket;
import org.apereo.cas.ticket.accesstoken.OAuth20AccessToken;
import org.apereo.cas.ticket.accesstoken.OAuth20AccessTokenFactory;
import org.apereo.cas.ticket.expiration.FixedInstantExpirationPolicy;
import org.apereo.cas.util.function.FunctionUtils;
import com.nimbusds.jwt.JWTClaimsSet;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link AccessTokenTokenExchangeGrantRequestExtractor}.
 *
 * @author Misagh Moayyed
 * @since 7.1.0
 */
@Slf4j
public class AccessTokenTokenExchangeGrantRequestExtractor<T extends OAuth20ConfigurationContext> extends BaseAccessTokenGrantRequestExtractor<T> {
    public AccessTokenTokenExchangeGrantRequestExtractor(final ObjectProvider<T> configurationContext) {
        super(configurationContext);
    }

    @Override
    public boolean supports(final HttpServletRequest request) {
        val grantType = getConfigurationContext().getObject().getRequestParameterResolver()
            .resolveRequestParameter(request, OAuth20Constants.GRANT_TYPE).orElse(StringUtils.EMPTY);
        return OAuth20Utils.isGrantType(grantType, getGrantType());
    }

    @Override
    public OAuth20GrantTypes getGrantType() {
        return OAuth20GrantTypes.TOKEN_EXCHANGE;
    }

    @Override
    public OAuth20ResponseTypes getResponseType() {
        return OAuth20ResponseTypes.NONE;
    }

    /**
     * Extract the token exchange request, reusing what the validator resolved for it; the resolution ends with the
     * extraction (see {@link OAuth20TokenExchangeResolution}). An Identity Assertion JWT Authorization Grant (ID-JAG) is
     * issued for another authorization server: its audience alone is its target, and its scopes are that server's, so
     * they are taken as requested, neither within the scopes this server supports nor within those of the subject token,
     * and read as the request carries them, without decoding them again.
     *
     * @param request  the request
     * @param response the response
     * @return the access token request context
     * @throws Throwable the throwable
     */
    @Override
    protected AccessTokenRequestContext extractRequest(final HttpServletRequest request, final HttpServletResponse response) throws Throwable {
        try {
            return extractTokenExchangeRequest(request, response);
        } finally {
            OAuth20TokenExchangeResolution.end(request);
        }
    }

    private AccessTokenRequestContext extractTokenExchangeRequest(final HttpServletRequest request, final HttpServletResponse response)
            throws Throwable {
        val configurationContext = getConfigurationContext().getObject();

        val requestParameterResolver = configurationContext.getRequestParameterResolver();
        val userProfile = extractUserProfile(request, response)
            .orElseThrow(() -> new IllegalArgumentException("Authenticated client profile cannot be determined"));
        val requestingClientId = getRequestingClientId(userProfile);
        val requestingRegisteredService = OAuth20TokenExchangeResolution.of(request)
            .registeredService(configurationContext.getServicesManager(), requestingClientId);

        val requestedTokenType = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.REQUESTED_TOKEN_TYPE)
            .orElseGet(OAuth20TokenExchangeTypes.ACCESS_TOKEN::getType);
        val subjectTokenType = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.SUBJECT_TOKEN_TYPE)
            .map(OAuth20TokenExchangeTypes::from)
            .orElseThrow(() -> new IllegalArgumentException("Subject token type cannot be undefined"));
        val identityAssertionGrant = OAuth20TokenExchangeTypes.from(requestedTokenType) == OAuth20TokenExchangeTypes.ID_JAG;
        val requestedScopes = identityAssertionGrant
            ? Optional.ofNullable(request.getParameter(OAuth20Constants.SCOPE))
                .map(value -> new LinkedHashSet<>(List.of(StringUtils.split(value, ' '))))
                .orElseGet(LinkedHashSet::new)
            : requestParameterResolver.resolveRequestScopes(request);
        val resources = requestParameterResolver.resolveRequestedResources(request);
        val targets = new LinkedHashSet<>(requestParameterResolver.resolveRequestedAudience(request));
        if (!identityAssertionGrant) {
            targets.addAll(resources);
        }

        val extractedRequest = extractSubjectTokenExchangeRequest(request, response);
        val scopes = !identityAssertionGrant && extractedRequest.token() instanceof final OAuth20Token token
            ? extractRequestedScopesByToken(requestedScopes, token, request)
            : requestedScopes;
        val subjectClientId = Optional.ofNullable(extractedRequest.registeredService()).map(OAuthRegisteredService::getClientId);
        val exchangeService = requestingRegisteredService == null || subjectClientId.filter(requestingClientId::equals).isPresent()
            ? extractedRequest.service()
            : configurationContext.getAuthenticationBuilder().buildService(requestingRegisteredService, request, false);
        val requesterBoundRequest = new TokenExchangeRequest(extractedRequest.token(), exchangeService,
            requestingRegisteredService, extractedRequest.authentication(), extractedRequest.ticketGrantingTicket(),
            extractedRequest.subjectTokenIssuer());
        val resourceService = resources.stream()
            .findFirst()
            .map(res -> {
                val service = configurationContext.getWebApplicationServiceServiceFactory().createService(res);
                service.getAttributes().put(OAuth20Constants.CLIENT_ID, List.of(requestingClientId));
                return service;
            })
            .orElse(null);

        return AccessTokenRequestContext
            .builder()
            .scopes(scopes)
            .grantType(getGrantType())
            .subjectTokenType(subjectTokenType)
            .requestedTokenType(OAuth20TokenExchangeTypes.from(requestedTokenType))
            .subjectToken(extractedRequest.token())
            .subjectTokenIssuer(extractedRequest.subjectTokenIssuer())
            .tokenExchangeResource(resourceService)
            .tokenExchangeTargets(targets)
            .resources(resources)
            .service(exchangeService)
            .registeredService(requestingRegisteredService)
            .authentication(extractedRequest.authentication())
            .ticketGrantingTicket(extractedRequest.ticketGrantingTicket())
            .actorToken(getActorTokenAuthentication(request, response, requesterBoundRequest))
            .build();
    }

    /**
     * Extract the token exchange request from the subject token. An access token, as its identifier or as the JWT CAS
     * issued for it, is the subject; see {@link OAuth20Utils#resolveAccessToken}. So is a refresh token, which the
     * validator accepts only from the client it was issued to; see {@link OAuth20Utils#resolveRefreshToken}. The
     * exchanged token stays within the single sign-on session of the subject token, so that it ends with that session. It
     * is issued for the service of the subject token when the requesting client exchanges its own token, and otherwise
     * for a service of the requesting client, as the tokens of other grants are, rather than for the service of another
     * client. A token the validator accepted from a trusted issuer outside CAS is the subject as
     * {@link #extractOutsideSubjectTokenExchangeRequest} builds it.
     *
     * @param request  the request
     * @param response the response
     * @return the token exchange request
     * @throws Throwable the throwable
     */
    protected TokenExchangeRequest extractSubjectTokenExchangeRequest(final HttpServletRequest request, final HttpServletResponse response) throws Throwable {
        val configurationContext = getConfigurationContext().getObject();
        val requestParameterResolver = configurationContext.getRequestParameterResolver();
        val subjectTokenType = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.SUBJECT_TOKEN_TYPE)
            .map(OAuth20TokenExchangeTypes::from)
            .orElseThrow();

        val subjectToken = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.SUBJECT_TOKEN)
            .orElseThrow(() -> new IllegalArgumentException("Subject token cannot be undefined"));
        val resolution = OAuth20TokenExchangeResolution.of(request);
        val outsideClaims = findOutsideSubjectClaims(request, subjectToken);
        if (outsideClaims.isPresent()) {
            return extractOutsideSubjectTokenExchangeRequest(request, response, outsideClaims.get());
        }
        return switch (subjectTokenType) {
            case ACCESS_TOKEN, JWT -> {
                val token = resolution.accessToken(configurationContext.getTicketRegistry(),
                    configurationContext.getAccessTokenJwtBuilder(), subjectToken);
                val registeredService = resolution.registeredService(configurationContext.getServicesManager(), token.getClientId());
                yield new TokenExchangeRequest(token, token.getService(), registeredService,
                    token.getAuthentication(), token.getTicketGrantingTicket());
            }
            case REFRESH_TOKEN -> {
                val token = resolution.refreshToken(configurationContext.getTicketRegistry(),
                    configurationContext.getAccessTokenJwtBuilder(), subjectToken);
                val registeredService = resolution.registeredService(configurationContext.getServicesManager(), token.getClientId());
                yield new TokenExchangeRequest(token, token.getService(), registeredService,
                    token.getAuthentication(), token.getTicketGrantingTicket());
            }
            default -> throw new IllegalArgumentException("Subject token type %s is not supported".formatted(subjectTokenType));
        };
    }

    /**
     * The verified claims of the subject token, when the validator accepted it as a token of a trusted issuer outside
     * CAS (see {@link OAuth20TokenExchangeResolution#OUTSIDE_SUBJECT_CLAIMS}).
     *
     * @param request      the request
     * @param subjectToken the subject token
     * @return the verified claims
     * @throws Throwable the throwable
     */
    protected Optional<JWTClaimsSet> findOutsideSubjectClaims(final HttpServletRequest request, final String subjectToken) throws Throwable {
        return Optional.ofNullable(OAuth20TokenExchangeResolution.of(request)
            .<JWTClaimsSet>resolve(OAuth20TokenExchangeResolution.OUTSIDE_SUBJECT_CLAIMS, subjectToken, () -> null));
    }

    /**
     * Extract the token exchange request from a subject token of a trusted issuer outside CAS. Its subject names the
     * user (see {@link #buildOutsideSubjectProfile}). The subject token is an access token of the
     * requesting client for that user, never stored, that expires with the token of the issuer, so that the exchanged
     * token expires no later; there is no single sign-on session of CAS to stay within. The user never signed in to CAS,
     * so the access strategy of the application is enforced for them here (see {@link #verifyOutsideSubjectAccess}). It is granted the requested
     * scopes, without the privileged ones the application is not registered with, as the scopes of other grants are.
     *
     * @param request  the request
     * @param response the response
     * @param claims   the verified claims of the subject token
     * @return the token exchange request
     * @throws Throwable the throwable
     */
    protected TokenExchangeRequest extractOutsideSubjectTokenExchangeRequest(final HttpServletRequest request, final HttpServletResponse response,
                                                                             final JWTClaimsSet claims)
            throws Throwable {
        val configurationContext = getConfigurationContext().getObject();
        val requestingClientId = getRequestingClientId(extractUserProfile(request, response)
            .orElseThrow(() -> new IllegalArgumentException("Authenticated client profile cannot be determined")));
        val registeredService = Objects.requireNonNull(OAuth20TokenExchangeResolution.of(request)
            .registeredService(configurationContext.getServicesManager(), requestingClientId));
        val profile = buildOutsideSubjectProfile(configurationContext, claims);
        val service = configurationContext.getAuthenticationBuilder().buildService(registeredService, request, false);
        val authentication = configurationContext.getAuthenticationBuilder().build(profile, registeredService, request, service);
        verifyOutsideSubjectAccess(configurationContext, service, registeredService, authentication);
        val accessTokenFactory = (OAuth20AccessTokenFactory) configurationContext.getTicketFactory().get(OAuth20AccessToken.class);
        val scopes = OAuth20Utils.withoutUnregisteredPrivilegedScopes(registeredService,
            configurationContext.getRequestParameterResolver().resolveRequestScopes(request));
        val accessToken = accessTokenFactory.create(service, authentication, scopes, requestingClientId,
            OAuth20ResponseTypes.NONE, OAuth20GrantTypes.TOKEN_EXCHANGE);
        accessToken.setExpirationPolicy(new FixedInstantExpirationPolicy(claims.getExpirationTime().toInstant()));
        return new TokenExchangeRequest(accessToken, service, registeredService, authentication, null, claims.getIssuer());
    }

    /**
     * Build the profile of the user a token of a trusted issuer outside CAS names by its subject. The subject is resolved
     * as a principal of CAS, as a credential naming that user would be, which gives the user the id and attributes CAS
     * knows them by; when no principal resolver knows the user, the subject names them, with no attributes. None of the
     * other claims of the token are carried over: the issuer is trusted to name the user, not to describe them.
     *
     * @param configurationContext the configuration context
     * @param claims               the verified claims of the token
     * @return the user profile
     * @throws Throwable the throwable
     */
    public static OAuth20UserProfile buildOutsideSubjectProfile(final OAuth20ConfigurationContext configurationContext,
                                                                final JWTClaimsSet claims)
            throws Throwable {
        val subject = claims.getSubject();
        if (StringUtils.isBlank(subject)) {
            throw new IllegalArgumentException("Token of issuer %s names no subject".formatted(claims.getIssuer()));
        }
        val principal = configurationContext.getPrincipalResolver().resolve(new BasicIdentifiableCredential(subject));
        val resolved = principal != null && !(principal instanceof NullPrincipal) && StringUtils.isNotBlank(principal.getId());
        val profile = new DefaultOAuth20UserProfile(resolved ? principal.getId() : subject, OAuth20UserProfile.COMMON_PROFILE_HANDLER_NAME);
        if (resolved) {
            profile.addAttributes(principal.getAttributes());
        }
        return profile;
    }

    /**
     * Enforce the access strategy of the application for a user a token of a trusted issuer outside CAS names. Users of
     * CAS tokens passed it when they signed in; this user did not sign in to CAS, so its rules on the user, such as
     * required or rejected attributes, would otherwise never apply.
     *
     * @param configurationContext the configuration context
     * @param service              the service
     * @param registeredService    the application
     * @param authentication       the authentication of the user
     * @throws Throwable when the access strategy refuses the user
     */
    public static void verifyOutsideSubjectAccess(final OAuth20ConfigurationContext configurationContext, final Service service,
                                                  final OAuthRegisteredService registeredService, final Authentication authentication)
            throws Throwable {
        val audit = AuditableContext.builder()
            .service(service)
            .authentication(authentication)
            .registeredService(registeredService)
            .build();
        configurationContext.getRegisteredServiceAccessStrategyEnforcer().execute(audit).throwExceptionIfNeeded();
    }

    /**
     * Get the authentication of the actor token, if one is presented. An actor token that is invalid, or that the token
     * exchange policy does not accept, refuses the exchange with {@code invalid_request} (RFC 8693, section 2.2.2):
     * issuing the token without the actor would turn the requested delegation into impersonation of the subject.
     *
     * @param request          the request
     * @param response         the response
     * @param extractedRequest the token exchange request
     * @return the actor authentication, or null when no actor token is presented
     * @throws Throwable the throwable
     */
    protected @Nullable Authentication getActorTokenAuthentication(final HttpServletRequest request, final HttpServletResponse response,
                                                                   final TokenExchangeRequest extractedRequest)
            throws Throwable {
        val configurationContext = getConfigurationContext().getObject();
        val actorToken = configurationContext.getRequestParameterResolver().resolveRequestParameter(request, OAuth20Constants.ACTOR_TOKEN);
        val actorTokenType = configurationContext.getRequestParameterResolver().resolveRequestParameter(request, OAuth20Constants.ACTOR_TOKEN_TYPE)
            .map(OAuth20TokenExchangeTypes::from);
        FunctionUtils.throwIf(actorToken.isPresent() && actorTokenType.isEmpty(),
            () -> new IllegalArgumentException("Actor token type cannot be undefined when actor token is provided"));
        if (actorToken.isPresent()) {
            val actorAuthentication = resolveActorTokenAuthentication(request, response, extractedRequest);
            val tokenExchangePolicy = extractedRequest.registeredService() != null ? extractedRequest.registeredService().getTokenExchangePolicy() : null;
            if (tokenExchangePolicy == null || tokenExchangePolicy.canSubjectTokenActAs(extractedRequest.authentication(),
                actorAuthentication, actorTokenType.map(OAuth20TokenExchangeTypes::getType).orElse(null))) {
                return actorAuthentication;
            }
            throw new OAuth20InvalidRequestException("Actor token is not allowed by the token exchange policy of client %s"
                .formatted(extractedRequest.registeredService().getClientId()));
        }
        return null;
    }

    private Authentication resolveActorTokenAuthentication(final HttpServletRequest request, final HttpServletResponse response,
                                                           final TokenExchangeRequest extractedRequest)
            throws Throwable {
        try {
            return extractActorTokenAuthentication(request, response, extractedRequest);
        } catch (final OAuth20InvalidRequestException e) {
            throw e;
        } catch (final Exception e) {
            throw new OAuth20InvalidRequestException("Actor token is invalid: %s".formatted(e.getMessage()), e);
        }
    }

    protected Authentication extractActorTokenAuthentication(final HttpServletRequest request, final HttpServletResponse response,
                                                             final TokenExchangeRequest extractedRequest)
            throws Throwable {
        val configurationContext = getConfigurationContext().getObject();
        val actorToken = configurationContext.getRequestParameterResolver()
            .resolveRequestParameter(request, OAuth20Constants.ACTOR_TOKEN).orElseThrow();
        val actorTokenType = configurationContext.getRequestParameterResolver()
            .resolveRequestParameter(request, OAuth20Constants.ACTOR_TOKEN_TYPE)
            .map(OAuth20TokenExchangeTypes::from)
            .orElseThrow();
        return buildActorTokenAuthentication(request, response, actorTokenType, actorToken);
    }

    /**
     * Build the actor authentication. An access token, as its identifier or as the JWT CAS issued for it, acts with the
     * authentication it was issued for, along with the client it was issued to, which the actor claim names; see
     * {@link OAuth20Utils#resolveAccessToken}. The attributes named by the user info claims the actor token was requested
     * with are left out: the token's authentication carries them as the client sent them in the {@code claims} request
     * parameter, so the client could otherwise give its actor the attributes the token exchange policy requires
     * (see {@link org.apereo.cas.support.oauth.services.RegisteredServiceOAuthTokenExchangePolicy#canSubjectTokenActAs}).
     *
     * @param request        the request
     * @param response       the response
     * @param actorTokenType the actor token type
     * @param actorToken     the actor token
     * @return the authentication
     * @throws Throwable the throwable
     */
    protected Authentication buildActorTokenAuthentication(final HttpServletRequest request, final HttpServletResponse response,
                                                           final OAuth20TokenExchangeTypes actorTokenType,
                                                           final String actorToken)
            throws Throwable {
        val configurationContext = getConfigurationContext().getObject();
        return switch (actorTokenType) {
            case ACCESS_TOKEN, JWT -> {
                val accessToken = OAuth20TokenExchangeResolution.of(request)
                    .accessToken(configurationContext.getTicketRegistry(), configurationContext.getAccessTokenJwtBuilder(), actorToken);
                val authentication = Objects.requireNonNull(accessToken.getAuthentication());
                val attributes = new LinkedHashMap<>(authentication.getAttributes());
                attributes.keySet().removeAll(OAuth20Utils.parseUserInfoRequestClaims(accessToken));
                yield DefaultAuthenticationBuilder.newInstance(authentication)
                    .setAttributes(attributes)
                    .addAttribute(OAuth20Constants.CLIENT_ID, accessToken.getClientId())
                    .build();
            }
            default -> throw new IllegalArgumentException("Actor token type %s is not supported".formatted(actorTokenType));
        };
    }

    protected String getRequestingClientId(final OAuth20UserProfile userProfile) {
        return Objects.requireNonNull(StringUtils.defaultIfBlank(
            OAuth20Utils.getClientIdFromAuthenticatedProfile(userProfile), userProfile.getId()));
    }

    /**
     * The subject of a token exchange: the token, the service and application it is exchanged for, the user and the
     * single sign-on session it belongs to, and the trusted issuer outside CAS that issued it, if any.
     *
     * @param token                the subject token
     * @param service              the service
     * @param registeredService    the registered service
     * @param authentication       the authentication
     * @param ticketGrantingTicket the single sign-on session
     * @param subjectTokenIssuer   the trusted issuer outside CAS of the subject token
     */
    public record TokenExchangeRequest(Serializable token, Service service,
        OAuthRegisteredService registeredService, Authentication authentication,
        @Nullable Ticket ticketGrantingTicket, @Nullable String subjectTokenIssuer) {

        public TokenExchangeRequest(final Serializable token, final Service service, final OAuthRegisteredService registeredService,
                                    final Authentication authentication, @Nullable final Ticket ticketGrantingTicket) {
            this(token, service, registeredService, authentication, ticketGrantingTicket, null);
        }
    }
}
