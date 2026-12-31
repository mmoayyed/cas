package org.apereo.cas.oidc.web;

import module java.base;
import org.apereo.cas.oidc.OidcConstants;
import org.apereo.cas.oidc.discovery.OidcServerDiscoverySettingsFactory;
import org.apereo.cas.oidc.issuer.OidcIssuerService;
import org.apereo.cas.oidc.ticket.OidcPushedAuthorizationRequest;
import org.apereo.cas.oidc.ticket.OidcPushedAuthorizationRequestFactory;
import org.apereo.cas.oidc.util.OidcRequestSupport;
import org.apereo.cas.services.OidcRegisteredService;
import org.apereo.cas.services.RegisteredService;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.services.OAuthRegisteredService;
import org.apereo.cas.support.oauth.validator.OAuth20ClientSecretValidator;
import org.apereo.cas.support.oauth.web.DefaultOAuth20RequestParameterResolver;
import org.apereo.cas.support.oauth.web.response.accesstoken.ext.AccessTokenRequestContext;
import org.apereo.cas.ticket.TicketFactory;
import org.apereo.cas.ticket.registry.TicketRegistry;
import org.apereo.cas.token.JwtBuilder;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.util.spring.SpringExpressionLanguageValueResolver;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.JWTParser;
import com.nimbusds.jwt.SignedJWT;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jooq.lambda.Unchecked;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import jakarta.servlet.http.HttpServletRequest;

/**
 * This is {@link OidcRequestParameterResolver}.
 *
 * @author Misagh Moayyed
 * @since 8.0.0
 */
@Slf4j
public class OidcRequestParameterResolver extends DefaultOAuth20RequestParameterResolver {
    private static final String PUSHED_REQUEST_ATTRIBUTE = OidcRequestParameterResolver.class.getName() + ".pushedAuthorizationRequest";

    private final OidcRequestObjectDecrypter requestObjectDecrypter;

    private final OAuth20ClientSecretValidator clientSecretValidator;

    private final ObjectProvider<TicketRegistry> ticketRegistry;

    private final ObjectProvider<TicketFactory> ticketFactory;

    private final ObjectProvider<OidcIssuerService> issuerService;

    public OidcRequestParameterResolver(final JwtBuilder jwtBuilder, final OidcRequestObjectDecrypter requestObjectDecrypter,
                                        final OAuth20ClientSecretValidator clientSecretValidator,
                                        final ObjectProvider<TicketRegistry> ticketRegistry,
                                        final ObjectProvider<TicketFactory> ticketFactory,
                                        final ObjectProvider<OidcIssuerService> issuerService) {
        super(jwtBuilder);
        this.requestObjectDecrypter = requestObjectDecrypter;
        this.clientSecretValidator = clientSecretValidator;
        this.ticketRegistry = ticketRegistry;
        this.ticketFactory = ticketFactory;
        this.issuerService = issuerService;
    }

    /**
     * A signed authentication request at the CIBA endpoint is checked by that endpoint, against the stricter rules of
     * CIBA Core (section 7.1.1); request objects of other endpoints are checked here.
     *
     * @param request           the request
     * @param registeredService the registered service of the client, if known
     * @param clientId          the client id parameter of the request
     * @param claims            the claims of the request object
     * @return the reason the request object is refused, or null when it may be used
     */
    @Override
    protected @Nullable String validateRequestObjectClaims(final HttpServletRequest request,
                                                           final @Nullable RegisteredService registeredService,
                                                           final String clientId, final JWTClaimsSet claims) {
        return OidcRequestSupport.isRequestForEndpoint(request, OidcConstants.CIBA_URL)
            ? null
            : super.validateRequestObjectClaims(request, registeredService, clientId, claims);
    }

    /**
     * A request object is addressed to the issuer of CAS as an OpenID provider, as the client sees it (RFC 9101,
     * section 4).
     *
     * @param request           the request
     * @param registeredService the registered service of the client, if known
     * @return the audiences
     */
    @Override
    protected Set<String> getRequestObjectAudiences(final HttpServletRequest request, final @Nullable RegisteredService registeredService) {
        val service = registeredService instanceof final OidcRegisteredService oidcService ? Optional.of(oidcService) : Optional.<OidcRegisteredService>empty();
        return Optional.ofNullable(issuerService.getIfAvailable())
            .map(issuers -> Set.of(issuers.determineIssuer(service)))
            .orElseGet(() -> super.getRequestObjectAudiences(request, registeredService));
    }

