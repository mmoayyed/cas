package org.apereo.cas.oidc.web.flow;

import module java.base;
import org.apereo.cas.CasProtocolConstants;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.authentication.AuthenticationException;
import org.apereo.cas.authentication.MultifactorAuthenticationProvider;
import org.apereo.cas.authentication.MultifactorAuthenticationProviderAbsentException;
import org.apereo.cas.authentication.MultifactorAuthenticationProviderResolver;
import org.apereo.cas.authentication.MultifactorAuthenticationTrigger;
import org.apereo.cas.authentication.MultifactorAuthenticationUtils;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.oidc.OidcConstants;
import org.apereo.cas.oidc.discovery.OidcServerDiscoverySettings;
import org.apereo.cas.services.RegisteredService;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.web.OAuth20RequestParameterResolver;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.EncodingUtils;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.util.serialization.JacksonObjectMapperFactory;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.hc.core5.http.NameValuePair;
import org.apache.hc.core5.net.URIBuilder;
import org.jooq.lambda.Unchecked;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.context.ApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link OidcMultifactorAuthenticationTrigger}.
 *
 * @author Misagh Moayyed
 * @since 6.0.0
 */
@Getter
@Setter
@Slf4j
@RequiredArgsConstructor
public class OidcMultifactorAuthenticationTrigger implements MultifactorAuthenticationTrigger {
    private static final JsonMapper MAPPER = JacksonObjectMapperFactory.builder().defaultTypingEnabled(false).build().toJsonMapper();

    private final CasConfigurationProperties casProperties;

    private final MultifactorAuthenticationProviderResolver multifactorAuthenticationProviderResolver;

    private final ApplicationContext applicationContext;

    private final OAuth20RequestParameterResolver oauthRequestParameterResolver;

    private final FactoryBean<OidcServerDiscoverySettings> discoverySettingsFactory;

    private int order = Ordered.LOWEST_PRECEDENCE;

    @Override
    public Optional<MultifactorAuthenticationProvider> isActivated(final Authentication authentication,
                                                                   final RegisteredService registeredService,
                                                                   final HttpServletRequest request,
                                                                   final HttpServletResponse response,
                                                                   final Service service) {
        val acr = getAuthenticationClassReference(request, response);
        if (StringUtils.isBlank(acr)) {
            LOGGER.debug("No ACR provided in the authentication request");
            return Optional.empty();
        }
        val supportedAcrValues = getSupportedAcrValues(authentication, registeredService, request);
        val values = List.of(org.springframework.util.StringUtils.delimitedListToStringArray(acr, " "));
        if (values.stream().noneMatch(supportedAcrValues::contains)) {
            LOGGER.warn("ACR [{}] is not defined as a supported ACR in CAS configuration, [{}]", acr, supportedAcrValues);
            return Optional.empty();
        }

        val providerMap = MultifactorAuthenticationUtils.getAvailableMultifactorAuthenticationProviders(this.applicationContext);
        if (providerMap.isEmpty()) {
            LOGGER.error("No multifactor authentication providers are available in the application context to handle [{}]", values);
            throw new AuthenticationException(new MultifactorAuthenticationProviderAbsentException());
        }
        
        val authnContexts = casProperties.getAuthn().getOidc().getCore().getAuthenticationContextReferenceMappings();
        val mappings = CollectionUtils.convertDirectedListToMap(authnContexts);
        val mappedAcrValues = values
            .stream()
            .map(acrValue -> mappings.getOrDefault(acrValue, acrValue))
            .collect(Collectors.toList());
        LOGGER.debug("Mapped ACR values are [{}] to compare against [{}]", mappedAcrValues, providerMap.values());
        return providerMap.values()
            .stream()
            .filter(v -> mappedAcrValues.contains(v.getId()))
            .findAny();
    }

    protected Set<String> getSupportedAcrValues(final Authentication authentication,
                                                final RegisteredService registeredService,
                                                final HttpServletRequest request) {
        return FunctionUtils.doUnchecked(() -> discoverySettingsFactory.getObject().getAcrValuesSupported());
    }

    /**
     * The authentication context class references the request asks for: its {@code acr_values}, or else the values of
     * the {@code acr} claim requested with the {@code claims} parameter for the ID token or the userinfo response
     * (OpenID Connect Core 1.0, section 5.5.1.1), separated by spaces. Each is read from the authorization request, or
     * from the query of the {@code service} parameter while CAS logs the person in for that request.
     *
     * @param request  the request
     * @param response the response
     * @return the requested values, or an empty string
     */
    protected String getAuthenticationClassReference(final HttpServletRequest request,
                                                     final HttpServletResponse response) {
        val acr = oauthRequestParameterResolver.resolveRequestParameter(request, OAuth20Constants.ACR_VALUES)
            .or(() -> getServiceQueryParameter(request, OAuth20Constants.ACR_VALUES))
            .map(EncodingUtils::urlDecode)
            .filter(StringUtils::isNotBlank);
        return acr.orElseGet(() -> getRequestedAcrClaimValues(request));
    }

    private String getRequestedAcrClaimValues(final HttpServletRequest request) {
        val requested = getRequestedClaims(request);
        return Stream.of(OidcConstants.ID_TOKEN, OAuth20Constants.CLAIMS_USERINFO)
            .map(requested::get)
            .filter(Map.class::isInstance)
            .map(Map.class::cast)
            .map(members -> members.get(OidcConstants.ACR))
            .filter(Map.class::isInstance)
            .map(Map.class::cast)
            .flatMap(acrClaim -> Stream.concat(
                Stream.ofNullable(acrClaim.get("value")),
                acrClaim.get("values") instanceof final Collection<?> values ? values.stream().map(Object.class::cast) : Stream.<Object>empty()))
            .filter(Objects::nonNull)
            .map(String::valueOf)
            .filter(StringUtils::isNotBlank)
            .distinct()
            .collect(Collectors.joining(" "));
    }

    private Map<?, ?> getRequestedClaims(final HttpServletRequest request) {
        val claims = FunctionUtils.doUnchecked(() -> oauthRequestParameterResolver.resolveRequestClaims(request));
        if (!claims.isEmpty()) {
            return claims;
        }
        return getServiceQueryParameter(request, OAuth20Constants.CLAIMS)
            .map(EncodingUtils::urlDecode)
            .map(OidcMultifactorAuthenticationTrigger::readRequestedClaims)
            .orElseGet(Map::of);
    }

    private static Map<?, ?> readRequestedClaims(final String claims) {
        try {
            return MAPPER.readValue(claims, Map.class);
        } catch (final JacksonException e) {
            LOGGER.debug("Unable to read the requested claims [{}]: [{}]", claims, e.getMessage());
            return Map.of();
        }
    }

    private static Optional<String> getServiceQueryParameter(final HttpServletRequest request, final String name) {
        val serviceParam = request.getParameter(CasProtocolConstants.PARAMETER_SERVICE);
        if (StringUtils.isBlank(serviceParam)) {
            return Optional.empty();
        }
        val queryParams = Unchecked.supplier(
            () -> new URIBuilder(UriComponentsBuilder.fromUriString(serviceParam).toUriString()).getQueryParams()).get();
        return queryParams
            .stream()
            .filter(parameter -> parameter.getName().equals(name))
            .map(NameValuePair::getValue)
            .filter(StringUtils::isNotBlank)
            .findFirst();
    }
}
