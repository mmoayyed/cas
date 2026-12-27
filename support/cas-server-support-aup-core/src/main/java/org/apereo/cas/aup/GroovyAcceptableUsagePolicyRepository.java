package org.apereo.cas.aup;

import module java.base;
import org.apereo.cas.configuration.model.support.aup.AcceptableUsagePolicyProperties;
import org.apereo.cas.util.LoggingUtils;
import org.apereo.cas.util.scripting.ExecutableCompiledScript;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.ClassUtils;
import org.apache.commons.lang3.Strings;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationContext;

/**
 * This is {@link GroovyAcceptableUsagePolicyRepository}.
 *
 * @author Misagh Moayyed
 * @since 6.1.0
 */
@Slf4j
public class GroovyAcceptableUsagePolicyRepository extends BaseAcceptableUsagePolicyRepository {
    @Serial
    private static final long serialVersionUID = 2773808902502739L;

    private final ExecutableCompiledScript watchableScript;

    private final ApplicationContext applicationContext;

    public GroovyAcceptableUsagePolicyRepository(final AcceptableUsagePolicyProperties aupProperties,
                                                 final ExecutableCompiledScript watchableScript,
                                                 final ApplicationContext applicationContext) {
        super(aupProperties);
        this.watchableScript = watchableScript;
        this.applicationContext = applicationContext;
    }

    @Override
    public @Nullable AcceptableUsagePolicyStatus verify(final AcceptableUsagePolicyRequest request) throws Throwable {
        return watchableScript.execute("verify", AcceptableUsagePolicyStatus.class,
            request, applicationContext, request.getPrincipal(), LOGGER);
    }

    @Override
    public Optional<AcceptableUsagePolicyTerms> fetchPolicy(final AcceptableUsagePolicyRequest request) {
        try {
            val result = watchableScript.execute("fetch", AcceptableUsagePolicyTerms.class,
                request, applicationContext, request.getPrincipal(), LOGGER);
            return Optional.ofNullable(result);
        } catch (final Throwable e) {
            LoggingUtils.error(LOGGER, e);
        }
        return Optional.empty();
    }

    @Override
    public boolean submit(final AcceptableUsagePolicyRequest request) throws Throwable {
        return Boolean.TRUE.equals(watchableScript.execute("submit", Boolean.class, request,
            applicationContext, request.getPrincipal(), LOGGER));
    }

    /**
     * Forget the user's acceptance through the script's {@code reset} method; a script without one forgets nothing.
     *
     * @param request the user whose acceptance is forgotten
     * @return true if the script answers that it forgot the acceptance
     * @throws Throwable the throwable
     */
    @Override
    public boolean reset(final AcceptableUsagePolicyRequest request) throws Throwable {
        try {
            return Boolean.TRUE.equals(watchableScript.execute("reset", Boolean.class, request,
                applicationContext, request.getPrincipal(), LOGGER));
        } catch (final Throwable e) {
            if (isMissingResetFunction(e)) {
                LOGGER.debug("The acceptable usage policy script defines no reset function; nothing is reset");
                return false;
            }
            throw e;
        }
    }

    /**
     * Whether a failure of the script is only that it defines no {@code reset} function, which scripts written before
     * resetting existed do not. Groovy reports it with a subclass of its missing method exception, such as the one
     * without a stack trace that its call sites throw, so the whole class hierarchy of each cause is compared.
     *
     * @param error the failure, which may wrap the cause
     * @return true if the script has no reset function
     */
    private static boolean isMissingResetFunction(final Throwable error) {
        return ExceptionUtils.getThrowableList(error)
            .stream()
            .filter(cause -> Strings.CS.contains(cause.getMessage(), "reset"))
            .map(Throwable::getClass)
            .flatMap(type -> Stream.concat(Stream.of(type), ClassUtils.getAllSuperclasses(type).stream()))
            .anyMatch(type -> "groovy.lang.MissingMethodException".equals(type.getName()));
    }
}
