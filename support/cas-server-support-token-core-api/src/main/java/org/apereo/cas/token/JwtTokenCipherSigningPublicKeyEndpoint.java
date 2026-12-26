package org.apereo.cas.token;

import module java.base;
import org.apereo.cas.authentication.principal.ServiceFactory;
import org.apereo.cas.authentication.principal.WebApplicationService;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.services.RegisteredService;
import org.apereo.cas.services.RegisteredServiceAccessStrategyUtils;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.services.UnauthorizedServiceException;
import org.apereo.cas.token.cipher.RegisteredServiceJwtTicketCipherExecutor;
import org.apereo.cas.util.crypto.CipherExecutor;
import org.apereo.cas.web.BaseCasActuatorEndpoint;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.actuate.endpoint.Access;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.web.WebEndpointResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

/**
 * This is {@link JwtTokenCipherSigningPublicKeyEndpoint}.
 *
 * @author Misagh Moayyed
 * @since 6.1.0
 */
@Slf4j
@Endpoint(id = "jwtTicketSigningPublicKey", defaultAccess = Access.NONE)
public class JwtTokenCipherSigningPublicKeyEndpoint extends BaseCasActuatorEndpoint {
    /**
     * The body of the answer for an application CAS refuses.
     */
    public static final String REFUSED_APPLICATION = "CAS refuses this application";

    private final CipherExecutor tokenCipherExecutor;

    private final ServicesManager servicesManager;

    private final ServiceFactory<WebApplicationService> webApplicationServiceFactory;

    public JwtTokenCipherSigningPublicKeyEndpoint(final CasConfigurationProperties casProperties,
                                                  final CipherExecutor tokenCipherExecutor,
                                                  final ServicesManager servicesManager,
                                                  final ServiceFactory<WebApplicationService> webApplicationServiceFactory) {
        super(casProperties);
        this.tokenCipherExecutor = tokenCipherExecutor;
        this.servicesManager = servicesManager;
        this.webApplicationServiceFactory = webApplicationServiceFactory;
    }

    /**
     * Fetch the public key that verifies signed JWT service tickets: the key of the application named by a service URL
     * it matches or by its id, when the application signs with a key of its own, otherwise the key of CAS.
     *
     * @param service the service URL that names the application, if any
     * @param id      the id of the application, if any; it is used when no service URL is given
     * @return the public key as PEM, empty when the signing key is not an RSA key; {@code 403} with
     *     {@value #REFUSED_APPLICATION} as its body when CAS refuses the application (unknown, disabled, expired or outside its
     *     access window), which tells it apart from a refusal of the endpoint itself
     * @throws Exception the exception
     */
    @ReadOperation(produces = MediaType.TEXT_PLAIN_VALUE)
    @Operation(summary = "Get public key for signing operations", parameters = {
        @Parameter(name = "service", required = false, description = "The service to look up"),
        @Parameter(name = "id", required = false, description = "The id of the registered service to look up")
    })
    public WebEndpointResponse<String> fetchPublicKey(
        @Nullable
        final String service,
        @Nullable
        final Long id)
            throws Exception {
        try {
            return new WebEndpointResponse<>(publicKeyOf(findRegisteredService(service, id)));
        } catch (final UnauthorizedServiceException e) {
            LOGGER.debug("No public key for a refused application: [{}]", e.getMessage());
            return new WebEndpointResponse<>(REFUSED_APPLICATION, HttpStatus.FORBIDDEN.value());
        }
    }

    /**
     * The public key that verifies the tickets of the application, or of CAS when none is given.
     *
     * @param registeredService the application, if any
     * @return the public key as PEM, empty when the signing key is not an RSA key
     * @throws Exception the exception
     */
    private String publicKeyOf(final @Nullable RegisteredService registeredService) throws Exception {
        var signingKey = tokenCipherExecutor.getSigningKey();
        if (registeredService != null) {
            val cipher = new RegisteredServiceJwtTicketCipherExecutor().findTokenTicketCipherExecutorForService(registeredService);
            if (cipher.isPresent() && cipher.get().isEnabled()) {
                signingKey = cipher.get().getSigningKey();
            }
        }

        if (signingKey instanceof final RSAPrivateCrtKey rsaSigningKey) {
            val factory = KeyFactory.getInstance("RSA");
            val publicKey = factory.generatePublic(new RSAPublicKeySpec(rsaSigningKey.getModulus(), rsaSigningKey.getPublicExponent()));
            val writer = new StringWriter();
            try (val pemWriter = new JcaPEMWriter(writer)) {
                pemWriter.writeObject(publicKey);
                pemWriter.flush();
            }
            return writer.toString();
        }
        return StringUtils.EMPTY;
    }

    /**
     * The application whose key is asked for: the one a service URL matches, whose access must be allowed, or the one
     * with the given id, or none when neither is given.
     *
     * @param service the service URL, if any
     * @param id      the id of the application, if any
     * @return the application, or null when none is asked for
     */
    private @Nullable RegisteredService findRegisteredService(final @Nullable String service, final @Nullable Long id) {
        if (StringUtils.isNotBlank(service)) {
            val webApplicationService = webApplicationServiceFactory.createService(service);
            val registeredService = servicesManager.findServiceBy(webApplicationService);
            RegisteredServiceAccessStrategyUtils.ensureServiceAccessIsAllowed(webApplicationService, registeredService);
            return Objects.requireNonNull(registeredService);
        }
        if (id != null) {
            val registeredService = servicesManager.findServiceBy(id);
            RegisteredServiceAccessStrategyUtils.ensureServiceAccessIsAllowed(registeredService);
            return Objects.requireNonNull(registeredService);
        }
        return null;
    }
}
