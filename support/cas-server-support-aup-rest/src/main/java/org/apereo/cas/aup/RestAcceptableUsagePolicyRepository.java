package org.apereo.cas.aup;

import module java.base;
import org.apereo.cas.configuration.model.support.aup.AcceptableUsagePolicyProperties;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.LoggingUtils;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.util.http.HttpClient;
import org.apereo.cas.util.http.HttpExecutionRequest;
import org.apereo.cas.util.http.HttpUtils;
import org.apereo.cas.util.serialization.JacksonObjectMapperFactory;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.Strings;
import org.apache.hc.core5.http.HttpEntityContainer;
import org.apache.hc.core5.http.HttpResponse;
import org.hjson.JsonValue;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;

/**
 * This is {@link RestAcceptableUsagePolicyRepository}.
 * Examines the principal attribute collection to determine if
 * the policy has been accepted, and if not, allows for a configurable
 * way so that user's choice can later be remembered and saved back via REST.
 *
 * @author Misagh Moayyed
 * @since 5.2.0
 */
@Slf4j
public class RestAcceptableUsagePolicyRepository extends BaseAcceptableUsagePolicyRepository {
    private static final ObjectMapper MAPPER = JacksonObjectMapperFactory.builder()
        .defaultTypingEnabled(false).build().toObjectMapper();

    @Serial
    private static final long serialVersionUID = 1600024683199961892L;

    private final HttpClient httpClient;

    public RestAcceptableUsagePolicyRepository(final HttpClient httpClient,
                                               final AcceptableUsagePolicyProperties aupProperties) {
        super(aupProperties);
        this.httpClient = httpClient;
    }

    @Override
    public boolean submit(final AcceptableUsagePolicyRequest request) {
        HttpResponse response = null;
        try {
            val rest = aupProperties.getRest();
            val parameters = parametersFor(request);
            LOGGER.debug("Sending AUP acceptance payload [{}] to [{}]", rest.getUrl(), parameters);
            val exec = HttpExecutionRequest.builder()
                .basicAuthPassword(rest.getBasicAuthPassword())
                .basicAuthUsername(rest.getBasicAuthUsername())
                .maximumRetryAttempts(rest.getMaximumRetryAttempts())
                .method(HttpMethod.POST)
                .url(rest.getUrl())
                .httpClient(this.httpClient)
                .parameters(parameters)
                .headers(rest.getHeaders())
                .build();
            response = HttpUtils.execute(exec);
            val statusCode = Optional.ofNullable(response).map(HttpResponse::getCode).orElseGet(HttpStatus.SERVICE_UNAVAILABLE::value);
            LOGGER.debug("AUP submit policy request returned with response code [{}]", statusCode);
            return HttpStatus.valueOf(statusCode).is2xxSuccessful();
        } finally {
            HttpUtils.close(response);
        }
    }

    @Override
    public Optional<AcceptableUsagePolicyTerms> fetchPolicy(final AcceptableUsagePolicyRequest request) {
        HttpResponse response = null;
        try {
            val rest = aupProperties.getRest();
            val url = Strings.CI.appendIfMissing(rest.getUrl(), "/").concat("policy");

            val exec = HttpExecutionRequest.builder()
                .basicAuthPassword(rest.getBasicAuthPassword())
                .basicAuthUsername(rest.getBasicAuthUsername())
                .maximumRetryAttempts(rest.getMaximumRetryAttempts())
                .method(HttpMethod.GET)
                .url(url)
                .headers(rest.getHeaders())
                .httpClient(this.httpClient)
                .parameters(CollectionUtils.wrap("username", request.getPrincipal().getId(),
                    "locale", request.getLocale().toString()))
                .build();
            response = HttpUtils.execute(exec);
            val statusCode = Optional.ofNullable(response).map(HttpResponse::getCode).orElseGet(HttpStatus.SERVICE_UNAVAILABLE::value);
            if (HttpStatus.valueOf(statusCode).is2xxSuccessful()) {
                try (val content = ((HttpEntityContainer) response).getEntity().getContent()) {
                    val result = IOUtils.toString(content, StandardCharsets.UTF_8);
                    val terms = MAPPER.readValue(JsonValue.readHjson(result).toString(), AcceptableUsagePolicyTerms.class);
                    return Optional.ofNullable(terms);
                }
            }
            LOGGER.warn("AUP fetch policy request returned with response code [{}]", statusCode);
        } catch (final Exception e) {
            LoggingUtils.error(LOGGER, e);
        } finally {
            HttpUtils.close(response);
        }
        return Optional.empty();
    }

