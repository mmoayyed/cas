package org.apereo.cas.aup;

import module java.base;
import org.apereo.cas.authentication.credential.BasicIdentifiableCredential;
import org.apereo.cas.authentication.principal.NullPrincipal;
import org.apereo.cas.authentication.principal.Principal;
import org.apereo.cas.authentication.principal.PrincipalFactoryUtils;
import org.apereo.cas.authentication.principal.PrincipalResolver;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.web.BaseCasActuatorEndpoint;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.endpoint.Access;
import org.springframework.boot.actuate.endpoint.annotation.DeleteOperation;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.Selector;
import org.springframework.context.MessageSource;

/**
 * Whether a user has accepted the acceptable usage policy, outside a sign-in, and forgetting that they did. The user is
 * resolved with their attributes as a sign-in would resolve them, since the policy may be accepted through an attribute;
 * attributes that only the authentication handler of a sign-in adds are not known here.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Endpoint(id = "acceptableUsagePolicy", defaultAccess = Access.NONE)
public class AcceptableUsagePolicyEndpoint extends BaseCasActuatorEndpoint {
    private final ObjectProvider<AcceptableUsagePolicyRepository> repository;

    private final ObjectProvider<PrincipalResolver> principalResolver;

    private final MessageSource messageSource;

    public AcceptableUsagePolicyEndpoint(final CasConfigurationProperties casProperties,
                                         final ObjectProvider<AcceptableUsagePolicyRepository> repository,
                                         final ObjectProvider<PrincipalResolver> principalResolver,
                                         final MessageSource messageSource) {
        super(casProperties);
        this.repository = repository;
        this.principalResolver = principalResolver;
        this.messageSource = messageSource;
    }

    /**
     * Whether the policy is turned on, whether the user has accepted it, whether that is through their own policy
     * attribute, which a reset cannot change, whether the repository keeps acceptance per user so that the answer means
     * anything outside a sign-in, and the policy terms that apply to the user with their message.
     *
     * @param username the user
     * @return the status, whether acceptance is kept and the terms, if any
     * @throws Throwable the throwable
     */
    @ReadOperation
    @Operation(summary = "Get whether a user has accepted the acceptable usage policy, and the policy terms",
        parameters = @Parameter(name = "username", required = true, in = ParameterIn.PATH, description = "The username to look up"))
    public Map<String, Object> status(@Selector final String username) throws Throwable {
        val policyRepository = repository.getObject();
        val request = toPolicyRequest(username);
        val status = policyRepository.verify(request);
        val result = new LinkedHashMap<String, Object>();
        result.put("username", request.getPrincipal().getId());
        result.put("enabled", casProperties.getAcceptableUsagePolicy().getCore().isEnabled());
        result.put("status", outcomeOf(status));
        result.put("byAttribute", acceptedByAttribute(request.getPrincipal()));
        result.put("kept", policyRepository.keepsAcceptancePerUser());
        policyRepository.fetchPolicy(request).ifPresent(terms -> {
            val details = new LinkedHashMap<String, Object>();
            details.put("code", terms.getCode());
            details.put("defaultText", terms.getDefaultText());
            if (StringUtils.isNotBlank(terms.getCode())) {
                details.put("message", messageSource.getMessage(terms.getCode(), null, StringUtils.EMPTY, request.getLocale()));
            }
            result.put("terms", details);
        });
        return result;
    }

    /**
     * Forget that the user accepted the policy, so that they are asked again at their next sign-in.
     *
     * @param username the user
     * @return the user and whether an acceptance was forgotten
     * @throws Throwable the throwable
     */
    @DeleteOperation
    @Operation(summary = "Forget that a user accepted the acceptable usage policy",
        parameters = @Parameter(name = "username", required = true, in = ParameterIn.PATH, description = "The username whose acceptance is forgotten"))
    public Map<String, Object> reset(@Selector final String username) throws Throwable {
        val request = toPolicyRequest(username);
        return Map.of("username", request.getPrincipal().getId(), "reset", repository.getObject().reset(request));
    }

    /**
     * Whether the user's own policy attribute decides that they accepted the policy, as the repositories read it before
     * asking their storage: the attribute says so, or it is missing and a missing attribute counts as accepted.
     *
     * @param principal the user with their attributes
     * @return true if the attribute decides that the policy is accepted
     */
    private boolean acceptedByAttribute(final Principal principal) {
        val core = casProperties.getAcceptableUsagePolicy().getCore();
        val values = principal.getAttributes().get(core.getAupAttributeName());
        if (values == null) {
            return core.isAupOmitIfAttributeMissing();
        }
        return values.stream().anyMatch(value -> Strings.CI.equals(String.valueOf(value), Boolean.TRUE.toString()));
    }

    /**
     * The outcome as the account profile shows it: {@code accepted}, {@code denied}, or {@code skipped} when the
     * repository does not decide.
     *
     * @param status the status the repository answered, if any
     * @return the outcome
     */
    private static String outcomeOf(final @Nullable AcceptableUsagePolicyStatus status) {
        if (status != null && status.isAccepted()) {
            return "accepted";
        }
        return status != null && status.isDenied() ? "denied" : "skipped";
    }

    /**
     * The request about a user outside a sign-in: the user as the principal resolver finds them, with their attributes,
     * or, when it does not know them, the username alone.
     *
     * @param username the user
     * @return the request
     * @throws Throwable the throwable
     */
    private AcceptableUsagePolicyRequest toPolicyRequest(final String username) throws Throwable {
        val resolved = principalResolver.getObject().resolve(new BasicIdentifiableCredential(username));
        val principal = resolved == null || resolved instanceof NullPrincipal
            ? Objects.requireNonNull(PrincipalFactoryUtils.newPrincipalFactory().createPrincipal(username))
            : resolved;
        return AcceptableUsagePolicyRequest.builder()
            .principal(principal)
            .messageSource(messageSource)
            .build();
    }
}
