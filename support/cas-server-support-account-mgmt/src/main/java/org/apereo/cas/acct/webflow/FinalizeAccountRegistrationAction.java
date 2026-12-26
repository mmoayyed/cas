package org.apereo.cas.acct.webflow;

import module java.base;
import org.apereo.cas.acct.AccountRegistrationService;
import org.apereo.cas.acct.AccountRegistrationUtils;
import org.apereo.cas.authentication.AuthenticationSystemSupport;
import org.apereo.cas.authentication.DefaultAuthenticationBuilder;
import org.apereo.cas.authentication.principal.PrincipalFactoryUtils;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.util.LoggingUtils;
import org.apereo.cas.web.flow.actions.BaseCasWebflowAction;
import org.apereo.cas.web.support.WebUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.springframework.webflow.execution.Event;
import org.springframework.webflow.execution.RequestContext;

/**
 * This is {@link FinalizeAccountRegistrationAction}.
 *
 * @author Misagh Moayyed
 * @since 6.5.0
 */
@RequiredArgsConstructor
@Slf4j
public class FinalizeAccountRegistrationAction extends BaseCasWebflowAction {
    private final AccountRegistrationService accountRegistrationService;
    private final CasConfigurationProperties casProperties;
    private final AuthenticationSystemSupport authenticationSystemSupport;

    @Override
    protected @Nullable Event doExecuteInternal(final RequestContext requestContext) {
        try {
            val registrationRequest = AccountRegistrationUtils.getAccountRegistrationRequest(requestContext);
            Objects.requireNonNull(registrationRequest).putProperties(collectSubmittedProperties(requestContext));
            val response = accountRegistrationService.getAccountRegistrationProvisioner().provision(registrationRequest);
            if (response.isSuccess()) {
                val principal = PrincipalFactoryUtils.newPrincipalFactory()
                    .createPrincipal(Objects.requireNonNull(registrationRequest.getUsername()));
                val authentication = DefaultAuthenticationBuilder.newInstance()
                    .setPrincipal(principal)
                    .build();
                val builder = authenticationSystemSupport.establishAuthenticationContextFromInitial(authentication);
                WebUtils.putAuthenticationResultBuilder(builder, requestContext);
                return success(response);
            }
        } catch (final Throwable e) {
            LoggingUtils.error(LOGGER, e);
        }
        WebUtils.addErrorMessageToContext(requestContext, "cas.screen.acct.error.provision");
        return error();
    }

    /**
     * Collect the values this last step asks for: the password and the security questions. Everything else about the
     * account, the username and the verified email address above all, comes from the registration request that the
     * activation link verified, so other parameters of the request are ignored.
     *
     * @param requestContext the request context
     * @return the submitted values
     */
    private Map<String, Object> collectSubmittedProperties(final RequestContext requestContext) {
        val questionsCount = casProperties.getAccountRegistration().getCore().getSecurityQuestionsCount();
        val names = Stream.concat(Stream.of("password", "confirmedPassword"),
            IntStream.rangeClosed(1, questionsCount).boxed()
                .flatMap(index -> Stream.of("securityquestion" + index, "securityanswer" + index)));
        val parameters = requestContext.getRequestParameters();
        val properties = new LinkedHashMap<String, Object>();
        names.filter(parameters::contains).forEach(name -> properties.put(name, parameters.get(name)));
        return properties;
    }
}
