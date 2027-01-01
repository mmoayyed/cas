package org.apereo.cas.support.spnego.authentication.handler.support;

import module java.base;
import org.apereo.cas.authentication.AuthenticationHandlerExecutionResult;
import org.apereo.cas.authentication.Credential;
import org.apereo.cas.authentication.DefaultAuthenticationHandlerExecutionResult;
import org.apereo.cas.authentication.handler.support.AbstractPreAndPostProcessingAuthenticationHandler;
import org.apereo.cas.authentication.principal.Principal;
import org.apereo.cas.authentication.principal.PrincipalFactory;
import org.apereo.cas.authentication.principal.PrincipalNameTransformerUtils;
import org.apereo.cas.authentication.principal.Service;
import org.apereo.cas.configuration.model.support.spnego.SpnegoAuthenticationProperties;
import org.apereo.cas.configuration.model.support.spnego.SpnegoProperties;
import org.apereo.cas.configuration.support.Beans;
import org.apereo.cas.support.spnego.authentication.principal.SpnegoCredential;
import org.apereo.cas.util.RegexUtils;
import com.google.common.base.Splitter;
import jcifs.spnego.Authentication;
import jcifs.spnego.AuthenticationException;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;
import javax.security.auth.kerberos.KerberosPrincipal;

/**
 * Implementation of an AuthenticationHandler for SPNEGO supports. This Handler
 * support both NTLM and Kerberos. NTLM is disabled by default.
 *
 * @author Arnaud Lesueur
 * @author Marc-Antoine Garrigue
 * @author Scott Battaglia
 * @author Marvin S. Addison
 * @since 3.1
 */
@Slf4j
public class JcifsSpnegoAuthenticationHandler extends AbstractPreAndPostProcessingAuthenticationHandler {

    private final BlockingQueue<List<Authentication>> authenticationsPool;

    private final SpnegoProperties spnegoProperties;

    public JcifsSpnegoAuthenticationHandler(final SpnegoProperties spnegoProperties,
                                            final PrincipalFactory principalFactory,
                                            final BlockingQueue<List<Authentication>> authenticationsPool) {
        super(spnegoProperties.getName(), principalFactory, spnegoProperties.getOrder());
        this.spnegoProperties = spnegoProperties;
        this.authenticationsPool = authenticationsPool;
        this.principalNameTransformer = PrincipalNameTransformerUtils.newPrincipalNameTransformer(spnegoProperties.getPrincipalTransformation());
    }

    @Override
    protected AuthenticationHandlerExecutionResult doAuthentication(final Credential credential, final Service service) throws Throwable {
        val spnegoCredential = (SpnegoCredential) credential;
        if (!spnegoProperties.isNtlmAllowed() && spnegoCredential.isNtlm()) {
            throw new FailedLoginException("NTLM not allowed");
        }

        try {
            LOGGER.debug("Waiting for connection to validate SPNEGO Token");
            val poolTimeoutInMilliseconds = Beans.newDuration(spnegoProperties.getPoolTimeout()).toMillis();
            val authentications = authenticationsPool.poll(poolTimeoutInMilliseconds, TimeUnit.MILLISECONDS);
            if (authentications != null) {
                try {
                    return doInternalAuthentication(authentications, spnegoCredential, service);
                } finally {
                    authenticationsPool.add(authentications);
                    LOGGER.debug("Returned connection to pool");
                }
            }
            throw new FailedLoginException("Cannot get connection from pool to validate SPNEGO Token");
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            throw new FailedLoginException("Thread interrupted while waiting for connection to validate SPNEGO Token");
        }
    }

    protected AuthenticationHandlerExecutionResult doInternalAuthentication(final List<Authentication> authentications,
                                                                            final SpnegoCredential spnegoCredential, final Service service)
            throws Throwable {
        var principal = (java.security.Principal) null;
        var nextToken = (byte[]) null;
        val it = authentications.iterator();
        while (nextToken == null && it.hasNext()) {
            try {
                val authentication = it.next();
                authentication.reset();
                LOGGER.debug("Processing SPNEGO authentication");
                authentication.process(spnegoCredential.getInitToken());
                principal = authentication.getPrincipal();
                LOGGER.debug("Authenticated SPNEGO principal [{}]. Retrieving the next token for authentication...",
                    Optional.ofNullable(principal).map(java.security.Principal::getName).orElse(null));
                nextToken = authentication.getNextToken();
            } catch (final AuthenticationException e) {
                LOGGER.debug("Processing SPNEGO authentication failed with exception", e);
                if (!it.hasNext()) {
                    throw new FailedLoginException(e.getMessage());
                }
            }
        }

        if (nextToken != null) {
            LOGGER.debug("Setting nextToken in credential");
            spnegoCredential.setNextToken(nextToken);
        } else {
            LOGGER.debug("nextToken is null");
        }
        var success = false;
        if (principal != null) {
            if (spnegoCredential.isNtlm()) {
                LOGGER.debug("NTLM Credential is valid for user [{}]", principal.getName());
            } else {
                LOGGER.debug("Kerberos Credential is valid for user [{}]", principal.getName());
            }
            spnegoCredential.setPrincipal(getPrincipal(principal.getName(), spnegoCredential.isNtlm()));
            success = true;
        }
        if (!success) {
            throw new FailedLoginException("Principal is null, the processing of the SPNEGO Token failed");
        }
        return new DefaultAuthenticationHandlerExecutionResult(this, spnegoCredential, spnegoCredential.getPrincipal());
    }

