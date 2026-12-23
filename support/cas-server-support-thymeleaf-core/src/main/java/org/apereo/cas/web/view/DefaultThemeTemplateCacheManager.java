package org.apereo.cas.web.view;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.util.http.HttpRequestUtils;
import org.apereo.cas.web.theme.ThemeResolver;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;
import org.thymeleaf.cache.ExpressionCacheKey;
import org.thymeleaf.cache.ICache;
import org.thymeleaf.cache.ICacheEntryValidityChecker;
import org.thymeleaf.cache.ICacheManager;
import org.thymeleaf.cache.TemplateCacheKey;
import org.thymeleaf.engine.TemplateModel;

/**
 * This is {@link DefaultThemeTemplateCacheManager}. Its template cache serves and stores templates only for requests
 * of the default theme. Thymeleaf looks up the template cache before any template resolver runs, and its cache key does
 * not carry the theme, so a template one theme overrides would otherwise reach every request in whatever form was
 * cached first: the stock template, cached for a request that names an unknown theme or a theme without that
 * override, would replace the override of the default theme for everyone. Requests for any other theme, and rendering
 * outside a request, bypass the template cache, which also keeps theme names that a request makes up from filling it.
 * The other caches are those of the wrapped manager.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@RequiredArgsConstructor
public class DefaultThemeTemplateCacheManager implements ICacheManager {
    private static final String REQUEST_ATTRIBUTE_DEFAULT_THEME = DefaultThemeTemplateCacheManager.class.getName() + ".defaultTheme";

    private final ICacheManager cacheManager;

    private final ThemeResolver themeResolver;

    private final CasConfigurationProperties casProperties;

    @Override
    public @Nullable ICache<TemplateCacheKey, TemplateModel> getTemplateCache() {
        val templateCache = cacheManager.getTemplateCache();
        return templateCache == null ? null : new DefaultThemeTemplateCache(templateCache, this::isRequestForDefaultTheme);
    }

    @Override
    public @Nullable ICache<ExpressionCacheKey, Object> getExpressionCache() {
        return cacheManager.getExpressionCache();
    }

    @Override
    public <K, V> @Nullable ICache<K, V> getSpecificCache(final String name) {
        return cacheManager.getSpecificCache(name);
    }

    @Override
    public List<String> getAllSpecificCacheNames() {
        return cacheManager.getAllSpecificCacheNames();
    }

    @Override
    public void clearAllCaches() {
        cacheManager.clearAllCaches();
    }

    /**
     * Whether the current request renders the default theme, matched exactly as theme template paths are. The answer
     * is kept on the request, so the theme is resolved once per request rather than for every template it renders.
     * Rendering outside a request is not taken for the default theme.
     *
     * @return true if templates of the current request may come from, and go to, the template cache
     */
    protected boolean isRequestForDefaultTheme() {
        val request = HttpRequestUtils.getHttpServletRequestFromRequestAttributes();
        if (request == null) {
            return false;
        }
        if (request.getAttribute(REQUEST_ATTRIBUTE_DEFAULT_THEME) instanceof final Boolean defaultTheme) {
            return defaultTheme;
        }
        val defaultTheme = Strings.CS.equals(themeResolver.resolveThemeName(request), casProperties.getTheme().getDefaultThemeName());
        request.setAttribute(REQUEST_ATTRIBUTE_DEFAULT_THEME, defaultTheme);
        return defaultTheme;
    }

    @RequiredArgsConstructor
    private static final class DefaultThemeTemplateCache implements ICache<TemplateCacheKey, TemplateModel> {
        private final ICache<TemplateCacheKey, TemplateModel> templateCache;

        private final BooleanSupplier cacheable;

        @Override
        public void put(final TemplateCacheKey key, final TemplateModel value) {
            if (cacheable.getAsBoolean()) {
                templateCache.put(key, value);
            }
        }

        @Override
        public @Nullable TemplateModel get(final TemplateCacheKey key) {
            return cacheable.getAsBoolean() ? templateCache.get(key) : null;
        }

        @Override
        public @Nullable TemplateModel get(final TemplateCacheKey key,
                                           final ICacheEntryValidityChecker<? super TemplateCacheKey, ? super TemplateModel> validityChecker) {
            return cacheable.getAsBoolean() ? templateCache.get(key, validityChecker) : null;
        }

        @Override
        public void clear() {
            templateCache.clear();
        }

        @Override
        public void clearKey(final TemplateCacheKey key) {
            templateCache.clearKey(key);
        }

        @Override
        public Set<TemplateCacheKey> keySet() {
            return templateCache.keySet();
        }
    }
}
