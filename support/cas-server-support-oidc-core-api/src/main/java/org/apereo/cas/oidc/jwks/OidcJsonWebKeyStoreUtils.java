package org.apereo.cas.oidc.jwks;

import module java.base;
import org.apereo.cas.oidc.dynareg.DefaultOidcClientIdMetadataDocumentFetcher;
import org.apereo.cas.oidc.token.OidcRegisteredServiceJwtCipherExecutor;
import org.apereo.cas.services.OidcRegisteredService;
import org.apereo.cas.services.RegisteredService;
import org.apereo.cas.util.JsonUtils;
import org.apereo.cas.util.LoggingUtils;
import org.apereo.cas.util.ResourceUtils;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.util.http.HttpClient;
import org.apereo.cas.util.http.HttpExecutionRequest;
import org.apereo.cas.util.http.HttpUtils;
import org.apereo.cas.util.spring.SpringExpressionLanguageValueResolver;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.hc.core5.http.HttpEntityContainer;
import org.apache.hc.core5.http.HttpStatus;
import org.apache.hc.core5.net.URIBuilder;
import org.jooq.lambda.fi.util.function.CheckedFunction;
import org.jose4j.jwa.AlgorithmFactoryFactory;
import org.jose4j.jwk.EcJwkGenerator;
import org.jose4j.jwk.EllipticCurveJsonWebKey;
import org.jose4j.jwk.JsonWebKey;
import org.jose4j.jwk.JsonWebKeySet;
import org.jose4j.jwk.OctetSequenceJsonWebKey;
import org.jose4j.jwk.PublicJsonWebKey;
import org.jose4j.jwk.RsaJsonWebKey;
import org.jose4j.jwk.RsaJwkGenerator;
import org.jose4j.jws.AlgorithmIdentifiers;
import org.jose4j.keys.AesKey;
import org.jose4j.keys.EllipticCurves;
import org.jose4j.lang.InvalidAlgorithmException;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.core.io.ResourceLoader;
import org.springframework.http.HttpMethod;
import java.security.cert.X509Certificate;

/**
 * This is {@link OidcJsonWebKeyStoreUtils}.
 *
 * @author Misagh Moayyed
 * @since 6.1.0
 */
@UtilityClass
@Slf4j
public class OidcJsonWebKeyStoreUtils {
    private static final int JWK_EC_P384_SIZE = 384;

    private static final int JWK_EC_P512_SIZE = 512;

    private static final int JWK_EC_P521_SIZE = 521;

    private static final Duration REMOTE_KEYS_TIMEOUT = Duration.ofSeconds(5);

    private static final long MAXIMUM_REMOTE_KEYS_SIZE = 1024 * 1024;

    private static final X509Certificate[] NO_CERTIFICATES = {};

    private static final AtomicBoolean TRUST_ALL_WARNED = new AtomicBoolean();

    /**
     * Gets json web key set.
     *
     * @param oidcRegisteredService the service
     * @param resourceLoader        the resource loader
     * @param usage                 the usage
     * @return the json web key set
     */
    public static Optional<JsonWebKeySet> getJsonWebKeySet(final OidcRegisteredService oidcRegisteredService,
                                                           final ResourceLoader resourceLoader,
                                                           final Optional<OidcJsonWebKeyUsage> usage) {
        return FunctionUtils.doAndHandle(
                () -> {
                    val json = readJsonWebKeySet(oidcRegisteredService, resourceLoader);
                    if (json == null) {
                        LOGGER.debug("No JSON web keys or keystore resource could be found for [{}]", oidcRegisteredService.getServiceId());
                        return Optional.empty();
                    }
                    val requestedKid = Optional.ofNullable(oidcRegisteredService.getJwksKeyId());
                    return buildJsonWebKeySet(json, requestedKid, usage);
                },
                (CheckedFunction<Throwable, Optional<JsonWebKeySet>>) throwable -> {
                    LoggingUtils.error(LOGGER, throwable);
                    return Optional.empty();
                })
            .get();
    }

