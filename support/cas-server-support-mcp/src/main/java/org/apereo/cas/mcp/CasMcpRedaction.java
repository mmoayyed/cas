package org.apereo.cas.mcp;

import module java.base;
import org.apereo.cas.util.RegexUtils;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;

/**
 * This is {@link CasMcpRedaction}, which keeps secrets out of what the MCP server returns to clients and records in the
 * audit trail. A value is replaced with {@link #REDACTED} when its name marks it as a secret, such as a client secret, a
 * password or a key, or as a credential, such as a token or an assertion; every value of a map of HTTP headers is replaced,
 * since headers carry credentials under any name; and in any text, the user information of a URL and the values of its
 * query parameters named like secrets are replaced, leaving the rest of the URL readable. A ticket identifier is recorded
 * as the session reference the tools hand out, which names the same ticket without being usable as one.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@UtilityClass
public class CasMcpRedaction {
    /**
     * The value that replaces secrets.
     */
    public static final String REDACTED = "<redacted>";

    private static final Pattern SECRET_NAME = RegexUtils.createPattern(
        "(?i).*(secrets?|password|passphrase|apikey|accesskey|privatekey|secretkey|signingkey|encryptionkey)$");

    private static final Pattern CREDENTIAL_NAME = RegexUtils.createPattern("(?i).*(token|credentials?|assertion)$");

    private static final Pattern HEADERS_NAME = RegexUtils.createPattern("(?i).*headers$");

    private static final Pattern TICKET_ID_NAME = RegexUtils.createPattern("(?i)ticketId");

    private static final Pattern URL = RegexUtils.createPattern("(?i)\\b([a-z][a-z0-9+.-]*://)([^\\s\"'<>]+)");

    private static final Pattern SECRET_QUERY_PARAMETER = RegexUtils.createPattern(
        "(?i)(.*[_.-])?(token|secret|password|passwd|pwd|key|apikey|signature|sig|code|assertion|credentials?|auth)");

    private static final String JWKS_NAME = "jwks";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    /**
     * Replace the secrets of a JSON document, such as a registered service definition, at any depth.
     *
     * @param node the document
     */
    public static void redact(final JsonNode node) {
        if (node instanceof final ObjectNode objectNode) {
            for (val name : objectNode.properties().stream().map(Map.Entry::getKey).toList()) {
                val value = objectNode.get(name);
                if (isSecret(name, value)) {
                    objectNode.put(name, REDACTED);
                } else if (HEADERS_NAME.matcher(name).matches() && value instanceof final ObjectNode headers) {
                    redactValues(headers);
                } else if (value.isString()) {
                    objectNode.put(name, redactText(value.asString()));
                } else {
                    redact(value);
                }
            }
        } else if (node instanceof final ArrayNode arrayNode) {
            for (var index = 0; index < arrayNode.size(); index++) {
                val value = arrayNode.get(index);
                if (value.isString()) {
                    arrayNode.set(index, StringNode.valueOf(redactText(value.asString())));
                } else {
                    redact(value);
                }
            }
        }
    }

    /**
     * Replace the user information and the secret query parameters of the URLs in a text.
     *
     * @param text the text
     * @return the text, with the secrets of its URLs replaced
     */
    public static String redactText(final String text) {
        if (!Strings.CS.contains(text, "://")) {
            return text;
        }
        return URL.matcher(text).replaceAll(match -> Matcher.quoteReplacement(match.group(1) + redactUrl(match.group(2))));
    }

    /**
     * The value of an argument of an MCP call as it may be recorded or shown: a secret or credential is replaced, a ticket
     * identifier becomes its session reference, a JSON document has its secrets replaced, and URLs lose their secrets.
     *
     * @param name  the name of the argument
     * @param value the value of the argument
     * @return the value to record or show
     */
    public static String redactArgument(final String name, final Object value) {
        val text = String.valueOf(value);
        if (CasMcpSessionReferences.isReference(text)) {
            return text;
        }
        if (TICKET_ID_NAME.matcher(name).matches() && StringUtils.isNotBlank(text)) {
            return CasMcpSessionReferences.of(text);
        }
        if (SECRET_NAME.matcher(name).matches() || CREDENTIAL_NAME.matcher(name).matches()) {
            return REDACTED;
        }
        if (Strings.CS.startsWithAny(text.strip(), "{", "[")) {
            try {
                val document = MAPPER.readTree(text);
                redact(document);
                return MAPPER.writeValueAsString(document);
            } catch (final JacksonException e) {
                return redactText(text);
            }
        }
        return redactText(text);
    }

    /**
     * Whether a text carries a redacted value, whole or in part.
     *
     * @param text the text
     * @return true or false
     */
    public static boolean isRedacted(final String text) {
        return Strings.CS.contains(text, REDACTED);
    }

    private static boolean isSecret(final String name, final JsonNode value) {
        if (value.isNull() || value.isBoolean() || value.isNumber() || (value.isString() && StringUtils.isBlank(value.asString()))) {
            return false;
        }
        if (SECRET_NAME.matcher(name).matches() || (CREDENTIAL_NAME.matcher(name).matches() && value.isString())) {
            return true;
        }
        return Strings.CI.equals(JWKS_NAME, name) && value.isString()
            && !Strings.CI.startsWithAny(value.asString(), "http://", "https://", "file:", "classpath:");
    }

    private static void redactValues(final ObjectNode headers) {
        for (val name : headers.properties().stream().map(Map.Entry::getKey).toList()) {
            val value = headers.get(name);
            if (!value.isNull() && !(value.isString() && StringUtils.isBlank(value.asString()))) {
                headers.put(name, REDACTED);
            }
        }
    }

    private static String redactUrl(final String remainder) {
        val authorityEnd = StringUtils.indexOfAny(remainder, "/?#");
        val authority = authorityEnd < 0 ? remainder : remainder.substring(0, authorityEnd);
        val rest = authorityEnd < 0 ? StringUtils.EMPTY : remainder.substring(authorityEnd);
        val at = authority.lastIndexOf('@');
        val redactedAuthority = at < 0 ? authority : REDACTED + authority.substring(at);
        val queryStart = rest.indexOf('?');
        if (queryStart < 0) {
            return redactedAuthority + rest;
        }
        val fragmentStart = rest.indexOf('#', queryStart);
        val query = fragmentStart < 0 ? rest.substring(queryStart + 1) : rest.substring(queryStart + 1, fragmentStart);
        val fragment = fragmentStart < 0 ? StringUtils.EMPTY : rest.substring(fragmentStart);
        val redactedQuery = Arrays.stream(query.split("&", -1))
            .map(CasMcpRedaction::redactQueryParameter)
            .collect(Collectors.joining("&"));
        return redactedAuthority + rest.substring(0, queryStart + 1) + redactedQuery + fragment;
    }

    private static String redactQueryParameter(final String parameter) {
        val equals = parameter.indexOf('=');
        if (equals < 0) {
            return parameter;
        }
        val name = parameter.substring(0, equals);
        return SECRET_QUERY_PARAMETER.matcher(name).matches() ? name + '=' + REDACTED : parameter;
    }
}
