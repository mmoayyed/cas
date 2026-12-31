package org.apereo.cas.services;

import module java.base;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.LoggingUtils;
import org.apereo.cas.util.http.HttpExecutionRequest;
import org.apereo.cas.util.http.HttpUtils;
import org.apereo.cas.util.spring.SpringExpressionLanguageValueResolver;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.experimental.Accessors;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

/**
 * A proxy policy that only allows proxying to pgt urls
 * via a REST endpoint.
 *
 * @author Misagh Moayyed
 * @since 6.6.0
 */
@Slf4j
@ToString
@Getter
@Setter
@Accessors(chain = true)
@NoArgsConstructor
@EqualsAndHashCode
@JsonInclude(JsonInclude.Include.NON_DEFAULT)
public class RestfulRegisteredServiceProxyPolicy implements RegisteredServiceProxyPolicy {

    @Serial
    private static final long serialVersionUID = -222069319543047324L;

    private String endpoint;

    private Map<String, String> headers = new TreeMap<>();

    @JsonIgnore
    @Override
    public boolean isAllowedToProxy() {
        return true;
    }

    /**
     * {@inheritDoc}
     * The endpoint receives the callback URL only, never the definition of the service, since it may carry client
     * secrets, keys and other credentials.
     */
    @Override
    public boolean isAllowedProxyCallbackUrl(final RegisteredService registeredService, final URL pgtUrl) {
        try {
            val requestHeaders = CollectionUtils.<String, String>wrap(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
            requestHeaders.putAll(headers);
            val exec = HttpExecutionRequest.builder()
                .method(HttpMethod.GET)
                .url(SpringExpressionLanguageValueResolver.getInstance().resolve(endpoint))
                .parameters(CollectionUtils.wrap("pgtUrl", pgtUrl.toExternalForm()))
                .headers(requestHeaders)
                .build();
            val response = HttpUtils.execute(exec);
            return response != null && HttpStatus.valueOf(response.getCode()).is2xxSuccessful();
        } catch (final Exception e) {
            LoggingUtils.error(LOGGER, e);
        }
        return false;
    }
}