    /**
     * Gets json web key from jwks.
     *
     * @param jwks         the jwks
     * @param requestedKey the kid
     * @param usage        the usage
     * @return the json web key from jwks
     */
    public static Optional<JsonWebKeySet> getJsonWebKeyFromJsonWebKeySet(
        final JsonWebKeySet jwks, final Optional<String> requestedKey, final Optional<OidcJsonWebKeyUsage> usage) {
        if (jwks.getJsonWebKeys().isEmpty()) {
            LOGGER.warn("No JSON web keys are available in the keystore");
            return Optional.empty();
        }

        val keyResult = getJsonWebKeyByKeyId(jwks, requestedKey, usage)
            .getJsonWebKeys()
            .stream()
            .filter(key -> key.getKey() != null)
            .collect(Collectors.toList());
        if (keyResult.isEmpty()) {
            LOGGER.warn("Unable to locate JSON web key for [{}]", requestedKey.map(Object::toString));
            return Optional.empty();
        }
        return Optional.of(new JsonWebKeySet(keyResult));
    }

    private static List<JsonWebKey> filterJsonWebKeySetKeysBy(final JsonWebKeySet jwks,
                                                              final Optional<String> keyIdRequest,
                                                              final Optional<OidcJsonWebKeyUsage> usage) {

        var filter = (Predicate<JsonWebKey>) PublicJsonWebKey.class::isInstance;
        if (keyIdRequest.isPresent()) {
            filter = filter.and(jsonWebKey -> Strings.CI.equals(jsonWebKey.getKeyId(), keyIdRequest.get()));
        }
        if (usage.isPresent()) {
            filter = filter.and(jsonWebKey -> usage.get().is(jsonWebKey));
        }
        return jwks.getJsonWebKeys()
            .stream()
            .filter(filter)
            .map(PublicJsonWebKey.class::cast)
            .collect(Collectors.toList());
    }

    private static JsonWebKeySet getJsonWebKeyByKeyId(final JsonWebKeySet jwks,
                                                      final Optional<String> kid,
                                                      final Optional<OidcJsonWebKeyUsage> usage) {
        if (kid.isPresent()) {
            var resultJwks = filterJsonWebKeySetKeysBy(jwks, kid, usage);
            if (usage.isPresent() && resultJwks.isEmpty()) {
                LOGGER.debug("No JSON web keys found for [{}] and usage [{}]. Skipping usage...", kid.get(), usage.get());
                resultJwks = filterJsonWebKeySetKeysBy(jwks, kid, Optional.empty());
            }
            LOGGER.debug("JSON web keys found for [{}] are [{}]", kid.get(), resultJwks);
            return new JsonWebKeySet(resultJwks);
        }
        var resultJwks = filterJsonWebKeySetKeysBy(jwks, Optional.empty(), usage);
        if (usage.isPresent() && resultJwks.isEmpty()) {
            LOGGER.debug("No JSON web keys found for usage [{}]. Skipping usage...", usage.get());
            resultJwks = filterJsonWebKeySetKeysBy(jwks, Optional.empty(), Optional.empty());
        }
        LOGGER.debug("JSON web keys found are [{}]", resultJwks);
        return new JsonWebKeySet(resultJwks);
    }

    private Optional<JsonWebKeySet> buildJsonWebKeySet(
        final String json, final Optional<String> keyId,
        final Optional<OidcJsonWebKeyUsage> usage)
            throws Exception {
        if (JsonUtils.isValidJsonObject(json)) {
            return getJsonWebKeyFromJsonWebKeySet(new JsonWebKeySet(json), keyId, usage);
        }
        val key = new AesKey(json.getBytes(StandardCharsets.UTF_8));
        val jsonWebKey = new OctetSequenceJsonWebKey(key);
        jsonWebKey.setKeyId(keyId.orElse(StringUtils.EMPTY));
        jsonWebKey.setUse(usage.map(Enum::name).orElse(StringUtils.EMPTY));
        return Optional.of(new JsonWebKeySet(jsonWebKey));
    }