    /**
     * The prompt values of the authorization request: those of the request object, or of the pushed authorization request
     * that the request refers to with {@code request_uri}, when it has a {@code prompt}, which then replaces the one of
     * the authorize URL or form (OpenID Connect Core 1.0, section 6.3.3; RFC 9101, section 5; RFC 9126, section 4), and
     * those of the authorize URL or form otherwise. These prompt values leave out the {@code prompt=login} of a request
     * object or pushed request: CAS takes {@code prompt=login} off the authorize URL to resume the request after a fresh
     * login, which it cannot do for those, so their fresh login is handled through session records instead
     * ({@link org.apereo.cas.oidc.util.OidcEmbeddedFreshLogin}).
     *
     * @param request the request
     * @return the prompt values
     */
    @Override
    public Set<String> resolveRequestedPromptValues(final HttpServletRequest request) {
        val embedded = resolveEmbeddedRequestParameter(request, OAuth20Constants.PROMPT).filter(StringUtils::isNotBlank);
        if (embedded.isEmpty()) {
            return super.resolveRequestedPromptValues(request);
        }
        return Arrays.stream(StringUtils.split(embedded.get(), ' '))
            .filter(prompt -> !Strings.CI.equals(OidcConstants.PROMPT_LOGIN, prompt))
            .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * A parameter of the request object of the request, else of the pushed authorization request that the request refers
     * to with {@code request_uri} (its request object's, else its own), when it was issued to the client of the request.
     *
     * @param request the request
     * @param name    the parameter name
     * @return the parameter value
     */
    @Override
    public Optional<String> resolveEmbeddedRequestParameter(final HttpServletRequest request, final String name) {
        return super.resolveEmbeddedRequestParameter(request, name)
            .or(() -> resolvePushedAuthorizationRequestParameter(request, name));
    }

    private Optional<String> resolvePushedAuthorizationRequestParameter(final HttpServletRequest request, final String name) {
        return resolvePushedAuthorizationRequest(request)
            .map(holder -> FunctionUtils.doAndHandle(() -> {
                val pushedRequestObject = Objects.toString(holder.getParameters().get(OAuth20Constants.REQUEST), StringUtils.EMPTY);
                val value = StringUtils.isNotBlank(pushedRequestObject)
                    ? resolveJwtRequestParameter(pushedRequestObject, holder.getRegisteredService(), name, Object.class)
                    : null;
                return Objects.toString(value, Objects.toString(holder.getParameters().get(name), StringUtils.EMPTY));
            }, e -> {
                LOGGER.debug("Unable to read [{}] of the pushed authorization request: [{}]", name, e.getMessage());
                return null;
            }).get())
            .filter(StringUtils::isNotBlank);
    }

    /**
     * The pushed authorization request that the request refers to with {@code request_uri}, when it was issued to the
     * client named by the {@code client_id} of the request; a pushed request of another client is never used. It is read
     * once per HTTP request.
     *
     * @param request the request
     * @return the pushed authorization request
     */
    @Override
    public Optional<AccessTokenRequestContext> resolvePushedAuthorizationRequest(final HttpServletRequest request) {
        val cached = request.getAttribute(PUSHED_REQUEST_ATTRIBUTE);
        if (cached instanceof final AccessTokenRequestContext holder) {
            return Optional.of(holder);
        }
        if (cached != null) {
            return Optional.empty();
        }
        val pushedRequest = readPushedAuthorizationRequest(request);
        request.setAttribute(PUSHED_REQUEST_ATTRIBUTE, pushedRequest.<Object>map(holder -> holder).orElse(Boolean.FALSE));
        return pushedRequest;
    }

    private Optional<AccessTokenRequestContext> readPushedAuthorizationRequest(final HttpServletRequest request) {
        val registry = ticketRegistry.getIfAvailable();
        val factory = ticketFactory.getIfAvailable();
        if (registry == null || factory == null) {
            return Optional.empty();
        }
        val clientId = Objects.toString(request.getParameter(OAuth20Constants.CLIENT_ID), StringUtils.EMPTY);
        return Optional.ofNullable(request.getParameter(OidcConstants.REQUEST_URI))
            .filter(StringUtils::isNotBlank)
            .map(requestUri -> FunctionUtils.doAndHandle(() -> {
                val pushedRequest = registry.getTicket(requestUri, OidcPushedAuthorizationRequest.class);
                return ((OidcPushedAuthorizationRequestFactory) factory.get(OidcPushedAuthorizationRequest.class)).toAccessTokenRequest(pushedRequest);
            }, e -> {
                LOGGER.debug("Unable to read pushed authorization request [{}]: [{}]", requestUri, e.getMessage());
                return null;
            }).get())
            .filter(holder -> clientId.equals(holder.getClientId()));
    }

    /**
     * A request object signed with HMAC, {@code HS256}, {@code HS384} or {@code HS512}, is verified with the client
     * secrets of the client (OpenID Connect Core 1.0, sections 6.1 and 10.1): its secrets that the client secret validator
     * does not consider expired, decoded with the cipher of the validator, whose
     * octets are at least as long as the hash output of the algorithm (RFC 7518, section 3.2). Request objects signed
     * otherwise are verified with the keys of the client, as the default resolver does. A request object signed with HMAC
     * that names no registered client, or verifies with none of its secrets, is not read, so that the request is refused
     * as an invalid request object instead of failing.
     *
     * @param registeredService the registered service of the client, if known
     * @param requestObject     the request object
     * @return the claims
     */
    @Override
    protected @Nullable JWTClaimsSet unpackRequestObject(@Nullable final RegisteredService registeredService, final String requestObject) {
        val jwt = Unchecked.supplier(() -> JWTParser.parse(requestObject)).get();
        if (!(jwt instanceof final SignedJWT signedJwt) || !JWSAlgorithm.Family.HMAC_SHA.contains(signedJwt.getHeader().getAlgorithm())) {
            return super.unpackRequestObject(registeredService, requestObject);
        }
        if (!(registeredService instanceof final OAuthRegisteredService oauthService)) {
            LOGGER.warn("Request object signed with a client secret names no registered client");
            return null;
        }
        val minimumLength = Unchecked.supplier(() -> MACSigner.getMinRequiredSecretLength(signedJwt.getHeader().getAlgorithm())).get() / Byte.SIZE;
        val verified = oauthService.getClientSecrets()
            .stream()
            .filter(secret -> !clientSecretValidator.isClientSecretExpired(secret, oauthService))
            .map(secret -> SpringExpressionLanguageValueResolver.getInstance().resolve(secret.getValue()))
            .map(secret -> clientSecretValidator.getCipherExecutor().decode(secret, new Object[]{oauthService}))
            .filter(StringUtils::isNotBlank)
            .map(secret -> secret.getBytes(StandardCharsets.UTF_8))
            .filter(secret -> secret.length >= minimumLength)
            .anyMatch(Unchecked.predicate(secret -> signedJwt.verify(new MACVerifier(secret))));
        if (!verified) {
            LOGGER.warn("Request object does not verify with a client secret of [{}]", oauthService.getClientId());
            return null;
        }
        return Unchecked.supplier(signedJwt::getJWTClaimsSet).get();
    }

    /**
     * A request object encrypted to CAS is decrypted first; the nested JWT is then verified like any request object.
     *
     * @param requestObject the request object
     * @return the request object, decrypted
     */
    @Override
    protected String decryptRequestObject(final String requestObject) {
        return OidcRequestObjectDecrypter.isEncrypted(requestObject)
            ? requestObjectDecrypter.decrypt(requestObject)
            : requestObject;
    }

    @Override
    protected List<String> getSupportedScopes(final HttpServletRequest request) {
        return OidcServerDiscoverySettingsFactory.resolveScopesSupported(jwtBuilder.getCasProperties());
    }

    @Override
    protected List<String> getResponseTypesSupported(final HttpServletRequest request) {
        return jwtBuilder.getCasProperties().getAuthn().getOidc().getDiscovery().getResponseTypesSupported();
    }

    @Override
    protected List<String> getGrantTypesSupported(final HttpServletRequest request) {
        return jwtBuilder.getCasProperties().getAuthn().getOidc().getDiscovery().getGrantTypesSupported();
    }

    @Override
    protected List<String> getResponseModesSupported(final HttpServletRequest request) {
        return jwtBuilder.getCasProperties().getAuthn().getOidc().getDiscovery().getResponseModesSupported();
    }

    @Override
    protected boolean isRequestParameterSupported(final HttpServletRequest request) {
        return jwtBuilder.getCasProperties().getAuthn().getOidc().getDiscovery().isRequestParameterSupported();
    }

    @Override
    protected boolean isClaimsParameterSupported(final HttpServletRequest request) {
        return jwtBuilder.getCasProperties().getAuthn().getOidc().getDiscovery().isClaimsParameterSupported();
    }

    @Override
    protected List<String> getPromptValuesSupported() {
        return jwtBuilder.getCasProperties().getAuthn().getOidc().getDiscovery().getPromptValuesSupported();
    }
}
