package org.apereo.cas.web.view;

import module java.base;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.StringTemplateResolver;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Values that users, applications or other systems choose, such as a dynamically registered client's name, a principal
 * id or a service URL, must never reach a page as markup. {@code th:utext} does not escape the parameters of a message
 * expression, so every variable in a {@code th:utext} value is a message parameter escaped with
 * {@code #strings.escapeXml}, sanitized with {@code #cas.sanitizeHtml}, or one of the few values the deployment writes
 * itself (messages, policy texts, message codes). Information and privacy links of applications and SAML metadata go
 * through {@code #cas.webUrl}, so that only web URLs become links.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Tag("Web")
class CasTemplatesEscapingTests {
    private static final Pattern UNESCAPED_TEXT = Pattern.compile("th:utext\\s*=\\s*\"([^\"]*)\"", Pattern.DOTALL);

    private static final Pattern LINK = Pattern.compile("th:(?:href|if)\\s*=\\s*\"([^\"]*)\"", Pattern.DOTALL);

    private static final Pattern APPLICATION_LINK = Pattern.compile("\\.(informationUrl|privacyUrl|informationURL|privacyStatementURL)\\b");

    private static final Pattern UNESCAPED_INLINE = Pattern.compile("\\[\\(|th:utext\\s*=\\s*'");

    private static final Set<String> DEPLOYMENT_VALUES = Set.of("message.text", "message", "heading", "title", "description",
        "label", "handler", "err", "err + ' '", "aupPolicy.defaultText", "aupPolicy.code", "acceptableUsagePolicyTerms.defaultText",
        "acceptableUsagePolicyTerms.code", "interrupt.message", "interrupt.messageCode", "attribute.key", "attribute.value",
        "#strings.substring(label, 1)", "rootCauseException.code", "entry.label", "entry.options", "entry.validationMessage",
        "'cas.oauth.device.error.' + error", "'screen.acct.label.security.question.' + count", "provider", "expiredPass",
        "authentication != null");

    @Test
    void verifyMessageParametersAreEscaped() throws Throwable {
        val engine = new SpringTemplateEngine();
        engine.setTemplateResolver(new StringTemplateResolver());
        val messageSource = new StaticMessageSource();
        messageSource.addMessage("screen.test", Locale.ENGLISH, "Learn more about <strong>{0}</strong>.");
        engine.setTemplateEngineMessageSource(messageSource);
        val context = new Context(Locale.ENGLISH);
        context.setVariable("name", "<img src=x onerror=alert(1)>");
        val raw = engine.process("<span th:utext=\"#{screen.test(${name})}\"/>", context);
        assertTrue(raw.contains("<img"), raw);
        val escaped = engine.process("<span th:utext=\"#{screen.test(${#strings.escapeXml(name)})}\"/>", context);
        assertTrue(escaped.contains("<strong>&lt;img src=x onerror=alert(1)&gt;</strong>"), escaped);
        assertFalse(escaped.contains("<img"), escaped);
    }

    @Test
    void verifyTemplatesRenderValuesAsText() throws Throwable {
        val resources = new PathMatchingResourcePatternResolver().getResources("classpath*:templates/**/*.html");
        assertTrue(resources.length > 100);
        val violations = new ArrayList<String>();
        for (val resource : resources) {
            val content = resource.getContentAsString(StandardCharsets.UTF_8);
            if (UNESCAPED_INLINE.matcher(content).find()) {
                violations.add(nameOf(resource) + ": unescaped inlining or single-quoted th:utext");
            }
            val text = UNESCAPED_TEXT.matcher(content);
            while (text.find()) {
                variablesOf(text.group(1))
                    .filter(variable -> !variable.startsWith("#strings.escapeXml(") && !variable.startsWith("#cas.sanitizeHtml(")
                        && !DEPLOYMENT_VALUES.contains(variable))
                    .forEach(variable -> violations.add(nameOf(resource) + ": th:utext renders ${" + variable + '}'));
            }
            val link = LINK.matcher(content);
            while (link.find()) {
                val value = link.group(1);
                if (APPLICATION_LINK.matcher(value).find() && !value.contains("#cas.webUrl(")) {
                    violations.add(nameOf(resource) + ": link without #cas.webUrl: " + value);
                }
            }
        }
        assertEquals(List.of(), violations);
    }

    private static String nameOf(final Resource resource) {
        return Objects.requireNonNullElse(resource.getFilename(), resource.getDescription());
    }

    /**
     * The expressions of the {@code ${...}} variables of a value, with nested braces kept.
     */
    private static Stream<String> variablesOf(final String value) {
        val variables = new ArrayList<String>();
        var start = value.indexOf("${");
        while (start >= 0) {
            var depth = 0;
            var end = start + 1;
            while (end < value.length()) {
                val character = value.charAt(end);
                if (character == '{') {
                    depth++;
                } else if (character == '}') {
                    depth--;
                    if (depth == 0) {
                        break;
                    }
                }
                end++;
            }
            variables.add(value.substring(start + 2, Math.min(end, value.length())).strip());
            start = value.indexOf("${", end);
        }
        return variables.stream();
    }
}