    /**
     * Resolve the keystore of the application. Expressions are only evaluated in keystore locations,
     * which the deployment defines; keys defined inline as JSON are taken as they are, since they may
     * come from the application itself, through dynamic client registration or OpenID Federation.
     *
     * @param service the service
     * @return the keystore location, or the keys defined inline
     */
    public static String resolveJsonWebKeySet(final OidcRegisteredService service) {
        val jwks = StringUtils.trimToEmpty(service.getJwks());
        return jwks.startsWith("{") ? jwks : SpringExpressionLanguageValueResolver.getInstance().resolve(jwks);
    }

    /**
     * The keystore of the application: a location the deployment defines, keys published at a URL, or keys defined
     * inline. Keys published at an {@code http} or {@code https} URL are never requested at a link-local, unspecified or
     * multicast address, such as the metadata service of a cloud provider, and redirects are not followed, so that a
     * redirect cannot lead there either; addresses of private and loopback networks are allowed, since applications may
     * run there. A key set larger than 1 MiB is not read, since the URL may come from open dynamic client registration.
     * Keys are requested with the TLS settings of the CAS HTTP client (trust store, host name verification) when the
     * resource loader is the application context that defines it, and with those of the JVM otherwise, or when the CAS
     * HTTP client trusts every certificate.
     *
     * @param service        the service
     * @param resourceLoader the resource loader
     * @return the key material, or null if no keystore is available
     * @throws Exception when the keys cannot be read
     */
    private static @Nullable String readJsonWebKeySet(final OidcRegisteredService service,
                                                      final ResourceLoader resourceLoader)
            throws Exception {
        val serviceJwks = resolveJsonWebKeySet(service);
        if (StringUtils.isBlank(serviceJwks)) {
            return null;
        }
        if (Strings.CI.startsWithAny(serviceJwks, "http://", "https://")) {
            val host = Objects.requireNonNull(new URIBuilder(serviceJwks).getHost(), "The JWKS URL has no host");
            val addresses = InetAddress.getAllByName(host);
            if (!Arrays.stream(addresses).allMatch(DefaultOidcClientIdMetadataDocumentFetcher::isAllowedWithPrivateNetworks)) {
                LOGGER.warn("Keys of [{}] at [{}] are not requested: the host resolves to an address that is not allowed",
                    service.getClientId(), serviceJwks);
                return null;
            }
            val execution = HttpExecutionRequest.builder()
                .method(HttpMethod.GET)
                .url(serviceJwks)
                .httpClient(getHttpClient(resourceLoader))
                .resolvedAddresses(Map.of(host, addresses))
                .redirectsEnabled(false)
                .maximumRetryAttempts(1)
                .responseTimeout(REMOTE_KEYS_TIMEOUT)
                .maximumResponseSize(MAXIMUM_REMOTE_KEYS_SIZE)
                .build();
            val response = HttpUtils.execute(execution);
            try {
                if (response.getCode() != HttpStatus.SC_OK || !(response instanceof final HttpEntityContainer container)
                    || container.getEntity() == null) {
                    return null;
                }
                try (val content = container.getEntity().getContent()) {
                    return IOUtils.toString(content, StandardCharsets.UTF_8);
                }
            } finally {
                HttpUtils.close(response);
            }
        }
        if (ResourceUtils.doesResourceExist(serviceJwks)) {
            return resourceLoader.getResource(serviceJwks).getContentAsString(StandardCharsets.UTF_8);
        }
        return serviceJwks;
    }

