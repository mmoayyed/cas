package org.apereo.cas.oidc.web;

import module java.base;
import org.apereo.cas.configuration.support.Beans;
import org.apereo.cas.oidc.OidcConfigurationContext;
import org.apereo.cas.oidc.OidcConstants;
import org.apereo.cas.services.OidcRegisteredService;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.support.oauth.OAuth20TokenExchangeTypes;
import org.apereo.cas.support.oauth.services.OAuthRegisteredService;
import org.apereo.cas.support.oauth.util.OAuth20Utils;
import org.apereo.cas.support.oauth.validator.token.OAuth20InvalidRequestException;
import org.apereo.cas.support.oauth.web.response.accesstoken.response.OAuth20AccessTokenResponseResult;
import org.apereo.cas.support.oauth.web.response.accesstoken.response.OAuth20DefaultAccessTokenResponseGenerator;
import org.apereo.cas.support.oauth.web.response.accesstoken.response.OAuth20JwtAccessTokenEncoder;
import org.apereo.cas.ticket.OAuth20Token;
import org.apereo.cas.ticket.accesstoken.OAuth20AccessToken;
import org.apereo.cas.ticket.idtoken.IdTokenGenerationContext;
import org.apereo.cas.ticket.idtoken.OidcIdToken;
import org.apereo.cas.ticket.refreshtoken.OAuth20RefreshToken;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.util.jwt.JsonWebTokenSigner;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.NumericDate;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;

/**
 * This is {@link OidcAccessTokenResponseGenerator}.
 *
 * @author Misagh Moayyed
 * @since 5.0.0
 */
@Slf4j
public class OidcAccessTokenResponseGenerator extends OAuth20DefaultAccessTokenResponseGenerator<OidcConfigurationContext> {
    /**
     * The media type of an Identity Assertion JWT Authorization Grant, its {@code typ} header.
     */
    public static final String ID_JAG_MEDIA_TYPE = "oauth-id-jag+jwt";

    private static final String CLAIM_CONFIRMATION = "cnf";

    private static final String CONFIRMATION_JWK_THUMBPRINT = "jkt";

    private static final String CONFIRMATION_CERTIFICATE_THUMBPRINT = "x5t#S256";

    public OidcAccessTokenResponseGenerator(final ObjectProvider<OidcConfigurationContext> oidcConfigurationContext) {
        super(oidcConfigurationContext);
    }

    @Override
    protected String encodeOAuthToken(final OAuth20Token accessToken,
                                      final OAuth20AccessTokenResponseResult result) {
        val oidcRegisteredService = Optional.ofNullable(result.getRegisteredService())
            .filter(OidcRegisteredService.class::isInstance)
            .map(OidcRegisteredService.class::cast);
        val oidcIssuer = configurationContext.getObject().getIssuerService().determineIssuer(oidcRegisteredService);
        val cipher = OAuth20JwtAccessTokenEncoder.toEncodableCipher(configurationContext.getObject(), result, accessToken, oidcIssuer);
        return cipher.encode(accessToken.getId(), new Object[]{accessToken, result});
    }

    @Override
    protected Map<String, Object> getAccessTokenResponseModel(final OAuth20AccessTokenResponseResult result) {
        if (result.getGrantType() == OAuth20GrantTypes.TOKEN_EXCHANGE && result.getRequestedTokenType() == OAuth20TokenExchangeTypes.ID_TOKEN) {
            return buildIdTokenResponseModelForTokenExchange(result);
        }
        if (result.getGrantType() == OAuth20GrantTypes.TOKEN_EXCHANGE && result.getRequestedTokenType() == OAuth20TokenExchangeTypes.ID_JAG) {
            return FunctionUtils.doUnchecked(() -> buildIdJagResponseModelForTokenExchange(result));
        }
        val accessToken = result.getGeneratedToken().getAccessToken();
        val model = super.getAccessTokenResponseModel(result);

        if (result.getGrantType() == OAuth20GrantTypes.TOKEN_EXCHANGE) {
            buildResponseModelForTokenExchange(result, model);
        } else {
            accessToken.map(at -> resolveToken(at, OAuth20AccessToken.class))
                .ifPresent(token -> {
                    if (result.getRegisteredService() instanceof OidcRegisteredService && result.getSubjectTokenIssuer() == null
                        && !token.getScopes().contains(OidcConstants.CLIENT_REGISTRATION_SCOPE)) {
                        collectIdToken(result, token, model);
                    }
                });
        }
        return model;
    }

