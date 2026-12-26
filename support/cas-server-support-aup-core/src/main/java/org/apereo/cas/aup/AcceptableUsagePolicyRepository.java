package org.apereo.cas.aup;

import module java.base;
import org.apereo.cas.configuration.model.support.aup.AcceptableUsagePolicyCoreProperties;
import org.apereo.cas.services.WebBasedRegisteredService;
import org.apereo.cas.util.CollectionUtils;
import org.apereo.cas.util.spring.ApplicationContextProvider;
import org.apereo.cas.util.spring.beans.BeanCondition;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * This is {@link AcceptableUsagePolicyRepository}.
 *
 * @author Misagh Moayyed
 * @since 4.2
 */
public interface AcceptableUsagePolicyRepository extends Serializable {
    /**
     * Logger instance.
     */
    Logger LOGGER = LoggerFactory.getLogger(AcceptableUsagePolicyRepository.class);

    /**
     * Condition to activate AUP.
     */
    BeanCondition CONDITION_AUP_ENABLED = BeanCondition.on("cas.acceptable-usage-policy.core.enabled").isTrue().evenIfMissing();

    /**
     * Default bean name.
     */
    String BEAN_NAME = "acceptableUsagePolicyRepository";

    /**
     * No op acceptable usage policy repository.
     *
     * @return the acceptable usage policy repository
     */
    static AcceptableUsagePolicyRepository noOp() {
        return new AcceptableUsagePolicyRepository() {
            @Serial
            private static final long serialVersionUID = 8784500942988440997L;

            @Override
            public AcceptableUsagePolicyStatus verify(final AcceptableUsagePolicyRequest request) {
                return AcceptableUsagePolicyStatus.skipped(request.getPrincipal());
            }

            @Override
            public boolean submit(final AcceptableUsagePolicyRequest request) {
                return false;
            }

            @Override
            public Optional<AcceptableUsagePolicyTerms> fetchPolicy(final AcceptableUsagePolicyRequest request) {
                return Optional.empty();
            }

            @Override
            public boolean keepsAcceptancePerUser() {
                return false;
            }
        };
    }

    /**
     * Verify whether the policy is accepted.
     *
     * @param request the user and, during a sign-in, the application and what the sign-in remembers
     * @return result /status if policy is accepted along with principal.
     * @throws Throwable the throwable
     */
    AcceptableUsagePolicyStatus verify(AcceptableUsagePolicyRequest request) throws Throwable;

    /**
     * Record the fact that the policy is accepted.
     *
     * @param request the user and, during a sign-in, the application and what the sign-in remembers
     * @return true if choice was saved.
     * @throws Throwable the throwable
     */
    boolean submit(AcceptableUsagePolicyRequest request) throws Throwable;

    /**
     * Forget that the user accepted the policy, so that they are asked again at their next sign-in. A policy accepted
     * through the user's own attributes, rather than recorded by this repository, is not changed.
     *
     * @param request the user whose acceptance is forgotten
     * @return true if the repository changed what it recorded for the user, such as removing their acceptance or
     *     marking it as not accepted
     * @throws Throwable the throwable
     */
    default boolean reset(final AcceptableUsagePolicyRequest request) throws Throwable {
        return false;
    }

    /**
     * Whether this repository keeps each user's acceptance, so that it can be looked up outside a sign-in. A repository
     * that only remembers acceptance for the length of one sign-in answers false.
     *
     * @return true if acceptance is kept per user
     */
    default boolean keepsAcceptancePerUser() {
        return true;
    }

    /**
     * The acceptable usage policy settings that apply to this repository.
     * <p>
     * Implementations built with their own settings override this, so that the answer comes from
     * the application context that built the repository. The fallback below reads whichever context
     * was registered statically last, which under parallel execution need not be that one.
     *
     * @return the core acceptable usage policy settings
     */
    default AcceptableUsagePolicyCoreProperties getPolicyProperties() {
        return ApplicationContextProvider.getCasConfigurationProperties()
            .orElseThrow()
            .getAcceptableUsagePolicy()
            .getCore();
    }

    /**
     * Fetch the policy terms that apply to the user: those of the application, if it defines its own, or those named
     * by the user's policy terms attribute, when a message for them exists.
     *
     * @param request the user and, during a sign-in, the application
     * @return the policy terms, if any
     */
    default Optional<AcceptableUsagePolicyTerms> fetchPolicy(final AcceptableUsagePolicyRequest request) {
        val principal = request.getPrincipal();
        LOGGER.debug("Principal attributes found for [{}] are [{}]", principal.getId(), principal.getAttributes());
        val code = StringUtils.defaultString(getPolicyMessageBundleCode(request));
        val messageSource = request.getMessageSource();
        val message = messageSource == null ? code : messageSource.getMessage(code, null, StringUtils.EMPTY, request.getLocale());
        val terms = AcceptableUsagePolicyTerms.builder()
            .code(StringUtils.isNotBlank(message) ? code : null)
            .defaultText(getPolicyText(request))
            .build();
        return terms.isDefined() ? Optional.of(terms) : Optional.empty();
    }

    private static @Nullable String getPolicyText(final AcceptableUsagePolicyRequest request) {
        if (request.getRegisteredService() instanceof final WebBasedRegisteredService registeredService
            && registeredService.getAcceptableUsagePolicy() != null
            && StringUtils.isNotBlank(registeredService.getAcceptableUsagePolicy().getText())) {
            return registeredService.getAcceptableUsagePolicy().getText();
        }
        return null;
    }

    private @Nullable String getPolicyMessageBundleCode(final AcceptableUsagePolicyRequest request) {
        if (request.getRegisteredService() instanceof final WebBasedRegisteredService registeredService
            && registeredService.getAcceptableUsagePolicy() != null
            && StringUtils.isNotBlank(registeredService.getAcceptableUsagePolicy().getMessageCode())) {
            return registeredService.getAcceptableUsagePolicy().getMessageCode();
        }
        val aupProperties = getPolicyProperties();
        if (StringUtils.isBlank(aupProperties.getAupPolicyTermsAttributeName())) {
            return null;
        }
        val attributes = request.getPrincipal().getAttributes();
        if (!attributes.containsKey(aupProperties.getAupPolicyTermsAttributeName())) {
            LOGGER.trace("No attribute for policy terms is defined");
            return null;
        }
        val value = CollectionUtils.firstElement(attributes.get(aupProperties.getAupPolicyTermsAttributeName()));
        return value.map(v -> String.format("%s.%s", AcceptableUsagePolicyTerms.CODE, value.get())).orElse(null);
    }
}