    /**
     * The CAS HTTP client that follows no redirects, whose TLS settings are those of every CAS HTTP client. It is the
     * one looked up, rather than the default client, because the application context builds it once, while the default
     * client is a factory whose every lookup builds a new client with its own connection pool. A client that trusts every
     * certificate, as the CAS HTTP client does when host name verification is turned off, is not used, since key sets
     * fetched that way could come from anybody on the path to the client; keys are then requested with the trust of the JVM,
     * and a warning is logged once.
     *
     * @param resourceLoader the resource loader, usually the application context
     * @return the HTTP client, or null when the resource loader defines none or it trusts every certificate
     */
    private static @Nullable HttpClient getHttpClient(final ResourceLoader resourceLoader) {
        if (resourceLoader instanceof final BeanFactory beanFactory && beanFactory.containsBean(HttpClient.BEAN_NAME_HTTPCLIENT_NO_REDIRECT)) {
            val httpClient = beanFactory.getBean(HttpClient.BEAN_NAME_HTTPCLIENT_NO_REDIRECT, HttpClient.class);
            if (!trustsEveryCertificate(httpClient)) {
                return httpClient;
            }
            if (TRUST_ALL_WARNED.compareAndSet(false, true)) {
                LOGGER.warn("The CAS HTTP client trusts every certificate; keys of applications are requested with the trust of the JVM instead");
            }
        }
        return null;
    }

    /**
     * Whether the trust managers of the HTTP client trust every certificate. A trust manager that accepts an empty chain of
     * certificates checks none, as does the one CAS uses when host name verification is turned off; any trust manager that
     * checks certificates refuses an empty chain.
     *
     * @param httpClient the HTTP client
     * @return true if one of its trust managers trusts every certificate
     */
    private static boolean trustsEveryCertificate(final HttpClient httpClient) {
        val factory = httpClient.httpClientFactory();
        val trustManagers = factory != null ? factory.getTrustManagers() : null;
        return trustManagers != null && Arrays.stream(trustManagers)
            .filter(X509TrustManager.class::isInstance)
            .map(X509TrustManager.class::cast)
            .anyMatch(OidcJsonWebKeyStoreUtils::acceptsEmptyChain);
    }

    private static boolean acceptsEmptyChain(final X509TrustManager trustManager) {
        try {
            trustManager.checkServerTrusted(NO_CERTIFICATES, "RSA");
            return true;
        } catch (final Exception e) {
            LOGGER.trace("Trust manager [{}] refuses an empty certificate chain: [{}]", trustManager, e.getMessage());
            return false;
        }
    }

    /**
     * Parse json web key set.
     *
     * @param json the json
     * @return the json web key set
     */
    public static JsonWebKeySet parseJsonWebKeySet(final String json) {
        return FunctionUtils.doUnchecked(() -> new JsonWebKeySet(json));
    }

    private static PublicJsonWebKey generateJsonWebKeyEC(final ECParameterSpec spec) {
        return FunctionUtils.doUnchecked(() -> EcJwkGenerator.generateJwk(spec));
    }

    /**
     * Generate json web key.
     *
     * @param jwksType    the jwks type
     * @param jwksKeySize the jwks key size
     * @param usage       the usage
     * @return the public json web key
     */
    public static PublicJsonWebKey generateJsonWebKey(final String jwksType, final int jwksKeySize,
                                                      final OidcJsonWebKeyUsage usage) {
        if ("ec".equalsIgnoreCase(jwksType.trim())) {
            val spec = switch (jwksKeySize) {
                case JWK_EC_P384_SIZE -> EllipticCurves.P384;
                case JWK_EC_P512_SIZE, JWK_EC_P521_SIZE -> EllipticCurves.P521;
                default -> EllipticCurves.P256;
            };
            val jwk = generateJsonWebKeyEC(spec);
            jwk.setKeyId(UUID.randomUUID().toString());
            if (usage == OidcJsonWebKeyUsage.SIGNING) {
                jwk.setAlgorithm(getSigningAlgorithm(jwk));
            }
            usage.assignTo(jwk);
            return jwk;
        }
        val newJwk = FunctionUtils.doUnchecked(() -> RsaJwkGenerator.generateJwk(jwksKeySize));
        newJwk.setKeyId(UUID.randomUUID().toString());
        usage.assignTo(newJwk);
        return newJwk;
    }


