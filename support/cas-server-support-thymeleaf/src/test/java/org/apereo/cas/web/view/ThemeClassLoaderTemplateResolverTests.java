package org.apereo.cas.web.view;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.util.spring.boot.SpringBootTestAutoConfigurations;
import org.apereo.cas.web.theme.FixedThemeResolver;
import org.apereo.cas.web.theme.ThemeResolver;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.thymeleaf.autoconfigure.ThymeleafAutoConfiguration;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.thymeleaf.IEngineConfiguration;
import org.thymeleaf.cache.StandardCacheManager;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.StringTemplateResolver;
import jakarta.servlet.http.HttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link ThemeClassLoaderTemplateResolverTests}.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@SpringBootTestAutoConfigurations
@SpringBootTest(classes = ThymeleafAutoConfiguration.class)
@EnableConfigurationProperties(CasConfigurationProperties.class)
@Tag("Web")
@ExtendWith(CasTestExtension.class)
class ThemeClassLoaderTemplateResolverTests {
    private static void verifyThemeFile(final String themeName) {
        val themeResolver = new FixedThemeResolver();
        themeResolver.setDefaultThemeName(themeName);
        val resolver = new ThemeClassLoaderTemplateResolver(themeResolver);
        resolver.setSuffix(".html");
        resolver.setCheckExistence(true);
        resolver.setPrefix("templates/%s/");
        val view = resolver.resolveTemplate(mock(IEngineConfiguration.class), StringUtils.EMPTY, "casLoginView", Map.of());
        assertNotNull(view);
    }

    @Test
    void verifyOperationByDefaultValue() {
        verifyThemeFile("test");
    }

    /**
     * A template that the default theme overrides is not replaced, for every later request, by the stock template a
     * request for an unknown theme renders: only the default theme reads and fills the template cache.
     */
    @Test
    void verifyTemplateOfAnotherThemeIsNotServedToDefaultTheme() {
        val engine = templateEngine();
        assertEquals("casLoginView", render(engine, "casLoginView", "unknown"));
        assertEquals("<html>Test</html>", render(engine, "casLoginView", StringUtils.EMPTY));
        assertEquals("casLoginView", render(engine, "casLoginView", "unknown"));
        assertEquals("<html>Test</html>", render(engine, "casLoginView", StringUtils.EMPTY));
    }

    @Test
    void verifyOnlyDefaultThemeUsesTemplateCache() {
        val engine = templateEngine();
        val templateCache = engine.getCacheManager().getTemplateCache();
        assertEquals("plainTemplate", render(engine, "plainTemplate", "unknown"));
        assertTrue(templateCache.keySet().isEmpty());
        assertEquals("plainTemplate", render(engine, "plainTemplate", StringUtils.EMPTY));
        assertTrue(templateCache.keySet().stream().anyMatch(key -> "plainTemplate".equals(key.getTemplate())));
        assertEquals("plainTemplate", render(engine, "plainTemplate", "unknown"));
        assertNull(templateCache.get(templateCache.keySet().iterator().next()));
    }

    private static SpringTemplateEngine templateEngine() {
        val themeResolver = mock(ThemeResolver.class);
        when(themeResolver.resolveThemeName(any())).thenAnswer(invocation ->
            StringUtils.defaultIfBlank(invocation.getArgument(0, HttpServletRequest.class).getHeader("theme"), "test"));
        val themed = new ThemeClassLoaderTemplateResolver(themeResolver);
        themed.setPrefix("templates/%s/");
        themed.setSuffix(".html");
        themed.setCheckExistence(true);
        themed.setCacheable(false);
        themed.setOrder(0);
        val stock = new StringTemplateResolver();
        stock.setCacheable(true);
        stock.setOrder(1);
        val casProperties = new CasConfigurationProperties();
        casProperties.getTheme().setDefaultThemeName("test");
        val engine = new SpringTemplateEngine();
        engine.addTemplateResolver(themed);
        engine.addTemplateResolver(stock);
        engine.setCacheManager(new DefaultThemeTemplateCacheManager(new StandardCacheManager(), themeResolver, casProperties));
        return engine;
    }

    private static String render(final SpringTemplateEngine engine, final String template, final String theme) {
        val request = new MockHttpServletRequest();
        if (StringUtils.isNotBlank(theme)) {
            request.addHeader("theme", theme);
        }
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            return engine.process(template, new Context()).trim();
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }
}
