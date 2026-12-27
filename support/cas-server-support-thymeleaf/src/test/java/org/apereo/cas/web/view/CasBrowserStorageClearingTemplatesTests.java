package org.apereo.cas.web.view;

import module java.base;
import org.apereo.cas.web.BrowserStorage;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.core.io.ClassPathResource;
import org.thymeleaf.context.Context;
import org.thymeleaf.context.IExpressionContext;
import org.thymeleaf.linkbuilder.StandardLinkBuilder;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * The logout view and the stale-request page clear what CAS keeps in the browser. A theme may replace the standard
 * scripts ({@code cas.standard.js.file}) and drop the core {@code cas.js}, so these views must not call its functions:
 * they load {@code clear-browser-storage.js} themselves, which relies on no other script.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Tag("Web")
class CasBrowserStorageClearingTemplatesTests {
    private static final String CLEARING_SCRIPT = "/js/clear-browser-storage.js";

    private static final Pattern FUNCTION_DECLARATION = Pattern.compile("^function\\s+(\\w+)\\s*\\(", Pattern.MULTILINE);

    private static final Pattern INLINE_SCRIPT = Pattern.compile("<script(?![^>]*\\ssrc=)[^>]*>(.*?)</script>", Pattern.DOTALL);

    private static final Pattern EVENT_HANDLER = Pattern.compile("\\son\\w+=\"([^\"]*)\"");

    static Stream<Arguments> getViews() {
        return Stream.of(
            arguments("logout/casLogoutView", Map.of("enableProceed", false)),
            arguments("error/422", Map.of()));
    }

    @ParameterizedTest
    @MethodSource("getViews")
    void verifyViewClearsStorageWithoutStandardScripts(final String view, final Map<String, Object> model) throws Throwable {
        val page = render(view, model);
        assertTrue(page.contains("<script type=\"text/javascript\" src=\"/cas" + CLEARING_SCRIPT + "\"></script>"), page);

        val pageScripts = scriptsOf(page);
        assertTrue(pageScripts.contains("clearCasBrowserStorage()"), pageScripts);
        val standardFunctions = functionsOf("static/js/cas.js");
        assertTrue(standardFunctions.contains("clearLocalStorage"), standardFunctions::toString);
        val calledStandardFunctions = standardFunctions.stream()
            .filter(name -> Pattern.compile("\\b" + name + "\\s*\\(").matcher(pageScripts).find())
            .toList();
        assertEquals(List.of(), calledStandardFunctions, () -> view + " calls functions of the standard cas.js");
    }

    @Test
    void verifyClearingScriptStandsAlone() throws Throwable {
        val script = new ClassPathResource("static" + CLEARING_SCRIPT).getContentAsString(StandardCharsets.UTF_8);
        assertEquals(Set.of("clearCasBrowserStorage"), functionsOf("static" + CLEARING_SCRIPT));
        assertTrue(script.contains("\"localStorage\""), script);
        assertTrue(script.contains("\"sessionStorage\""), script);
        assertTrue(script.contains('"' + BrowserStorage.COOKIE_NAME_PREFIX + '"'), script);
    }

    private static String render(final String view, final Map<String, Object> model) {
        val templateResolver = new ClassLoaderTemplateResolver();
        templateResolver.setPrefix("templates/");
        templateResolver.setSuffix(".html");
        templateResolver.setCacheable(false);
        val messageSource = new StaticMessageSource();
        messageSource.setUseCodeAsDefaultMessage(true);
        val engine = new SpringTemplateEngine();
        engine.setTemplateResolver(templateResolver);
        engine.setTemplateEngineMessageSource(messageSource);
        engine.setLinkBuilder(new StandardLinkBuilder() {
            @Override
            protected String computeContextPath(final IExpressionContext context, final String base, final Map<String, Object> parameters) {
                return "/cas";
            }
        });
        val context = new Context(Locale.ENGLISH);
        context.setVariables(model);
        return engine.process(view, context);
    }

    private static String scriptsOf(final String page) {
        val scripts = new StringBuilder();
        val inline = INLINE_SCRIPT.matcher(page);
        while (inline.find()) {
            scripts.append(inline.group(1)).append('\n');
        }
        val handlers = EVENT_HANDLER.matcher(page);
        while (handlers.find()) {
            scripts.append(handlers.group(1)).append('\n');
        }
        return scripts.toString();
    }

    private static Set<String> functionsOf(final String script) throws Exception {
        val content = new ClassPathResource(script).getContentAsString(StandardCharsets.UTF_8);
        val functions = new TreeSet<String>();
        val matcher = FUNCTION_DECLARATION.matcher(content);
        while (matcher.find()) {
            functions.add(matcher.group(1));
        }
        return functions;
    }
}