    /**
     * Fetch json web key set for signing operations.
     *
     * @param registeredService the registered service
     * @param cipherExecutor    the cipher executor
     * @param fallbackToDefault the fallback to default
     * @return the optional
     */
    public static Optional<JsonWebKeySet> fetchJsonWebKeySetForSigning(
        final RegisteredService registeredService,
        final OidcRegisteredServiceJwtCipherExecutor cipherExecutor,
        final boolean fallbackToDefault) {
        val oidcRegisteredService = (OidcRegisteredService) registeredService;
        val issuer = cipherExecutor.getOidcIssuerService().determineIssuer(Optional.of(oidcRegisteredService));
        LOGGER.trace("Using issuer [{}] to determine JWKS from default keystore cache", issuer);
        val serviceJsonWebKeys = Objects.requireNonNull(cipherExecutor.getRegisteredServiceJsonWebKeystoreCache().get(
            new OidcJsonWebKeyCacheKey(oidcRegisteredService, OidcJsonWebKeyUsage.SIGNING)));
        val signingKeys = serviceJsonWebKeys
            .map(jwks -> jwks.getJsonWebKeys().stream().filter(OidcJsonWebKeyStoreUtils::isUsableForSigning).toList())
            .orElseGet(List::of);
        if (!signingKeys.isEmpty()) {
            LOGGER.debug("Found JSON web keys to sign the token: [{}]", signingKeys);
            return Optional.of(new JsonWebKeySet(signingKeys));
        }
        serviceJsonWebKeys.ifPresent(jwks -> LOGGER.debug("Service keys [{}] are reserved for encryption and are not used for signing", jwks));
        if (fallbackToDefault) {
            val cacheKey = new OidcJsonWebKeyCacheKey(issuer, OidcJsonWebKeyUsage.SIGNING);
            val defaultJsonWebKeys = cipherExecutor.getDefaultJsonWebKeystoreCache().get(cacheKey);
            if (defaultJsonWebKeys != null) {
                return Optional.of(defaultJsonWebKeys);
            }
        }
        LOGGER.warn("No [{}] key could be found for issuer [{}]", OidcJsonWebKeyUsage.SIGNING, issuer);
        return Optional.empty();
    }

    /**
     * Whether the JWS algorithm can be used with the key, i.e. the algorithm is known and expects the key's type,
     * and for an elliptic-curve key, is the algorithm of its curve.
     *
     * @param key       the key
     * @param algorithm the algorithm
     * @return true/false
     */
    public static boolean isSigningAlgorithmCompatible(final JsonWebKey key, final @Nullable String algorithm) {
        if (StringUtils.isBlank(algorithm)) {
            return false;
        }
        try {
            val jwsAlgorithm = AlgorithmFactoryFactory.getInstance().getJwsAlgorithmFactory().getAlgorithm(algorithm);
            return Strings.CI.equals(jwsAlgorithm.getKeyType(), key.getKeyType())
                && (!(key instanceof EllipticCurveJsonWebKey) || Strings.CS.equals(algorithm, getSigningAlgorithm(key)));
        } catch (final InvalidAlgorithmException e) {
            LOGGER.debug("Unknown signing algorithm [{}]: [{}]", algorithm, e.getMessage());
            return false;
        }
    }

