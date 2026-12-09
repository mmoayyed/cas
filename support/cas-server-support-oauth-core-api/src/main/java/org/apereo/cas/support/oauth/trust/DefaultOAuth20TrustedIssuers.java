package org.apereo.cas.support.oauth.trust;

import module java.base;
import org.apereo.cas.configuration.model.support.oauth.OAuthTrustedIssuerProperties;
import org.apereo.cas.configuration.support.Beans;
import org.apereo.cas.util.ResourceUtils;
import org.apereo.cas.util.http.HttpExecutionRequest;
import org.apereo.cas.util.http.HttpUtils;
import org.apereo.cas.util.spring.SpringExpressionLanguageValueResolver;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.KeySourceException;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.JSONObjectUtils;
import com.nimbusds.jwt.JWTClaimNames;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.JWTParser;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.hc.core5.http.HttpEntityContainer;
import org.apache.hc.core5.http.HttpStatus;
import org.apache.hc.core5.net.URIBuilder;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpMethod;

/**
 * Trusted issuers as CAS settings define them. The keys of an issuer are those the settings name, or those its published
 * metadata points to with {@code jwks_uri} (OpenID Connect Discovery 1.0, section 4; RFC 8414, section 3), whose
 * {@code issuer} must be the issuer itself. Keys are kept for as long as the settings say, and fetched again when a token
 * names a key that is not among them; either way, an issuer is asked at most once a minute, by one request at a time,
 * whether the fetch succeeds or not, so that tokens cannot make CAS fetch keys on every request. Remote documents are
 * fetched without following redirects, with a short timeout and a bounded size. Only
 * asymmetric signatures are accepted: a token signed with a shared secret proves nothing about its issuer, and an
 * unsigned or encrypted token is not verified at all.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
@RequiredArgsConstructor
public class DefaultOAuth20TrustedIssuers implements OAuth20TrustedIssuers {
    private static final Duration REMOTE_DOCUMENT_TIMEOUT = Duration.ofSeconds(5);

    private static final long MAXIMUM_REMOTE_DOCUMENT_SIZE = 1024 * 1024;

    private static final Duration MINIMUM_KEYS_RELOAD_INTERVAL = Duration.ofMinutes(1);

    private static final int MAXIMUM_CLOCK_SKEW_SECONDS = 60;

    private final List<OAuthTrustedIssuerProperties> trustedIssuers;

    private final Map<String, IssuerKeys> keys = new ConcurrentHashMap<>();

    private final Map<String, Lock> locks = new ConcurrentHashMap<>();

    @Override
    public Optional<String> findIssuer(final String token) {
        try {
            if (StringUtils.isBlank(token) || trustedIssuers.isEmpty() || !(JWTParser.parse(token) instanceof final SignedJWT jwt)) {
                return Optional.empty();
            }
            val issuer = jwt.getJWTClaimsSet().getIssuer();
            return findTrustedIssuer(issuer).map(OAuthTrustedIssuerProperties::getIssuer);
        } catch (final Exception e) {
            LOGGER.trace("Token is not a JWT of a trusted issuer: [{}]", e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public JWTClaimsSet verify(final String token, final Set<JOSEObjectType> types) throws Exception {
        val issuer = findIssuer(token).orElseThrow(() -> new IllegalArgumentException("Token is not issued by a trusted issuer"));
        val properties = findTrustedIssuer(issuer).orElseThrow();
        val algorithms = properties.getSigningAlgorithms()
            .stream()
            .filter(StringUtils::isNotBlank)
            .map(JWSAlgorithm::parse)
            .filter(JWSAlgorithm.Family.SIGNATURE::contains)
            .collect(Collectors.toSet());
        if (algorithms.isEmpty()) {
            throw new IllegalArgumentException("No asymmetric signing algorithm is accepted for issuer " + issuer);
        }
        val processor = new DefaultJWTProcessor<SecurityContext>();
        processor.setJWSTypeVerifier(new DefaultJOSEObjectTypeVerifier<>(types));
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(algorithms,
            (selector, _) -> selectKeys(properties, selector)));
        val claimsVerifier = new DefaultJWTClaimsVerifier<>(null, new JWTClaimsSet.Builder().issuer(issuer).build(),
            Set.of(JWTClaimNames.ISSUER, JWTClaimNames.SUBJECT, JWTClaimNames.EXPIRATION_TIME));
        claimsVerifier.setMaxClockSkew(MAXIMUM_CLOCK_SKEW_SECONDS);
        processor.setJWTClaimsSetVerifier(claimsVerifier);
        return processor.process(token, null);
    }

    @Override
    public Set<String> getAudiences(final String issuer) {
        return findTrustedIssuer(issuer)
            .map(OAuthTrustedIssuerProperties::getAudiences)
            .stream()
            .flatMap(List::stream)
            .filter(StringUtils::isNotBlank)
            .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    @Override
    public boolean isEmpty() {
        return trustedIssuers.isEmpty();
    }

    private Optional<OAuthTrustedIssuerProperties> findTrustedIssuer(final String issuer) {
        return StringUtils.isBlank(issuer)
            ? Optional.empty()
            : trustedIssuers.stream().filter(properties -> Strings.CS.equals(properties.getIssuer(), issuer)).findFirst();
    }

    private List<JWK> selectKeys(final OAuthTrustedIssuerProperties properties, final JWKSelector selector) throws KeySourceException {
        try {
            return selectKeysOf(properties, selector);
        } catch (final KeySourceException e) {
            throw e;
        } catch (final Exception e) {
            throw new KeySourceException("Keys of issuer %s cannot be read: %s".formatted(properties.getIssuer(), e.getMessage()), e);
        }
    }

    private List<JWK> selectKeysOf(final OAuthTrustedIssuerProperties properties, final JWKSelector selector) throws Exception {
        val now = Instant.now();
        val expiration = Beans.newDuration(properties.getKeysCacheExpiration());
        val cached = keys.get(properties.getIssuer());
        val current = cached == null || !cached.loadedAt().plus(expiration).isAfter(now)
            ? reloadKeys(properties, cached, now)
            : cached;
        val selected = selector.select(current.keys());
        if (selected.isEmpty() && current.attemptedAt().plus(MINIMUM_KEYS_RELOAD_INTERVAL).isBefore(now)) {
            return selector.select(reloadKeys(properties, current, now).keys());
        }
        return selected;
    }

    /**
     * Fetch the keys of the issuer again, unless they were fetched, or tried, less than a minute ago, or another request
     * is fetching them, in which case the keys at hand are used; a request with no keys at hand waits for that fetch. A failed fetch is remembered as an attempt, so an
     * issuer that cannot be reached is not asked again for every token; the keys fetched before, if any, stay in use.
     *
     * @param properties the issuer
     * @param current    the keys at hand, if any
     * @param now        the current time
     * @return the keys
     * @throws Exception when there are no keys at all and they cannot be fetched
     */
    private IssuerKeys reloadKeys(final OAuthTrustedIssuerProperties properties, @Nullable final IssuerKeys current,
                                  final Instant now)
            throws Exception {
        if (current != null && current.attemptedAt().plus(MINIMUM_KEYS_RELOAD_INTERVAL).isAfter(now)) {
            return current;
        }
        val lock = locks.computeIfAbsent(properties.getIssuer(), _ -> new ReentrantLock());
        if (current == null) {
            lock.lock();
        } else if (!lock.tryLock()) {
            return current;
        }
        try {
            val latest = keys.get(properties.getIssuer());
            if (latest != null && !latest.equals(current)) {
                return latest;
            }
            try {
                val loaded = new IssuerKeys(JWKSet.parse(readKeys(properties)).toPublicJWKSet(), now, now);
                keys.put(properties.getIssuer(), loaded);
                LOGGER.debug("Keys of trusted issuer [{}] are [{}]", properties.getIssuer(),
                    loaded.keys().getKeys().stream().map(JWK::getKeyID).toList());
                return loaded;
            } catch (final Exception e) {
                val attempted = current == null
                    ? new IssuerKeys(new JWKSet(), Instant.EPOCH, now)
                    : new IssuerKeys(current.keys(), current.loadedAt(), now);
                keys.put(properties.getIssuer(), attempted);
                if (attempted.keys().getKeys().isEmpty()) {
                    throw e;
                }
                LOGGER.warn("Keys of trusted issuer [{}] cannot be fetched again; the keys fetched before stay in use: [{}]",
                    properties.getIssuer(), e.getMessage());
                return attempted;
            }
        } finally {
            lock.unlock();
        }
    }

    private static String readKeys(final OAuthTrustedIssuerProperties properties) throws Exception {
        val jwks = StringUtils.trimToEmpty(SpringExpressionLanguageValueResolver.getInstance().resolve(properties.getJwks()));
        if (StringUtils.isBlank(jwks)) {
            return fetchKeysFromMetadata(properties.getIssuer());
        }
        if (Strings.CS.startsWith(jwks, "{")) {
            return jwks;
        }
        if (Strings.CI.startsWithAny(jwks, "http://", "https://")) {
            return fetchRemoteDocument(jwks)
                .orElseThrow(() -> new IllegalArgumentException("Keys of issuer %s cannot be fetched".formatted(properties.getIssuer())));
        }
        try (val input = ResourceUtils.getRawResourceFrom(jwks).getInputStream()) {
            return IOUtils.toString(input, StandardCharsets.UTF_8);
        }
    }

    private static String fetchKeysFromMetadata(final String issuer) throws Exception {
        for (val location : getMetadataLocations(issuer)) {
            val document = fetchRemoteDocument(location);
            if (document.isPresent()) {
                val metadata = JSONObjectUtils.parse(document.get());
                if (!Strings.CS.equals(JSONObjectUtils.getString(metadata, "issuer"), issuer)) {
                    throw new IllegalArgumentException("Metadata at %s names another issuer than %s".formatted(location, issuer));
                }
                val jwksUri = JSONObjectUtils.getString(metadata, "jwks_uri");
                if (StringUtils.isBlank(jwksUri)) {
                    throw new IllegalArgumentException("Metadata of issuer %s publishes no keys".formatted(issuer));
                }
                return fetchRemoteDocument(jwksUri)
                    .orElseThrow(() -> new IllegalArgumentException("Keys of issuer %s cannot be fetched".formatted(issuer)));
            }
        }
        throw new IllegalArgumentException("No metadata is published for issuer " + issuer);
    }

    private static List<String> getMetadataLocations(final String issuer) throws Exception {
        val uri = new URIBuilder(issuer);
        val path = StringUtils.removeEnd(StringUtils.defaultString(uri.getPath()), "/");
        val origin = new URIBuilder().setScheme(uri.getScheme()).setHost(uri.getHost()).setPort(uri.getPort()).build().toString();
        return List.of(
            StringUtils.removeEnd(issuer, "/") + "/.well-known/openid-configuration",
            origin + "/.well-known/oauth-authorization-server" + path);
    }

    private static Optional<String> fetchRemoteDocument(final String url) throws Exception {
        val execution = HttpExecutionRequest.builder()
            .method(HttpMethod.GET)
            .url(url)
            .redirectsEnabled(false)
            .maximumRetryAttempts(1)
            .responseTimeout(REMOTE_DOCUMENT_TIMEOUT)
            .maximumResponseSize(MAXIMUM_REMOTE_DOCUMENT_SIZE)
            .build();
        val response = HttpUtils.execute(execution);
        try {
            if (response == null || response.getCode() != HttpStatus.SC_OK || !(response instanceof final HttpEntityContainer container)
                || container.getEntity() == null) {
                LOGGER.debug("No document is published at [{}]", url);
                return Optional.empty();
            }
            try (val content = container.getEntity().getContent()) {
                return Optional.of(IOUtils.toString(content, StandardCharsets.UTF_8));
            }
        } finally {
            HttpUtils.close(response);
        }
    }

    private record IssuerKeys(JWKSet keys, Instant loadedAt, Instant attemptedAt) {
    }
}
