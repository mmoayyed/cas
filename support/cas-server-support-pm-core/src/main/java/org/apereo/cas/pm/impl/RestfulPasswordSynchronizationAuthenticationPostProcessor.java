package org.apereo.cas.pm.impl;

import module java.base;
import org.apereo.cas.authentication.AuthenticationBuilder;
import org.apereo.cas.authentication.AuthenticationPostProcessor;
import org.apereo.cas.authentication.AuthenticationTransaction;
import org.apereo.cas.authentication.Credential;
import org.apereo.cas.authentication.credential.UsernamePasswordCredential;
import org.apereo.cas.configuration.model.core.authentication.passwordsync.RestfulPasswordSynchronizationProperties;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.LoggingUtils;
import org.apereo.cas.util.http.HttpExecutionRequest;
import org.apereo.cas.util.http.HttpUtils;
import org.apereo.cas.util.serialization.JacksonObjectMapperFactory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.hc.core5.http.HttpResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import tools.jackson.databind.ObjectMapper;

/**
 * This is {@link RestfulPasswordSynchronizationAuthenticationPostProcessor}.
 *
 * @author Misagh Moayyed
 * @since 7.2.0
 */
@Slf4j
@RequiredArgsConstructor
public class RestfulPasswordSynchronizationAuthenticationPostProcessor implements AuthenticationPostProcessor {
    private static final ObjectMapper MAPPER = JacksonObjectMapperFactory.builder()
        .defaultTypingEnabled(false).build().toObjectMapper();

    private final ExecutorService executorService = Executors.newVirtualThreadPerTaskExecutor();
    
    private final RestfulPasswordSynchronizationProperties properties;

    /**
     * Send the username and password to the endpoint. Both are read on the calling thread, also when the request is
     * sent asynchronously: the ticket-granting ticket built right after the authentication clears the password of
     * the credential.
     *
     * @param builder     the authentication builder
     * @param transaction the authentication transaction
     */
    @Override
    public void process(final AuthenticationBuilder builder, final AuthenticationTransaction transaction) {
        val credential = transaction.getPrimaryCredential();
        if (credential.isEmpty() || !(credential.get() instanceof final UsernamePasswordCredential primaryCredential)) {
            LOGGER.warn("Current authentication transaction does not have a username and password credential");
            return;
        }
        val username = primaryCredential.getId();
        val password = StringUtils.defaultString(primaryCredential.toPassword());
        if (properties.isAsynchronous()) {
            executorService.execute(() -> synchronize(username, password));
        } else {
            synchronize(username, password);
        }
    }

    private void synchronize(final String username, final String password) {
        HttpResponse response = null;
        try {
            val entity = MAPPER.writeValueAsString(Map.of("username", username, "password", password));
            val headers = CollectionUtils.<String, String>wrap(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
            headers.putAll(properties.getHeaders());
            val exec = HttpExecutionRequest.builder()
                .url(properties.getUrl())
                .basicAuthUsername(properties.getBasicAuthUsername())
                .basicAuthPassword(properties.getBasicAuthPassword())
                .maximumRetryAttempts(properties.getMaximumRetryAttempts())
                .method(HttpMethod.POST)
                .entity(entity)
                .headers(headers)
                .build();
            response = HttpUtils.execute(exec);
        } catch (final Exception e) {
            LoggingUtils.error(LOGGER, e);
        } finally {
            HttpUtils.close(response);
        }
    }

    @Override
    public boolean supports(final Credential credential) {
        return credential instanceof UsernamePasswordCredential;
    }
}
