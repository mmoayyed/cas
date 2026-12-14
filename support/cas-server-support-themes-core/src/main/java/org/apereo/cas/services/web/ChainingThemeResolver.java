package org.apereo.cas.services.web;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.util.ResourceUtils;
import org.apereo.cas.web.theme.AbstractThemeResolver;
import org.apereo.cas.web.theme.ThemeResolver;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.NonNull;
import org.springframework.beans.factory.ObjectProvider;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import static org.springframework.util.ResourceUtils.CLASSPATH_URL_PREFIX;

/**
 * This is {@link ChainingThemeResolver}.
 *
 * @author Misagh Moayyed
 * @since 5.2.0
 */
@Slf4j
@RequiredArgsConstructor
public class ChainingThemeResolver extends AbstractThemeResolver {

    private final Set<ThemeResolver> chain = new LinkedHashSet<>();

    private final Set<String> definedThemeNames = ConcurrentHashMap.newKeySet();

    private final ObjectProvider<CasConfigurationProperties> casProperties;

    /**
     * Add resolver to the chain.
     *
     * @param r the resolver
     * @return the chaining theme resolver
     */
    @CanIgnoreReturnValue
    public ChainingThemeResolver addResolver(final ThemeResolver r) {
        chain.add(r);
        return this;
    }

    @NonNull
    @Override
    public String resolveThemeName(
        final HttpServletRequest httpServletRequest) {
        for (val themeResolver : chain) {
            LOGGER.trace("Attempting to resolve theme via [{}]", themeResolver.getClass().getSimpleName());
            val resolverTheme = themeResolver.resolveThemeName(httpServletRequest);
            if (StringUtils.isNotBlank(resolverTheme) && !Strings.CI.equals(resolverTheme, getDefaultThemeName())) {
                if (!isValidThemeName(resolverTheme) || !isThemeDefined(resolverTheme)) {
                    LOGGER.debug("Ignoring invalid or undefined theme from [{}]", themeResolver.getClass().getSimpleName());
                    continue;
                }
                LOGGER.trace("Resolved theme [{}]", resolverTheme);
                return resolverTheme;
            }
        }
        LOGGER.trace("No specific theme could be found. Using default theme [{}]", getDefaultThemeName());
        return getDefaultThemeName();
    }

    /**
     * Hand a theme that a request chose, such as through the theme parameter, to the resolvers of the chain, so that those
     * that remember a theme (the theme cookie and the HTTP session) use it for this request and the next ones. Only a plain
     * identifier that names a defined theme is passed on; a blank name resets the remembered theme, and any other name is
     * ignored, leaving the remembered theme as it was.
     *
     * @param request   the request
     * @param response  the response
     * @param themeName the theme name, or a blank one to reset it
     */
    @Override
    public void setThemeName(final HttpServletRequest request, final HttpServletResponse response, final String themeName) {
        if (StringUtils.isBlank(themeName)) {
            chain.forEach(resolver -> resolver.setThemeName(request, response, StringUtils.EMPTY));
        } else if (isValidThemeName(themeName) && isThemeDefined(themeName)) {
            chain.forEach(resolver -> resolver.setThemeName(request, response, themeName));
        } else {
            LOGGER.debug("Ignoring request to change to an invalid or undefined theme");
        }
    }

    protected boolean isThemeDefined(final String themeName) {
        if (definedThemeNames.contains(themeName)) {
            return true;
        }
        val definition = "%s.properties".formatted(themeName);
        val defined = casProperties.getObject().getView().getTemplatePrefixes()
            .stream()
            .map(prefix -> Strings.CI.appendIfMissing(prefix, "/").concat(definition))
            .anyMatch(ResourceUtils::doesResourceExist)
            || ResourceUtils.doesResourceExist(CLASSPATH_URL_PREFIX + definition);
        if (defined) {
            definedThemeNames.add(themeName);
        }
        return defined;
    }
}