    /**
     * Signing algorithm that matches the key: the ECDSA algorithm of an elliptic-curve key's curve,
     * or {@code RS256} for an RSA key.
     *
     * @param key the key
     * @return the algorithm, or null for other key types and unknown curves
     */
    public static @Nullable String getSigningAlgorithm(final JsonWebKey key) {
        return switch (key) {
            case final EllipticCurveJsonWebKey ecKey -> switch (StringUtils.defaultString(ecKey.getCurveName())) {
                case EllipticCurves.P_256 -> AlgorithmIdentifiers.ECDSA_USING_P256_CURVE_AND_SHA256;
                case EllipticCurves.P_384 -> AlgorithmIdentifiers.ECDSA_USING_P384_CURVE_AND_SHA384;
                case EllipticCurves.P_521 -> AlgorithmIdentifiers.ECDSA_USING_P521_CURVE_AND_SHA512;
                case EllipticCurves.SECP_256K1 -> AlgorithmIdentifiers.ECDSA_USING_SECP256K1_CURVE_AND_SHA256;
                default -> null;
            };
            case RsaJsonWebKey _ -> AlgorithmIdentifiers.RSA_USING_SHA256;
            default -> null;
        };
    }

    /**
     * Correct elliptic-curve keys tagged with an ECDSA algorithm that does not match their curve, as keys
     * generated by earlier versions were. Signing keys get the algorithm of their curve and encryption keys
     * lose the signing algorithm. Other keys are left as they are.
     *
     * @param jsonWebKeySet the json web key set
     * @return the same json web key set
     */
    public static JsonWebKeySet normalizeSigningAlgorithms(final JsonWebKeySet jsonWebKeySet) {
        jsonWebKeySet.getJsonWebKeys()
            .stream()
            .filter(EllipticCurveJsonWebKey.class::isInstance)
            .filter(key -> Strings.CS.startsWith(key.getAlgorithm(), "ES"))
            .forEach(key -> {
                val encryption = OidcJsonWebKeyUsage.ENCRYPTION.is(key);
                val algorithm = encryption ? null : getSigningAlgorithm(key);
                if ((encryption || algorithm != null) && !Strings.CS.equals(algorithm, key.getAlgorithm())) {
                    LOGGER.debug("JSON web key [{}] on curve [{}] is tagged with [{}] and will use [{}] instead",
                        key.getKeyId(), ((EllipticCurveJsonWebKey) key).getCurveName(), key.getAlgorithm(), algorithm);
                    key.setAlgorithm(algorithm);
                }
            });
        return jsonWebKeySet;
    }

    /**
     * Whether the key may be used for signing operations: it carries key material and is not reserved for encryption.
     * Public keys stay usable, since the same keys verify objects the application signs, such as request objects.
     *
     * @param key the key
     * @return true/false
     */
    private static boolean isUsableForSigning(final JsonWebKey key) {
        return key.getKey() != null && !OidcJsonWebKeyUsage.ENCRYPTION.is(key);
    }

    /**
     * Fetch json web key set for encryption.
     *
     * @param registeredService the registered service
     * @param cipherExecutor    the cipher executor
     * @return the optional
     */
    public static Optional<JsonWebKeySet> fetchJsonWebKeySetForEncryption(final RegisteredService registeredService,
                                                                          final OidcRegisteredServiceJwtCipherExecutor cipherExecutor) {
        val oidcRegisteredService = (OidcRegisteredService) registeredService;
        val jwks = Objects.requireNonNull(cipherExecutor.getRegisteredServiceJsonWebKeystoreCache().get(
            new OidcJsonWebKeyCacheKey(oidcRegisteredService, OidcJsonWebKeyUsage.ENCRYPTION)));
        if (jwks.isEmpty()) {
            LOGGER.warn("Service [{}] with client id [{}] is configured to encrypt tokens, yet no JSON web key is available",
                oidcRegisteredService.getServiceId(), oidcRegisteredService.getClientId());
            return Optional.empty();
        }
        val jsonWebKey = jwks.get();
        LOGGER.debug("Found JSON web key to encrypt the token: [{}]", jsonWebKey);

        val keys = jsonWebKey.getJsonWebKeys().stream().filter(key -> key.getKey() != null).toList();
        if (keys.isEmpty()) {
            LOGGER.warn("No valid JSON web keys used for encryption can be found");
            return Optional.empty();
        }
        return Optional.of(new JsonWebKeySet(keys));
    }
}
