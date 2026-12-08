package org.apereo.cas.mcp.prompts;

import module java.base;
import org.apereo.cas.mcp.CasMcpEvaluationContextFactory;
import org.apereo.cas.services.ServicesManager;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpArg;
import org.springframework.ai.mcp.annotation.McpComplete;
import org.springframework.ai.mcp.annotation.McpPrompt;
import org.springframework.beans.PropertyAccessorFactory;
import org.springframework.security.access.prepost.PreAuthorize;

/**
 * This is {@link CasMcpPrompts}, the prompts the MCP server offers: ready-made instructions that walk an agent through a
 * common troubleshooting or onboarding task with the tools of CAS. Prompts only suggest which tools to call; they change
 * nothing, and the tools they name keep their own role checks. The client id argument of the audit prompt is completed
 * from the registered OAuth and OpenID Connect clients, read by property name so OAuth support may be left out of the build,
 * and the application URL of the prompt that diagnoses a failed login from the URL each registered service's expression
 * starts with.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@RequiredArgsConstructor
public class CasMcpPrompts {
    /**
     * The name of the prompt that diagnoses a failed login.
     */
    public static final String DIAGNOSE_LOGIN_FAILURE = "diagnoseLoginFailure";

    /**
     * The name of the prompt that onboards a SAML2 service provider.
     */
    public static final String ONBOARD_SAML_SERVICE_PROVIDER = "onboardSamlServiceProvider";

    /**
     * The name of the prompt that audits an OpenID Connect client.
     */
    public static final String AUDIT_OIDC_CLIENT = "auditOidcClient";

    /**
     * The name of the prompt that onboards an OpenID Connect client.
     */
    public static final String ONBOARD_OIDC_CLIENT = "onboardOidcClient";

    /**
     * The name of the prompt that responds to a compromised account.
     */
    public static final String RESPOND_TO_COMPROMISED_ACCOUNT = "respondToCompromisedAccount";

    /**
     * The name of the prompt that reviews the health of the deployment.
     */
    public static final String DEPLOYMENT_HEALTH_REVIEW = "deploymentHealthReview";

    private static final int MAX_COMPLETIONS = 100;

    private static final String READ_ONLY = "Do not call tools that change CAS unless I ask you to. Tools that are not "
        + "available in this deployment can be skipped; say which ones were skipped.";

    private final ServicesManager servicesManager;

    /**
     * Diagnose why a person cannot log into an application.
     *
     * @param username the username
     * @param service  the application URL
     * @return the prompt
     */
    @McpPrompt(name = DIAGNOSE_LOGIN_FAILURE, title = "Diagnose Login Failure",
        description = "Find out why a person cannot log into an application, with the tools of CAS, and suggest a fix.")
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public McpSchema.GetPromptResult diagnoseLoginFailure(
        @McpArg(name = "username", description = "The username of the person who cannot log in", required = true)
        final String username,
        @McpArg(name = "service", description = "The URL of the application, such as the service parameter sent to CAS",
            required = false)
        @Nullable final String service) {
        val application = StringUtils.isNotBlank(service) ? "the application " + service : "an application";
        val text = """
            The person %s cannot log into %s with CAS. Find out why, step by step:
            1. Call describeDeployment to learn what this CAS server runs.
            2. Call findPerson for %s to check that CAS finds the person and resolves their attributes.
            3. Call findThrottledLogins and findAuthenticationEvents for the person to look for locked out or failed attempts,
               and findAuditRecords for recent authentication and ticket events.
            4. Call explainLogin for the person and the application to see which step would stop the login: the registered
               service, access strategy, risk, multifactor authentication, interrupts or attribute release. Follow up with
               evaluateAccess, evaluateMultifactorTriggers or previewAttributeRelease on the step that fails.
            5. Call findSessions for the person to see their current single sign-on sessions.
            Then explain the most likely cause in a few sentences, citing what the tools returned, and suggest the change
            that would fix it, such as a service definition change or releasing throttled logins. %s
            """.formatted(username, application, username, READ_ONLY);
        return prompt("Diagnose why " + username + " cannot log into " + application, text);
    }

    /**
     * Onboard a SAML2 service provider.
     *
     * @param entityId         the entity id of the service provider
     * @param metadataLocation where its metadata is published
     * @return the prompt
     */
    @McpPrompt(name = ONBOARD_SAML_SERVICE_PROVIDER, title = "Onboard SAML2 Service Provider",
        description = "Check the metadata of a SAML2 service provider and draft a CAS service definition for it.")
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public McpSchema.GetPromptResult onboardSamlServiceProvider(
        @McpArg(name = "entityId", description = "The entity id of the SAML2 service provider", required = true)
        final String entityId,
        @McpArg(name = "metadataLocation", description = "Where the metadata of the service provider is published, "
            + "such as a URL", required = false)
        @Nullable final String metadataLocation) {
        val metadata = StringUtils.isNotBlank(metadataLocation)
            ? "Its metadata is published at " + metadataLocation + '.'
            : "Ask me where its metadata is published if no registration has it.";
        val text = """
            I want CAS to act as the SAML2 identity provider for the service provider %s. %s
            1. Call searchServices and findService to check whether a registered service already matches the entity id,
               and resolveSamlMetadata to read its metadata: signing and encryption certificates and their expiry,
               assertion consumer service endpoints, single logout endpoints and requested name id formats.
            2. Call describeDeployment and findAttributeDefinitions to learn which attributes CAS can release.
            3. Draft a registered service definition as JSON with the @class org.apereo.cas.support.saml.services.SamlRegisteredService,
               the entity id as an exact regular expression, the metadata location, a name id format the service provider
               accepts and an attribute release policy that releases only what it needs; leave the id out.
            4. Call validateServiceDefinition with the draft and fix what it reports.
            Show me the definition and what you found in the metadata, such as expiring certificates. Save it with
            saveServiceDefinition only when I ask. %s
            """.formatted(entityId, metadata, READ_ONLY);
        return prompt("Onboard the SAML2 service provider " + entityId, text);
    }

    /**
     * Audit an OpenID Connect client.
     *
     * @param clientId the client id
     * @return the prompt
     */
    @McpPrompt(name = AUDIT_OIDC_CLIENT, title = "Audit OpenID Connect Client",
        description = "Review the registration, keys, secrets and tokens of an OpenID Connect or OAuth client and report risks.")
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public McpSchema.GetPromptResult auditOidcClient(
        @McpArg(name = "clientId", description = "The client id of the OpenID Connect or OAuth client", required = true)
        final String clientId) {
        val text = """
            Audit the OpenID Connect or OAuth client %s registered with CAS:
            1. Call findOidcClient for the client: redirect URIs, grant and response types, scopes, client authentication
               method, PKCE, consent, token lifetimes, audience and allowed resources.
            2. Call listJwksKeys and checkOidcClientResource for the resources it uses, and explainExpiration for its
               registered service to see how long its codes and tokens live.
            3. Call findOAuthTokens for the client to see the tokens it holds, and findAuditRecords for its recent activity.
            4. Call previewAttributeRelease for a typical person to see which claims it receives.
            Report the risks you find, most serious first, such as wildcard or plain HTTP redirect URIs, the implicit or
            password grant, a public client without PKCE, client secrets that never expire, long-lived refresh tokens, broad
            scopes or more claims than it needs, with the change that would address each. %s
            """.formatted(clientId, READ_ONLY);
        return prompt("Audit the OpenID Connect client " + clientId, text);
    }

    /**
     * Onboard an OpenID Connect client.
     *
     * @param clientName   the name of the client
     * @param redirectUris the redirect URIs of the client
     * @return the prompt
     */
    @McpPrompt(name = ONBOARD_OIDC_CLIENT, title = "Onboard OpenID Connect Client",
        description = "Draft a CAS service definition for a new OpenID Connect or OAuth client, checked against what this CAS "
            + "server supports.")
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public McpSchema.GetPromptResult onboardOidcClient(
        @McpArg(name = "clientName", description = "The name of the application", required = true)
        final String clientName,
        @McpArg(name = "redirectUris", description = "The redirect URIs of the application, separated by spaces", required = false)
        @Nullable final String redirectUris) {
        val redirects = StringUtils.isNotBlank(redirectUris)
            ? "Its redirect URIs are " + redirectUris + '.'
            : "Ask me for its redirect URIs before drafting the definition.";
        val text = """
            I want to register the application %s with CAS as an OpenID Connect client. %s
            1. Call searchServices and findOidcClient to check whether a registered client already covers the application.
            2. Read the resource cas://oidc/discovery to learn the scopes, claims, grant types, response types and client
               authentication methods this CAS server supports, and call describeDeployment and findAttributeDefinitions to
               learn which attributes it can release as claims.
            3. Ask me whether the application keeps a secret on a server (a confidential client) or runs in a browser or on a
               device (a public client), if I have not said so.
            4. Draft a registered service definition as JSON with the @class org.apereo.cas.services.OidcRegisteredService,
               a client id, the redirect URIs as an exact regular expression, the authorization_code grant with the code
               response type, refresh_token only if the application needs to stay signed in, the scopes it needs and no more,
               and for a public client the none token endpoint authentication method, which needs PKCE. Leave the id and the
               client secret out.
            5. Call validateServiceDefinition with the draft and fix what it reports.
            Show me the definition and explain each choice. Save it with saveServiceDefinition only when I ask; for a
            confidential client, rotateClientSecret then creates its secret and shows it once. Call lintServices after saving
            to check that it clashes with no other client. %s
            """.formatted(clientName, redirects, READ_ONLY);
        return prompt("Onboard the OpenID Connect client " + clientName, text);
    }

    /**
     * Respond to an account that may be compromised.
     *
     * @param username the username
     * @return the prompt
     */
    @McpPrompt(name = RESPOND_TO_COMPROMISED_ACCOUNT, title = "Respond to Compromised Account",
        description = "Investigate an account that may be compromised and, once I agree, take away the access it has.")
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public McpSchema.GetPromptResult respondToCompromisedAccount(
        @McpArg(name = "username", description = "The username of the person whose account may be compromised", required = true)
        final String username) {
        val text = """
            The account of %s may be compromised. Investigate first, then help me take its access away:
            1. Call findPerson for %s, and findAccountStatus to see whether the account is locked, expired or must change
               its password.
            2. Call findSessions, findAuthenticationEvents and findAuditRecords for the person to see where and when they
               logged in recently: unfamiliar client addresses, locations, browsers or times, and failed attempts. Call
               findThrottledLogins for signs of password guessing.
            3. Call findOAuthTokens for the tokens applications hold for the person, and findTrustedDevices,
               findWebAuthnDevices and findOneTimeTokenAccounts for the devices that let them pass multifactor authentication.
            4. Summarize what looks suspicious, citing what the tools returned, and what the person can still reach.
            Then propose calling revokeAccountAccess for %s, which ends their sessions, revokes their tokens and removes their
            trusted devices, and ask me whether to also remove their multifactor authentication devices, which locks them out
            until they register new ones. Call it only after I agree, and suggest that the person changes their password.
            Do not call any other tool that changes CAS. Tools that are not available in this deployment can be skipped; say
            which ones were skipped.
            """.formatted(username, username, username);
        return prompt("Respond to the possibly compromised account " + username, text);
    }

    /**
     * Review the health of the deployment.
     *
     * @return the prompt
     */
    @McpPrompt(name = DEPLOYMENT_HEALTH_REVIEW, title = "Deployment Health Review",
        description = "Review this CAS deployment for configuration risks, clashing services, keys due for rotation and "
            + "signs of trouble, and report what to fix first.")
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public McpSchema.GetPromptResult deploymentHealthReview() {
        val text = """
            Review the health of this CAS deployment:
            1. Call describeDeployment to learn what this CAS server runs, and getRegistryStatistics for the tickets and
               sessions it holds.
            2. Call lintServices to find registered services that clash, OAuth and OpenID Connect clients that cannot work as
               registered, and services that are expired or turned off.
            3. Call listJwksKeys to check that the OpenID Connect keystore has a current key and whether previous keys remain,
               and read cas://oidc/discovery for what the OpenID Connect provider advertises.
            4. For the SAML2 service providers that searchServices finds, call resolveSamlMetadata to find metadata that
               fails to resolve or certificates that have expired or expire soon.
            5. Call findThrottledLogins and findAuditRecords for recent failures, such as many failed logins or refused
               service tickets.
            Report the risks you find, most serious first, with the change that would address each, and say which checks
            could not run. %s
            """.formatted(READ_ONLY);
        return prompt("Review the health of this CAS deployment", text);
    }

    /**
     * Complete the client id of the prompt that audits an OpenID Connect client.
     *
     * @param argument the argument being completed
     * @return the matching client ids
     */
    @McpComplete(prompt = AUDIT_OIDC_CLIENT)
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public McpSchema.CompleteResult.CompleteCompletion completeClientId(final McpSchema.CompleteRequest.CompleteArgument argument) {
        val term = StringUtils.trimToEmpty(argument.value());
        val matches = servicesManager.getAllServices()
            .stream()
            .map(PropertyAccessorFactory::forBeanPropertyAccess)
            .filter(properties -> properties.isReadableProperty("clientId"))
            .map(properties -> properties.getPropertyValue("clientId"))
            .filter(Objects::nonNull)
            .map(Object::toString)
            .filter(clientId -> Strings.CI.startsWith(clientId, term))
            .sorted()
            .distinct()
            .toList();
        return new McpSchema.CompleteResult.CompleteCompletion(matches.stream().limit(MAX_COMPLETIONS).toList(),
            matches.size(), matches.size() > MAX_COMPLETIONS);
    }

    /**
     * Complete the application URL of the prompt that diagnoses a failed login. Registered services name their
     * applications with regular expressions, so each is offered by the URL its expression starts with, as
     * {@link CasMcpEvaluationContextFactory#applicationUrlOf(String)} finds it; services whose expression does not start
     * with an HTTP or HTTPS URL, such as a catch-all, are not offered. The username is not completed.
     *
     * @param argument the argument being completed
     * @return the matching application URLs
     */
    @McpComplete(prompt = DIAGNOSE_LOGIN_FAILURE)
    @PreAuthorize("hasRole('MCP_ADMIN')")
    public McpSchema.CompleteResult.CompleteCompletion completeServiceUrl(final McpSchema.CompleteRequest.CompleteArgument argument) {
        if (!"service".equals(argument.name())) {
            return new McpSchema.CompleteResult.CompleteCompletion(List.of(), 0, false);
        }
        val term = StringUtils.trimToEmpty(argument.value());
        val matches = servicesManager.getAllServices()
            .stream()
            .flatMap(service -> CasMcpEvaluationContextFactory.applicationUrlOf(service.getServiceId())
                .filter(url -> Strings.CI.contains(url, term) || Strings.CI.contains(service.getName(), term))
                .stream())
            .distinct()
            .sorted()
            .toList();
        return new McpSchema.CompleteResult.CompleteCompletion(matches.stream().limit(MAX_COMPLETIONS).toList(),
            matches.size(), matches.size() > MAX_COMPLETIONS);
    }

    private static McpSchema.GetPromptResult prompt(final String description, final String text) {
        return new McpSchema.GetPromptResult(description,
            List.of(new McpSchema.PromptMessage(McpSchema.Role.USER, new McpSchema.TextContent(text))));
    }
}