    /**
     * Complete the response of a token exchange that issues an access token. Native SSO, which exchanges an ID token, also
     * returns an ID token when the {@code openid} scope is granted (OpenID Connect Native SSO for Mobile Apps 1.0,
     * section 4.4); the ID token of another OpenID provider, exchanged as a token of a trusted issuer, gets none, as CAS
     * issues ID tokens only within its own single sign-on sessions.
     *
     * @param result the result
     * @param model  the response model
     */
    protected void buildResponseModelForTokenExchange(final OAuth20AccessTokenResponseResult result, final Map<String, Object> model) {
        model.put(OAuth20Constants.ISSUED_TOKEN_TYPE, result.getRequestedTokenType().getType());
        if (result.getSubjectTokenType() == OAuth20TokenExchangeTypes.ID_TOKEN && result.getSubjectTokenIssuer() == null
            && model.containsKey(OAuth20Constants.ACCESS_TOKEN)) {
            result.getGeneratedToken().getAccessToken()
                .map(token -> resolveToken(token, OAuth20AccessToken.class))
                .filter(token -> token.getScopes().contains(OidcConstants.StandardScopes.OPENID.getScope()))
                .ifPresent(token -> collectIdToken(result, token, model));
        }
    }

    /**
     * Build the response of a token exchange that issues an ID token (RFC 8693, section 2.2.1): the ID token is the issued
     * token, carried in {@code access_token} with the token type {@code N_A}, as it is not an access token, and its own
     * lifetime. The access token it is generated from is not issued, so the ID token carries no access token hash, and
     * the request is refused when no ID token can be issued, without the {@code openid} scope.
     *
     * @param result the result
     * @return the response model
     */
    protected Map<String, Object> buildIdTokenResponseModelForTokenExchange(final OAuth20AccessTokenResponseResult result) {
        val accessToken = result.getGeneratedToken().getAccessToken()
            .map(token -> resolveToken(token, OAuth20AccessToken.class))
            .orElseThrow(() -> new OAuth20InvalidRequestException("No token is issued for the token exchange"));
        val idToken = FunctionUtils.doUnchecked(() -> configurationContext.getObject().getIdTokenGeneratorService().generate(
            IdTokenGenerationContext.builder()
                .accessToken(accessToken)
                .userProfile(result.getUserProfile())
                .responseType(OAuth20ResponseTypes.ID_TOKEN)
                .grantType(result.getGrantType())
                .registeredService((OAuthRegisteredService) result.getRegisteredService())
                .build()));
        if (idToken == null) {
            throw new OAuth20InvalidRequestException("An ID token cannot be issued without the %s scope"
                .formatted(OidcConstants.StandardScopes.OPENID.getScope()));
        }
        val model = new LinkedHashMap<String, Object>();
        model.put(OAuth20Constants.ACCESS_TOKEN, idToken.token());
        model.put(OAuth20Constants.ISSUED_TOKEN_TYPE, OAuth20TokenExchangeTypes.ID_TOKEN.getType());
        model.put(OAuth20Constants.TOKEN_TYPE, OAuth20Constants.TOKEN_TYPE_NOT_APPLICABLE);
        val expiresIn = FunctionUtils.doUnchecked(() -> idToken.claims().getExpirationTime().getValue() - NumericDate.now().getValue());
        model.put(OAuth20Constants.EXPIRES_IN, Math.max(0L, expiresIn));
        if (!accessToken.getScopes().isEmpty()) {
            model.put(OAuth20Constants.SCOPE, String.join(" ", accessToken.getScopes()));
        }
        return model;
    }

