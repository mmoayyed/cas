package org.apereo.cas.services.web.support;

import module java.base;
import org.apereo.cas.audit.AuditableContext;
import org.apereo.cas.audit.AuditableExecution;
import org.apereo.cas.authentication.AuthenticationServiceSelectionPlan;
import org.apereo.cas.authentication.principal.WebApplicationService;
import org.apereo.cas.services.RegisteredService;
import org.apereo.cas.services.RegisteredServiceProperty.RegisteredServiceProperties;
import org.apereo.cas.services.ServicesManager;
import org.apereo.cas.services.UnauthorizedServiceException;
import org.apereo.cas.web.support.ArgumentExtractor;
import org.apereo.cas.web.support.filters.ResponseHeadersEnforcementFilter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.BooleanUtils;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.autoconfigure.endpoint.web.WebEndpointProperties;
import org.springframework.http.HttpStatus;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link RegisteredServiceResponseHeadersEnforcementFilter}. A filter extension that looks at the properties of a
 * registered service to determine if headers should be injected into the response.
 *
 * @author Misagh Moayyed
 * @since 5.3.0
 */
@RequiredArgsConstructor
@Slf4j
public class RegisteredServiceResponseHeadersEnforcementFilter extends ResponseHeadersEnforcementFilter {
    private final ObjectProvider<ServicesManager> servicesManagerProvider;

    private final ObjectProvider<ArgumentExtractor> argumentExtractor;

    private final ObjectProvider<AuthenticationServiceSelectionPlan> authenticationRequestServiceSelectionStrategies;

    private final ObjectProvider<AuditableExecution> registeredServiceAccessStrategyEnforcer;

    private final WebEndpointProperties webEndpointProperties;

    private static String getStringProperty(final Optional<RegisteredService> result,
                                            final RegisteredServiceProperties property) {
        if (result.isPresent()) {
            val registeredService = result.get();
            LOGGER.trace("Resolved registered service [{}] from request to enforce response headers", registeredService);
            val properties = registeredService.getProperties();
            if (!properties.containsKey(property.getPropertyName())) {
                LOGGER.trace("Resolved registered service [{}] from request does not contain a property definition for [{}]",
                    registeredService.getName(), property.getPropertyName());
                return null;
            }
            val prop = properties.get(property.getPropertyName());
            return prop.value();
        }
        LOGGER.trace("Resolved registered service from request can not be located");
        return null;
    }

    /**
     * The definition of the service decides whether a header is inserted; when it does not mention the header, the
     * settings of the filter apply.
     *
     * @param registeredService the registered service
     * @param property          the property that turns the header on or off
     * @param insertHeader      inserts the header, even when the settings of the filter turn it off
     * @param otherwise         applies the settings of the filter
     */
    private static void insertHeaderIfAllowed(final Optional<RegisteredService> registeredService,
                                              final RegisteredServiceProperties property,
                                              final Runnable insertHeader, final Runnable otherwise) {
        val propertyValue = getStringProperty(registeredService, property);
        if (propertyValue == null) {
            otherwise.run();
        } else if (BooleanUtils.toBoolean(propertyValue)) {
            insertHeader.run();
        } else {
            LOGGER.trace("Response header is disabled by the service definition via [{}]", property.getPropertyName());
        }
    }

    /**
     * Extract the service from the request. A service the argument extractor refuses, such as an HTTP URL
     * with user information, is handled like an unauthorized service: the response is marked as forbidden,
     * the exception is recorded as the error of the request and the chain goes on so the request is answered
     * with the CAS error view rather than an empty error response.
     *
     * @param httpServletResponse the response
     * @param httpServletRequest  the request
     * @return the service, or null when the request has none or it is refused
     */
    private @Nullable WebApplicationService extractService(final HttpServletResponse httpServletResponse,
                                                           final HttpServletRequest httpServletRequest) {
        try {
            return argumentExtractor.getObject().extractService(httpServletRequest);
        } catch (final UnauthorizedServiceException e) {
            LOGGER.warn("Service in the request is not accepted: [{}]", e.getMessage());
            httpServletResponse.setStatus(HttpStatus.FORBIDDEN.value());
            httpServletRequest.setAttribute(RequestDispatcher.ERROR_EXCEPTION, e);
            return null;
        }
    }

