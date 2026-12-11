package org.apereo.cas.oidc.token;

import module java.base;
import org.apereo.cas.authentication.PrincipalException;
import org.apereo.cas.oidc.OidcConfigurationContext;
import org.apereo.cas.oidc.web.OidcAccessTokenResponseGenerator;
import org.apereo.cas.services.OidcRegisteredService;
import org.apereo.cas.services.RegisteredServiceAccessStrategyUtils;
import org.apereo.cas.services.UnauthorizedServiceException;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.support.oauth.profile.OAuth20UserProfile;
import org.apereo.cas.support.oauth.services.RegisteredServiceOAuthResourceMatcher;
import org.apereo.cas.support.oauth.trust.OAuth20TrustedIssuers;
import org.apereo.cas.support.oauth.util.OAuth20Utils;
import org.apereo.cas.support.oauth.validator.token.OAuth20AccessDeniedException;
import org.apereo.cas.support.oauth.validator.token.OAuth20InvalidClientException;
import org.apereo.cas.support.oauth.web.response.accesstoken.ext.AccessTokenRequestContext;
import org.apereo.cas.support.oauth.web.response.accesstoken.ext.AccessTokenTokenExchangeGrantRequestExtractor;
import org.apereo.cas.support.oauth.web.response.accesstoken.ext.BaseAccessTokenGrantRequestExtractor;
import org.apereo.cas.ticket.ExpirationPolicy;
import org.apereo.cas.ticket.TransientSessionTicket;
import org.apereo.cas.ticket.TransientSessionTicketFactory;
import org.apereo.cas.ticket.expiration.FixedInstantExpirationPolicy;
import org.apereo.cas.token.JwtBuilder;
import org.apereo.cas.util.DigestUtils;
import org.apereo.cas.util.concurrent.CasReentrantLock;
import org.apereo.cas.util.function.FunctionUtils;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jwt.JWTClaimsSet;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.springframework.beans.factory.ObjectProvider;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Redeems an Identity Assertion JWT Authorization Grant (ID-JAG) that a trusted identity provider issued for this
 * server, presented with the JWT bearer grant (OAuth Identity Assertion Authorization Grant, draft 06, section 4.4;
 * RFC 7523, section 2.1). The client always authenticates, a public client only along with a grant bound to its
 * request, and its token exchange policy must list the issuer, which
 * CAS settings trust. The subject of the grant names the user, as
 * {@link AccessTokenTokenExchangeGrantRequestExtractor#buildOutsideSubjectProfile} resolves it, and none of its other
 * claims are carried over; the access strategy of the client is enforced for that user, who never signed in to CAS;
 * the access token is issued for the scopes the grant names, without the privileged scopes the client is not
 * registered with, as for its own assertions, and for the resources it names that the client may ask for, without a
 * refresh token, nor an ID token, as CAS issues ID tokens only within its own single sign-on sessions. Each grant is
 * redeemed once (section 4.4.4), so the client asks its identity provider for a new grant when it needs a new token.
 * A grant that fails verification or was redeemed before is refused with {@code invalid_grant}; a public client
 * presenting a grant not bound to its request with {@code invalid_client} (section 4.4); a valid grant for a user the
 * access strategy refuses, or naming no resource the client may ask for, with {@code access_denied} (sections 4.4.1 and
 * 4.4.3).
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
public class OidcAccessTokenIdJagGrantRequestExtractor extends BaseAccessTokenGrantRequestExtractor<OidcConfigurationContext> {
    private static final String CLAIM_RESOURCE = "resource";

    private static final int REDEMPTION_LOCK_STRIPES = 64;

    private static final List<CasReentrantLock> REDEMPTION_LOCKS =
        Stream.generate(CasReentrantLock::new).limit(REDEMPTION_LOCK_STRIPES).toList();

    public OidcAccessTokenIdJagGrantRequestExtractor(final ObjectProvider<OidcConfigurationContext> configurationContext) {
        super(configurationContext);
    }

    /**
     * Whether the assertion is an Identity Assertion JWT Authorization Grant, by its {@code typ} header (section 3.1).
     *
     * @param assertion the assertion
     * @return true/false
     */
    public static boolean isIdJagAssertion(final String assertion) {
        try {
            val type = JwtBuilder.parseHeader(assertion).getType();
            return type != null && Strings.CI.equals(type.getType(), OidcAccessTokenResponseGenerator.ID_JAG_MEDIA_TYPE);
        } catch (final Exception e) {
            LOGGER.trace("Assertion is not a JWT: [{}]", e.getMessage());
            return false;
        }
    }

    /**
     * Extract the request. The grant must be issued by a trusted issuer the client's token exchange policy lists, be
     * signed with its keys, of the type of identity assertion grants, unexpired, identified ({@code jti}) and dated
     * ({@code iat}, section 3.1), not redeemed before, for this server alone ({@code aud} is its issuer, section 4.4.1),
     * for the authenticated client ({@code client_id}), and for no actor. A grant bound to a key or certificate needs the
     * request to prove possession of it (section 9.11). Once the user passes the access strategy of the client, the
     * grant is recorded as redeemed.
     *
     * @param request  the request
     * @param response the response
     * @return the access token request context
     * @throws Throwable the throwable
     */
    @Override
    protected AccessTokenRequestContext extractRequest(final HttpServletRequest request, final HttpServletResponse response) throws Throwable {
        val configurationContext = getConfigurationContext().getObject();
        val assertion = configurationContext.getRequestParameterResolver().resolveRequestParameter(request, OAuth20Constants.ASSERTION)
            .orElseThrow(() -> new IllegalArgumentException("Assertion cannot be undefined"));
        val userProfile = extractUserProfile(request, response)
            .orElseThrow(() -> new IllegalArgumentException("An identity assertion grant is redeemed by an authenticated client"));
        val clientId = Objects.requireNonNullElseGet(OAuth20Utils.getClientIdFromAuthenticatedProfile(userProfile), userProfile::getId);
        val registeredService = OAuth20Utils.getRegisteredOAuthServiceByClientId(
            configurationContext.getServicesManager(), clientId, OidcRegisteredService.class);
        RegisteredServiceAccessStrategyUtils.ensureServiceAccessIsAllowed(registeredService);

        val trustedIssuers = configurationContext.getTrustedIssuers();
        val issuer = trustedIssuers.findIssuer(assertion)
            .orElseThrow(() -> new IllegalArgumentException("Identity assertion grant is not issued by a trusted issuer"));
        val tokenExchangePolicy = registeredService.getTokenExchangePolicy();
        if (tokenExchangePolicy == null || !tokenExchangePolicy.isSubjectIssuerAllowed(issuer)) {
            throw new IllegalArgumentException("Client %s may not redeem identity assertion grants of issuer %s".formatted(clientId, issuer));
        }
        val claims = trustedIssuers.verify(assertion, Set.of(new JOSEObjectType(OidcAccessTokenResponseGenerator.ID_JAG_MEDIA_TYPE)));
        val ownIssuer = configurationContext.getIssuerService().determineIssuer(Optional.of(registeredService));
        if (!Objects.equals(claims.getAudience(), List.of(ownIssuer))) {
            throw new IllegalArgumentException("Identity assertion grant is not issued for this server");
        }
        if (!Objects.equals(claims.getStringClaim(OAuth20Constants.CLIENT_ID), clientId)) {
            throw new IllegalArgumentException("Identity assertion grant is not issued for client " + clientId);
        }
        if (claims.getClaim(OAuth20Constants.CLAIM_ACT) != null) {
            throw new IllegalArgumentException("Identity assertion grant names an actor");
        }
        if (StringUtils.isBlank(claims.getJWTID()) || claims.getIssueTime() == null) {
            throw new IllegalArgumentException("Identity assertion grant must name its identifier and issue time");
        }
        verifyConfirmation(request, claims, userProfile, registeredService);
        val resources = extractResources(claims, registeredService);
        val scopes = OAuth20Utils.withoutUnregisteredPrivilegedScopes(registeredService,
            Optional.ofNullable(claims.getStringClaim(OAuth20Constants.SCOPE))
                .map(value -> new LinkedHashSet<>(List.of(StringUtils.split(value, ' '))))
                .orElseGet(LinkedHashSet::new));

        val profile = AccessTokenTokenExchangeGrantRequestExtractor.buildOutsideSubjectProfile(configurationContext, claims);
        profile.addAttribute(OAuth20Constants.CLIENT_ID, clientId);
        val service = configurationContext.getAuthenticationBuilder().buildService(registeredService, request, false);
        val authentication = configurationContext.getAuthenticationBuilder().build(profile, registeredService, request, service);
        try {
            AccessTokenTokenExchangeGrantRequestExtractor.verifyOutsideSubjectAccess(configurationContext, service, registeredService, authentication);
        } catch (final PrincipalException | UnauthorizedServiceException e) {
            throw new OAuth20AccessDeniedException(e.getMessage());
        }
        if (!recordRedemption(getRedemptionTicketId(issuer, claims.getJWTID()), claims)) {
            throw new IllegalArgumentException("Identity assertion grant %s of issuer %s is already redeemed".formatted(claims.getJWTID(), issuer));
        }
        return AccessTokenRequestContext.builder()
            .scopes(scopes)
            .resources(resources)
            .service(service)
            .authentication(authentication)
            .registeredService(registeredService)
            .grantType(getGrantType())
            .subjectTokenIssuer(issuer)
            .generateRefreshToken(false)
            .build();
    }

    /**
     * Verify the request proves possession of what the grant is bound to (section 9.11): the DPoP key whose thumbprint
     * {@code jkt} names, or the client certificate whose thumbprint {@code x5t#S256} names (see
     * {@link OAuth20Utils#isConfirmationProven}); a grant bound by another method cannot be redeemed here. A public
     * client proves nothing about itself, so it redeems only a grant bound to its request: a request with neither
     * client authentication nor a sender-constrained grant is refused with {@code invalid_client} (section 4.4).
     *
     * @param request           the request
     * @param claims            the verified claims of the grant
     * @param userProfile       the authenticated client profile
     * @param registeredService the client
     * @throws Exception the exception
     */
    protected void verifyConfirmation(final HttpServletRequest request, final JWTClaimsSet claims,
                                      final OAuth20UserProfile userProfile, final OidcRegisteredService registeredService)
            throws Exception {
        val confirmation = claims.getJSONObjectClaim(OAuth20Constants.CLAIM_CONFIRMATION);
        val dpopConfirmation = Optional.ofNullable(request.getAttribute(OAuth20Constants.DPOP_CONFIRMATION))
            .orElseGet(() -> userProfile.getAttribute(OAuth20Constants.DPOP_CONFIRMATION));
        if (!OAuth20Utils.isConfirmationProven(confirmation, dpopConfirmation, userProfile.getAttribute(OAuth20Constants.X509_CERTIFICATE_DIGEST))) {
            throw new IllegalArgumentException("Identity assertion grant is bound to a key or certificate the request does not prove possession of");
        }
        if (OAuth20Utils.isPublicClient(registeredService) && (confirmation == null || confirmation.isEmpty())) {
            throw new OAuth20InvalidClientException("Public client %s may only redeem identity assertion grants bound to its request"
                .formatted(registeredService.getClientId()));
        }
    }

    /**
     * The resources the grant names (section 4.4.1): each must be an absolute URI without a fragment, else the grant is
     * refused with {@code invalid_grant}. The resources the client may ask for are the local policy that decides which
     * are acceptable: when the client lists them, the access token is issued for those of them the grant names, and a
     * grant naming none of them is refused with {@code access_denied}.
     *
     * @param claims            the verified claims of the grant
     * @param registeredService the client
     * @return the resources
     * @throws Exception the exception
     */
    protected Set<String> extractResources(final JWTClaimsSet claims, final OidcRegisteredService registeredService) throws Exception {
        val claim = claims.getClaim(CLAIM_RESOURCE);
        val resources = claim == null
            ? new LinkedHashSet<String>()
            : new LinkedHashSet<>(claim instanceof final String resource ? List.of(resource) : claims.getStringListClaim(CLAIM_RESOURCE));
        if (!resources.stream().allMatch(RegisteredServiceOAuthResourceMatcher::isValidResource)) {
            throw new IllegalArgumentException("Identity assertion grant names a resource that is not an absolute URI without a fragment");
        }
        if (resources.isEmpty() || registeredService.getAllowedResources().isEmpty()) {
            return resources;
        }
        val allowedResources = getConfigurationContext().getObject().getRequestParameterResolver().resolveAllowedResources(registeredService);
        val acceptedResources = resources
            .stream()
            .filter(resource -> RegisteredServiceOAuthResourceMatcher.isResourceAllowed(allowedResources, resource))
            .collect(Collectors.toCollection(LinkedHashSet::new));
        if (acceptedResources.isEmpty()) {
            throw new OAuth20AccessDeniedException("Identity assertion grant names no resource client %s may ask for"
                .formatted(registeredService.getClientId()));
        }
        return acceptedResources;
    }

    /**
     * The identifier of the record of a redeemed grant, a digest of its issuer and identifier, so that identifiers of
     * different issuers never collide.
     *
     * @param issuer the issuer of the grant
     * @param jwtId  the identifier of the grant
     * @return the record identifier
     */
    protected static String getRedemptionTicketId(final String issuer, final String jwtId) {
        return TransientSessionTicketFactory.normalizeTicketId(
            DigestUtils.sha256(OAuth20Constants.GRANT_PROFILE_ID_JAG + ' ' + issuer + ' ' + jwtId));
    }

    /**
     * Record the grant as redeemed, unless it was redeemed before, until it expires, plus the clock skew its expiration is
     * verified with, after which it is refused as expired. Checking and recording is a single step on this node, under a
     * lock striped by the record; nodes that share the ticket registry may still each accept the same grant once at the
     * very same moment. The record is kept even if no access token is issued afterwards. It names no service, so it is
     * never counted among the tickets of an application. A stateless ticket registry keeps no record, so a grant may be
     * redeemed again until it expires.
     *
     * @param redemptionId the record identifier
     * @param claims       the verified claims of the grant
     * @return true when the grant was not redeemed before
     */
    protected boolean recordRedemption(final String redemptionId, final JWTClaimsSet claims) {
        return REDEMPTION_LOCKS.get(Math.floorMod(redemptionId.hashCode(), REDEMPTION_LOCKS.size())).execute(() -> {
            val configurationContext = getConfigurationContext().getObject();
            if (configurationContext.getTicketRegistry().getTicket(redemptionId) != null) {
                return false;
            }
            val properties = new HashMap<String, Serializable>();
            properties.put(ExpirationPolicy.class.getName(), new FixedInstantExpirationPolicy(
                claims.getExpirationTime().toInstant().plus(OAuth20TrustedIssuers.MAXIMUM_CLOCK_SKEW)));
            val factory = (TransientSessionTicketFactory) configurationContext.getTicketFactory().get(TransientSessionTicket.class);
            FunctionUtils.doUnchecked(_ -> configurationContext.getTicketRegistry().addTicket(factory.create(redemptionId, properties)));
            LOGGER.debug("Recorded identity assertion grant [{}] as redeemed", claims.getJWTID());
            return true;
        });
    }

    @Override
    public boolean supports(final HttpServletRequest request) {
        val requestParameterResolver = getConfigurationContext().getObject().getRequestParameterResolver();
        val grantType = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.GRANT_TYPE).orElse(StringUtils.EMPTY);
        val assertion = requestParameterResolver.resolveRequestParameter(request, OAuth20Constants.ASSERTION).orElse(StringUtils.EMPTY);
        return OAuth20Utils.isGrantType(grantType, getGrantType()) && isIdJagAssertion(assertion);
    }

    @Override
    public boolean requestMustBeAuthenticated() {
        return true;
    }

    @Override
    public OAuth20GrantTypes getGrantType() {
        return OAuth20GrantTypes.JWT_BEARER;
    }

    @Override
    public OAuth20ResponseTypes getResponseType() {
        return OAuth20ResponseTypes.NONE;
    }
}