    /**
     * Build the response of a token exchange that issues an Identity Assertion JWT Authorization Grant (ID-JAG; OAuth
     * Identity Assertion Authorization Grant, draft 06, sections 3 and 4.3) for another authorization server, where the
     * client presents it with the JWT bearer grant. The ID-JAG is a JWT of the type {@code oauth-id-jag+jwt}, signed
     * with the key this provider signs the client's ID tokens with, which it publishes; it is never encrypted for the
     * client, as it is meant for the other authorization server. It names the user by the principal id of the
     * exchanged token, the audience, the client id the client has at that server (its own unless the token exchange
     * policy maps it), the granted resources and scopes, when the user signed in, and the key or certificate the
     * request proved possession of ({@code cnf}). It lives no longer than the configured lifetime of ID-JAGs, nor than
     * the exchanged token, which expires with the subject token and within the token exchange policy. The response
     * carries it in {@code access_token}, with the token type {@code N_A}, and no refresh token.
     *
     * @param result the result
     * @return the response model
     * @throws Throwable the throwable
     */
    protected Map<String, Object> buildIdJagResponseModelForTokenExchange(final OAuth20AccessTokenResponseResult result) throws Throwable {
        val accessToken = result.getGeneratedToken().getAccessToken()
            .map(token -> resolveToken(token, OAuth20AccessToken.class))
            .orElseThrow(() -> new OAuth20InvalidRequestException("No token is issued for the token exchange"));
        val context = configurationContext.getObject();
        val registeredService = (OidcRegisteredService) result.getRegisteredService();
        val audience = accessToken.getAudience().iterator().next();
        val tokenExchangePolicy = Objects.requireNonNull(registeredService.getTokenExchangePolicy());

        val issuedAt = NumericDate.now();
        val maxTimeToLive = Beans.newDuration(context.getCasProperties().getAuthn().getOidc().getIdToken().getIdJagMaxTimeToLive()).toSeconds();
        val tokenExpiration = Optional.ofNullable(accessToken.getExpirationPolicy().toMaximumExpirationTime(accessToken))
            .map(ZonedDateTime::toEpochSecond)
            .orElse(Long.MAX_VALUE);
        val expiration = NumericDate.fromSeconds(Math.min(issuedAt.getValue() + maxTimeToLive, tokenExpiration));
        if (!expiration.isAfter(issuedAt)) {
            throw new OAuth20InvalidRequestException("No identity assertion grant can be issued to client %s by the token exchange"
                .formatted(registeredService.getClientId()));
        }

        val claims = new JwtClaims();
        claims.setIssuer(context.getIssuerService().determineIssuer(Optional.of(registeredService)));
        claims.setSubject(accessToken.getAuthentication().getPrincipal().getId());
        claims.setAudience(audience);
        claims.setStringClaim(OAuth20Constants.CLIENT_ID,
            Objects.requireNonNullElseGet(tokenExchangePolicy.getIdJagClientId(audience), registeredService::getClientId));
        claims.setJwtId(UUID.randomUUID().toString());
        claims.setIssuedAt(issuedAt);
        claims.setExpirationTime(expiration);
        val resources = new ArrayList<>(accessToken.getResources());
        if (resources.size() == 1) {
            claims.setStringClaim(OAuth20Constants.RESOURCE, resources.getFirst());
        } else if (!resources.isEmpty()) {
            claims.setStringListClaim(OAuth20Constants.RESOURCE, resources);
        }
        if (!accessToken.getScopes().isEmpty()) {
            claims.setStringClaim(OAuth20Constants.SCOPE, String.join(" ", accessToken.getScopes()));
        }
        claims.setClaim(OidcConstants.CLAIM_AUTH_TIME, accessToken.getAuthentication().getAuthenticationDate().toEpochSecond());
        val confirmation = Optional.ofNullable(accessToken.getAuthentication().getAttributes().get(OAuth20Constants.DPOP_CONFIRMATION))
            .flatMap(CollectionUtils::firstElement)
            .map(thumbprint -> Map.of(CONFIRMATION_JWK_THUMBPRINT, thumbprint.toString()))
            .or(() -> OAuth20Utils.getBoundCertificateThumbprint(accessToken)
                .map(thumbprint -> Map.of(CONFIRMATION_CERTIFICATE_THUMBPRINT, thumbprint)));
        confirmation.ifPresent(value -> claims.setClaim(CLAIM_CONFIRMATION, value));

        val signingService = context.getIdTokenSigningAndEncryptionService();
        val jsonWebKey = signingService.getJsonWebKeySigningKey(Optional.of(registeredService));
        val idJag = JsonWebTokenSigner.builder()
            .key(Objects.requireNonNull(jsonWebKey.getPrivateKey(), "JSON web key used to sign the identity assertion grant has no private key"))
            .keyId(jsonWebKey.getKeyId())
            .algorithm(signingService.getJsonWebKeySigningAlgorithm(registeredService, jsonWebKey))
            .allowedAlgorithms(new LinkedHashSet<>(context.getDiscoverySettings().getIdTokenSigningAlgValuesSupported()))
            .mediaType(ID_JAG_MEDIA_TYPE)
            .build()
            .sign(claims);

        val model = new LinkedHashMap<String, Object>();
        model.put(OAuth20Constants.ACCESS_TOKEN, idJag);
        model.put(OAuth20Constants.ISSUED_TOKEN_TYPE, OAuth20TokenExchangeTypes.ID_JAG.getType());
        model.put(OAuth20Constants.TOKEN_TYPE, OAuth20Constants.TOKEN_TYPE_NOT_APPLICABLE);
        model.put(OAuth20Constants.EXPIRES_IN, expiration.getValue() - issuedAt.getValue());
        if (!accessToken.getScopes().isEmpty()) {
            model.put(OAuth20Constants.SCOPE, String.join(" ", accessToken.getScopes()));
        }
        return model;
    }

