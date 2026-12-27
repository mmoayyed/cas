package org.apereo.cas.audit.spi.resource;

import module java.base;
import org.apereo.cas.authentication.AuthenticationServiceSelectionPlan;
import org.apereo.cas.authentication.AuthenticationTransaction;
import org.apereo.cas.authentication.Credential;
import org.apereo.cas.authentication.RegisteredServiceAwareAuthenticationTransaction;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.configuration.model.core.audit.AuditEngineProperties;
import org.apereo.cas.util.AopUtils;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.DigestUtils;
import org.apereo.cas.util.function.FunctionUtils;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.apereo.inspektr.audit.AuditTrailManager.AuditFormats;
import org.apereo.inspektr.audit.spi.AuditResourceResolver;
import org.aspectj.lang.JoinPoint;
import org.jspecify.annotations.Nullable;

/**
 * Converts the Credential object into a String resource identifier.
 *
 * @author Scott Battaglia
 * @since 3.1.2
 */
@RequiredArgsConstructor
public class CredentialsAsFirstParameterResourceResolver implements AuditResourceResolver {
    protected final AuthenticationServiceSelectionPlan serviceSelectionStrategy;
    protected final AuditEngineProperties properties;

    @Override
    public String[] resolveFrom(final JoinPoint joinPoint, @Nullable final Object retval) {
        return toResources(AopUtils.unWrapJoinPoint(joinPoint).getArgs());
    }

    @Override
    public String[] resolveFrom(final JoinPoint joinPoint, final Exception exception) {
        return toResources(AopUtils.unWrapJoinPoint(joinPoint).getArgs());
    }

    /**
     * The application signed in to, by its id, when the authentication knows it.
     *
     * @param joinPoint   the join point
     * @param returnValue the returned value
     * @return the id of the registered service, or null
     */
    @Override
    public @Nullable String resolveTarget(final JoinPoint joinPoint, @Nullable final Object returnValue) {
        return toTarget(AopUtils.unWrapJoinPoint(joinPoint).getArgs());
    }

    @Override
    public @Nullable String resolveTarget(final JoinPoint joinPoint, final Exception exception) {
        return toTarget(AopUtils.unWrapJoinPoint(joinPoint).getArgs());
    }

    protected @Nullable String toTarget(final Object[] args) {
        if (args.length > 0 && args[0] instanceof final RegisteredServiceAwareAuthenticationTransaction transaction) {
            val registeredService = transaction.getRegisteredService();
            return registeredService != null ? String.valueOf(registeredService.getId()) : null;
        }
        return null;
    }

    /**
     * Record the credentials by their {@link Object#toString()}, in the JSON format as well, never as serialized objects:
     * credentials leave their secrets (passwords, one-time codes, tokens of identity providers) out of
     * {@code toString()}, while their properties, such as the pac4j credentials of delegated authentication, may hold them.
     *
     * @param args the arguments of the audited method
     * @return the resources
     */
    protected String[] toResources(final Object[] args) {
        val object = args[0];
        if (object instanceof final AuthenticationTransaction transaction) {
            return new String[]{tranactionToResourceString(transaction)};
        }
        val resource = object instanceof final Credential credential ? credential.toString() : object;
        return new String[]{toResourceString(CollectionUtils.wrap(resource))};
    }

    protected String tranactionToResourceString(final AuthenticationTransaction transaction) {
        val credentials = transaction.getCredentials()
            .stream()
            .map(Credential::toString)
            .collect(Collectors.toList());
        val payload = CollectionUtils.wrap("credential", credentials);
        if (transaction instanceof final RegisteredServiceAwareAuthenticationTransaction rsat) {
            FunctionUtils.doIfNotNull(rsat.getRegisteredService(), registeredService -> {
                payload.put("registeredServiceUrl", registeredService.getServiceId());
                payload.put("registeredServiceId", registeredService.getId());
                payload.put("registeredServiceFriendlyName", registeredService.getFriendlyName());
                payload.put("registeredServiceName", registeredService.getName());
                payload.put("service", getServiceId(transaction.getService()));
            });
        }
        val auditFormat = AuditFormats.valueOf(properties.getAuditFormat().name());
        return auditFormat.serialize(payload);
    }

    protected String toResourceString(final Object credential) {
        val auditFormat = AuditFormats.valueOf(properties.getAuditFormat().name());
        return auditFormat.serialize(credential);
    }

    private String getServiceId(final Service givenService) throws Throwable {
        val service = Objects.requireNonNull(serviceSelectionStrategy.resolveService(givenService));
        return DigestUtils.abbreviate(service.getId(), properties.getAbbreviationLength());
    }
}