    @Override
    protected Optional<RegisteredService> prepareFilterBeforeExecution(final HttpServletResponse httpServletResponse,
                                                                       final HttpServletRequest httpServletRequest)
            throws Throwable {
        val basePath = webEndpointProperties.getBasePath();
        if (httpServletRequest.getRequestURI().contains(basePath)) {
            return Optional.empty();
        }
        
        val service = extractService(httpServletResponse, httpServletRequest);
        if (service != null) {
            LOGGER.trace("Attempting to resolve service for [{}]", service);
            val resolved = authenticationRequestServiceSelectionStrategies.getObject().resolveService(service);
            val servicesManager = servicesManagerProvider.getObject();
            val registeredService = servicesManager.findServiceBy(resolved);
            val audit = AuditableContext
                .builder()
                .registeredService(registeredService)
                .service(service)
                .build();
            val accessResult = registeredServiceAccessStrategyEnforcer.getObject().execute(audit);
            if (accessResult.isExecutionFailure()) {
                LOGGER.warn("Service [{}] is not authorized", resolved.getId());
                httpServletResponse.setStatus(HttpStatus.FORBIDDEN.value());
                httpServletRequest.setAttribute(RequestDispatcher.ERROR_EXCEPTION, accessResult.getException().orElse(null));
                return Optional.empty();
            }
            return Optional.ofNullable(registeredService);
        }
        return Optional.empty();
    }

    @Override
    protected void decideInsertContentSecurityPolicyHeader(final HttpServletResponse httpServletResponse,
                                                           final HttpServletRequest httpServletRequest,
                                                           final Optional<RegisteredService> result) {
        insertHeaderIfAllowed(result, RegisteredServiceProperties.HTTP_HEADER_ENABLE_CONTENT_SECURITY_POLICY,
            () -> insertContentSecurityPolicyHeader(httpServletResponse, httpServletRequest),
            () -> super.decideInsertContentSecurityPolicyHeader(httpServletResponse, httpServletRequest, result));
    }

    @Override
    protected void decideInsertXSSProtectionHeader(final HttpServletResponse httpServletResponse,
                                                   final HttpServletRequest httpServletRequest,
                                                   final Optional<RegisteredService> result) {
        insertHeaderIfAllowed(result, RegisteredServiceProperties.HTTP_HEADER_ENABLE_XSS_PROTECTION,
            () -> insertXSSProtectionHeader(httpServletResponse, httpServletRequest),
            () -> super.decideInsertXSSProtectionHeader(httpServletResponse, httpServletRequest, result));
    }

    @Override
    protected void decideInsertXFrameOptionsHeader(final HttpServletResponse httpServletResponse,
                                                   final HttpServletRequest httpServletRequest,
                                                   final Optional<RegisteredService> result) {
        insertHeaderIfAllowed(result, RegisteredServiceProperties.HTTP_HEADER_ENABLE_XFRAME_OPTIONS,
            () -> insertXFrameOptionsHeader(httpServletResponse, httpServletRequest,
                getStringProperty(result, RegisteredServiceProperties.HTTP_HEADER_XFRAME_OPTIONS)),
            () -> super.decideInsertXFrameOptionsHeader(httpServletResponse, httpServletRequest, result));
    }

    @Override
    protected void decideInsertXContentTypeOptionsHeader(final HttpServletResponse httpServletResponse,
                                                         final HttpServletRequest httpServletRequest,
                                                         final Optional<RegisteredService> result) {
        insertHeaderIfAllowed(result, RegisteredServiceProperties.HTTP_HEADER_ENABLE_XCONTENT_OPTIONS,
            () -> insertXContentTypeOptionsHeader(httpServletResponse, httpServletRequest),
            () -> super.decideInsertXContentTypeOptionsHeader(httpServletResponse, httpServletRequest, result));
    }

    @Override
    protected void decideInsertCacheControlHeader(final HttpServletResponse httpServletResponse,
                                                  final HttpServletRequest httpServletRequest,
                                                  final Optional<RegisteredService> result) {
        insertHeaderIfAllowed(result, RegisteredServiceProperties.HTTP_HEADER_ENABLE_CACHE_CONTROL,
            () -> insertCacheControlHeader(httpServletResponse, httpServletRequest),
            () -> super.decideInsertCacheControlHeader(httpServletResponse, httpServletRequest, result));
    }

    @Override
    protected void decideInsertStrictTransportSecurityHeader(final HttpServletResponse httpServletResponse,
                                                             final HttpServletRequest httpServletRequest,
                                                             final Optional<RegisteredService> result) {
        insertHeaderIfAllowed(result, RegisteredServiceProperties.HTTP_HEADER_ENABLE_STRICT_TRANSPORT_SECURITY,
            () -> insertStrictTransportSecurityHeader(httpServletResponse, httpServletRequest,
                StringUtils.defaultIfBlank(getStringProperty(result, RegisteredServiceProperties.HTTP_HEADER_STRICT_TRANSPORT_SECURITY),
                    getStrictTransportSecurityHeader())),
            () -> super.decideInsertStrictTransportSecurityHeader(httpServletResponse, httpServletRequest, result));
    }
}