    protected void collectIdToken(final OAuth20AccessTokenResponseResult result,
                                  final OAuth20AccessToken token,
                                  final Map<String, Object> model) {
        val idToken = generateIdToken(result, token, (String) model.get(OAuth20Constants.ACCESS_TOKEN));
        if (idToken != null) {
            val idTokenValue = idToken.token();
            LOGGER.debug("Generated ID token [{}] based on grant type [{}]", idTokenValue, result.getGrantType());
            FunctionUtils.doIfNotBlank(idTokenValue, v -> model.put(OidcConstants.ID_TOKEN, v));
            FunctionUtils.doIfNotBlank(idToken.deviceSecret(), v -> model.put(OidcConstants.DEVICE_SECRET, v));
        }
    }

    protected OidcIdToken generateIdToken(final OAuth20AccessTokenResponseResult result,
                                          final OAuth20AccessToken accessToken,
                                          @Nullable final String encodedAccessToken) {
        return FunctionUtils.doUnchecked(() -> {
            val refreshToken = result.getGeneratedToken().getRefreshToken().orElse(null);
            var idTokenContext = IdTokenGenerationContext
                .builder()
                .accessToken(accessToken)
                .userProfile(result.getUserProfile())
                .responseType(result.getResponseType())
                .grantType(result.getGrantType())
                .registeredService((OAuthRegisteredService) result.getRegisteredService())
                .refreshToken(resolveToken(refreshToken, OAuth20RefreshToken.class))
                .encodedAccessToken(encodedAccessToken)
                .cibaRequestId(result.getCibaRequestId())
                .deviceSecret(result.getDeviceSecret())
                .build();
            LOGGER.debug("Generating ID token for access token [{}]", accessToken.getId());
            return configurationContext.getObject().getIdTokenGeneratorService().generate(idTokenContext);
        });
    }
}