    @Override
    public AcceptableUsagePolicyStatus verify(final AcceptableUsagePolicyRequest request) throws Throwable {
        var status = super.verify(request);
        if (status.isDenied()) {
            val principal = request.getPrincipal();
            HttpResponse response = null;
            try {
                val rest = aupProperties.getRest();
                val url = Strings.CI.appendIfMissing(rest.getUrl(), "/").concat("status");
                val parameters = parametersFor(request);

                val exec = HttpExecutionRequest.builder()
                    .basicAuthPassword(rest.getBasicAuthPassword())
                    .basicAuthUsername(rest.getBasicAuthUsername())
                    .maximumRetryAttempts(rest.getMaximumRetryAttempts())
                    .method(HttpMethod.GET)
                    .url(url)
                    .httpClient(this.httpClient)
                    .parameters(parameters)
                    .headers(rest.getHeaders())
                    .build();
                response = HttpUtils.execute(exec);
                val statusCode = response.getCode();
                LOGGER.debug("AUP status request returned with response code [{}]", statusCode);
                if (HttpStatus.valueOf(statusCode).is2xxSuccessful()) {
                    return AcceptableUsagePolicyStatus.accepted(principal);
                }
            } catch (final Exception e) {
                LoggingUtils.error(LOGGER, e);
            } finally {
                HttpUtils.close(response);
            }
            return AcceptableUsagePolicyStatus.denied(principal);
        }
        return status;
    }

    /**
     * Forget the user's acceptance with a {@code DELETE} to the policy URL, carrying the username and locale; any
     * successful answer counts as forgotten.
     *
     * @param request the user whose acceptance is forgotten
     * @return true if the REST API answered with success
     */
    @Override
    public boolean reset(final AcceptableUsagePolicyRequest request) {
        HttpResponse response = null;
        try {
            val rest = aupProperties.getRest();
            val exec = HttpExecutionRequest.builder()
                .basicAuthPassword(rest.getBasicAuthPassword())
                .basicAuthUsername(rest.getBasicAuthUsername())
                .maximumRetryAttempts(rest.getMaximumRetryAttempts())
                .method(HttpMethod.DELETE)
                .url(rest.getUrl())
                .httpClient(this.httpClient)
                .parameters(CollectionUtils.wrap("username", request.getPrincipal().getId(),
                    "locale", request.getLocale().toString()))
                .headers(rest.getHeaders())
                .build();
            response = HttpUtils.execute(exec);
            val statusCode = Optional.ofNullable(response).map(HttpResponse::getCode).orElseGet(HttpStatus.SERVICE_UNAVAILABLE::value);
            LOGGER.debug("AUP reset request returned with response code [{}]", statusCode);
            return HttpStatus.valueOf(statusCode).is2xxSuccessful();
        } finally {
            HttpUtils.close(response);
        }
    }

    /**
     * The parameters sent to the REST API about the user: their username and locale, and the service being signed in
     * to, if any.
     *
     * @param request the user and, during a sign-in, the service
     * @return the parameters
     */
    private static Map<String, String> parametersFor(final AcceptableUsagePolicyRequest request) {
        val parameters = CollectionUtils.<String, String>wrap(
            "username", request.getPrincipal().getId(),
            "locale", request.getLocale().toString());
        val service = request.getService();
        FunctionUtils.doIfNotNull(service, _ -> parameters.put("service", service.getId()));
        return parameters;
    }
}