    @Override
    public boolean supports(final Credential credential) {
        return credential instanceof SpnegoCredential;
    }

    @Override
    public boolean supports(final Class<? extends Credential> clazz) {
        return SpnegoCredential.class.isAssignableFrom(clazz);
    }

    /**
     * Create the principal from the authenticated name.
     * Unless the domain name is to be kept, the realm or domain is removed only when it is
     * one that CAS is configured for: the Kerberos realm, the default realm of the Kerberos
     * configuration, the realm of a service principal or a JCIFS domain. A name from any other realm or domain keeps it, so that it cannot
     * be mistaken for a local account with the same name. The principal transformation of SPNEGO then applies to the name.
     *
     * @param name   the authenticated name
     * @param isNtlm whether the name comes from NTLM
     * @return the principal
     * @throws Throwable the throwable
     */
    protected @Nullable Principal getPrincipal(final String name, final boolean isNtlm) throws Throwable {
        if (spnegoProperties.isPrincipalWithDomainName()) {
            return createPrincipal(name);
        }
        if (isNtlm) {
            if (RegexUtils.createPattern("\\S+\\\\\\S+").matcher(name).matches()) {
                val splitList = Splitter.on(RegexUtils.createPattern("\\\\")).splitToList(name);
                if (splitList.size() == 2 && isLocalDomain(splitList.getFirst())) {
                    return createPrincipal(splitList.get(1));
                }
            }
            return createPrincipal(name);
        }
        val realmIndex = name.lastIndexOf('@');
        if (realmIndex > 0 && isLocalRealm(name.substring(realmIndex + 1))) {
            return createPrincipal(name.substring(0, realmIndex));
        }
        return createPrincipal(name);
    }

    /**
     * Create the principal from the name, once the principal transformation of SPNEGO has applied to it. A
     * transformation that leaves no name, such as a pattern whose group matches nothing, fails the authentication rather
     * than produce a principal without a name.
     *
     * @param name the name
     * @return the principal
     * @throws Throwable the throwable
     */
    private @Nullable Principal createPrincipal(final String name) throws Throwable {
        val transformed = principalNameTransformer.transform(name);
        if (StringUtils.isBlank(transformed)) {
            throw new AccountNotFoundException("Transformed principal name is blank");
        }
        return principalFactory.createPrincipal(transformed);
    }

    private boolean isLocalRealm(final String realm) {
        return Stream.concat(Stream.of(spnegoProperties.getSystem().getKerberosRealm(), getDefaultKerberosRealm()),
                spnegoProperties.getProperties()
                    .stream()
                    .map(SpnegoAuthenticationProperties::getJcifsServicePrincipal)
                    .map(servicePrincipal -> StringUtils.substringAfterLast(servicePrincipal, "@")))
            .filter(StringUtils::isNotBlank)
            .anyMatch(localRealm -> Strings.CI.equals(localRealm, realm));
    }

    /**
     * The default realm of the Kerberos configuration, such as the default realm of the Kerberos configuration file.
     *
     * @return the default realm, or blank when there is none
     */
    private static String getDefaultKerberosRealm() {
        try {
            return new KerberosPrincipal("cas").getRealm();
        } catch (final Exception e) {
            LOGGER.trace("No default Kerberos realm is available: [{}]", e.getMessage());
            return StringUtils.EMPTY;
        }
    }

    private boolean isLocalDomain(final String domain) {
        return spnegoProperties.getProperties()
            .stream()
            .map(SpnegoAuthenticationProperties::getJcifsDomain)
            .filter(StringUtils::isNotBlank)
            .anyMatch(localDomain -> Strings.CI.equals(localDomain, domain));
    }
}
