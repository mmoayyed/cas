package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.CasProtocolConstants;
import org.apereo.cas.util.RegexUtils;
import org.apereo.cas.web.flow.CasWebflowConfigurer;
import org.apereo.cas.web.flow.CasWebflowConstants;
import lombok.val;
import org.apache.commons.lang3.RegExUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * This is {@link ThrottledRequestFilter}.
 *
 * @author Misagh Moayyed
 * @since 6.4.0
 */
@FunctionalInterface
public interface ThrottledRequestFilter extends Ordered {
    /**
     * Filer that only supports POST requests.
     *
     * @return the throttled request filter
     */
    static ThrottledRequestFilter httpPost() {
        return (request, response) -> HttpMethod.POST.name().equals(request.getMethod());
    }

    /**
     * Filter that supports requests starting the login flow that carry HTTP Basic credentials, whatever their method.
     * Basic authentication checks such credentials when the login flow starts, which a browser does with {@code GET}.
     * The credentials are recognized the way Spring Security's {@code BasicAuthenticationConverter} recognizes them.
     *
     * @return the throttled request filter
     */
    static ThrottledRequestFilter httpBasicLogin() {
        return (request, response) -> isLoginFlowStart(request)
            && Strings.CI.startsWith(StringUtils.trim(request.getHeader(HttpHeaders.AUTHORIZATION)), "Basic");
    }

    /**
     * Filter that supports the requests the given test matches that carry HTTP Basic credentials, and names the username
     * of those credentials as the username the request authenticates (see {@link #getUsername(HttpServletRequest)}), for
     * endpoints that check HTTP Basic credentials on their own, such as SAML2 ECP.
     *
     * @param endpoint the test of the requests the endpoint answers
     * @return the throttled request filter
     */
    static ThrottledRequestFilter httpBasic(final Predicate<HttpServletRequest> endpoint) {
        return new ThrottledRequestFilter() {
            @Override
            public boolean supports(final HttpServletRequest request, final HttpServletResponse response) {
                return endpoint.test(request) && getBasicUsername(request) != null;
            }

            @Override
            public @Nullable String getUsername(final HttpServletRequest request) {
                return endpoint.test(request) ? getBasicUsername(request) : null;
            }
        };
    }

    /**
     * The username of the HTTP Basic credentials of a request starting the login flow,
     * decoded the way Spring Security's {@code BasicAuthenticationConverter} decodes it.
     *
     * @param request the request
     * @return the username, or null if the request does not start the login flow or carries no valid Basic credentials
     */
    static @Nullable String getBasicLoginUsername(final HttpServletRequest request) {
        return isLoginFlowStart(request) ? getBasicUsername(request) : null;
    }

    /**
     * The username of the HTTP Basic credentials of a request, whatever endpoint it is made to, decoded the way Spring
     * Security's {@code BasicAuthenticationConverter} decodes it.
     *
     * @param request the request
     * @return the username, or null if the request carries no valid Basic credentials
     */
    static @Nullable String getBasicUsername(final HttpServletRequest request) {
        val header = StringUtils.trim(request.getHeader(HttpHeaders.AUTHORIZATION));
        if (!Strings.CI.startsWith(header, "Basic") || header.length() <= "Basic".length()) {
            return null;
        }
        try {
            val token = header.substring("Basic ".length()).getBytes(StandardCharsets.UTF_8);
            val decoded = new String(Base64.getDecoder().decode(token), StandardCharsets.UTF_8);
            val delimiter = decoded.indexOf(':');
            return delimiter == -1 ? null : decoded.substring(0, delimiter);
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    /**
     * Normalize a submitted username the way LDAP string preparation does (RFC 4518): line breaks and other
     * separating controls become spaces, other controls, format characters, variation selectors and similar
     * invisible characters are removed, the result is composed with Unicode compatibility composition (NFKC), and
     * whitespace is trimmed and collapsed to single spaces. Case is kept. The submitted value is first cut to
     * 512 characters, so that an oversized value cannot grow without bound.
     *
     * @param username the submitted username
     * @return the normalized username, or null if nothing is left
     */
    static @Nullable String normalizeUsername(final @Nullable String username) {
        if (StringUtils.isBlank(username)) {
            return null;
        }
        val spaced = RegExUtils.replaceAll((CharSequence) StringUtils.left(username, 512),
            RegexUtils.createPattern("[\\t\\n\\u000B\\f\\r\\u0085]"), " ");
        val visible = RegExUtils.removeAll((CharSequence) spaced,
            RegexUtils.createPattern("[\\p{Cc}\\p{Cf}\\u034F\\u1806\\u180B-\\u180D\\uFE00-\\uFE0F\\uFFFC\\x{E0100}-\\x{E01EF}]"));
        return StringUtils.trimToNull(StringUtils.normalizeSpace(Normalizer.normalize(visible, Normalizer.Form.NFKC)));
    }

    /**
     * Fold a normalized username for comparison, so that spellings an account store may match to the same account,
     * as accent-insensitive database collations and full Unicode case folding do, compare equal: accents and other
     * combining marks are removed, and case is folded through upper case so that, for example, {@code ß} and
     * {@code ss} match. Merging more spellings than the store does throttles the same client address sooner;
     * with LDAP account locking, the lock lands on the account of the spelling that failed last.
     *
     * @param username the normalized username
     * @return the folded username
     */
    static String foldUsername(final String username) {
        val decomposed = Normalizer.normalize(username, Normalizer.Form.NFKD);
        val unmarked = RegExUtils.removeAll((CharSequence) decomposed, RegexUtils.createPattern("\\p{M}"));
        return unmarked.toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT);
    }

    /**
     * The username as throttling compares usernames, regardless of case, accents and spacing: normalized, then folded.
     * Stores keep it with each record so that a username's records can be looked up by it.
     *
     * @param username the username
     * @return the username key, or null when there is no username
     */
    static @Nullable String usernameKey(final @Nullable String username) {
        return Optional.ofNullable(normalizeUsername(username)).map(ThrottledRequestFilter::foldUsername).orElse(null);
    }

    /**
     * A test of whether usernames count as the same user as the given one for throttling, once normalized and
     * folded. The given username is folded once, so the test is cheap to apply to every record of a store.
     *
     * @param username the username to match
     * @return the test, which matches nothing if nothing is left of the username once normalized
     */
    static Predicate<String> usernameMatcher(final @Nullable String username) {
        val expected = usernameKey(username);
        return candidate -> expected != null && expected.equals(usernameKey(candidate));
    }

    /**
     * Whether the request starts the login flow: it resumes no flow execution, and it is made to the login flow.
     *
     * @param request the request
     * @return true/false
     */
    private static boolean isLoginFlowStart(final HttpServletRequest request) {
        return isLoginFlowRequest(request) && StringUtils.isBlank(request.getParameter(CasWebflowConstants.PARAMETER_FLOW_EXECUTION_KEY));
    }

    /**
     * Whether the request is made to the login flow, starting or resuming it: the flow id it resolves to, the way the
     * login flow URL handler resolves it (without any extension or fragment, after any tenant prefix, trimmed), is the
     * login flow.
     *
     * @param request the request
     * @return true/false
     */
    static boolean isLoginFlowRequest(final HttpServletRequest request) {
        return StringUtils.removeStart(CasProtocolConstants.ENDPOINT_LOGIN, "/").equals(getFlowId(request));
    }

    /**
     * Whether the request is made to a flow that the executor of the login flow runs, starting or resuming it: the login
     * flow, or the password reset flow, which the login flow runs as a subflow and which CAS also maps to a path of its
     * own, where the executor of the login flow resumes any execution the request names.
     *
     * @param request the request
     * @return true/false
     */
    static boolean isLoginFlowExecutorRequest(final HttpServletRequest request) {
        return isLoginFlowRequest(request) || CasWebflowConfigurer.FLOW_ID_PASSWORD_RESET.equals(getFlowId(request));
    }

    private static String getFlowId(final HttpServletRequest request) {
        val flowPath = Objects.requireNonNullElseGet(request.getPathInfo(), () -> {
            val servletPath = StringUtils.defaultString(request.getServletPath());
            return servletPath.contains(".") ? StringUtils.substringBeforeLast(servletPath, ".") : servletPath;
        });
        return StringUtils.substringAfterLast('/' + RegExUtils.removePattern((CharSequence) flowPath, "#.*"), "/").trim();
    }

    /**
     * Determine if this request should be supported.
     *
     * @param request  the request
     * @param response the response
     * @return true/false
     */
    boolean supports(HttpServletRequest request, HttpServletResponse response);

    /**
     * The username whose credentials a request this filter supports checks, when the request carries it elsewhere than
     * in the username parameter of the throttle, such as in HTTP Basic credentials checked by the endpoint itself, so
     * that the request is throttled by client address and username, and counted for the username from every client
     * address, as a login is, unless the filter says the username is no account (see
     * {@link #isAccountUsername(HttpServletRequest)}). The default names none, which leaves the username parameter to decide; a filter names
     * none either for a request it does not support.
     *
     * @param request the request
     * @return the username, or null
     */
    default @Nullable String getUsername(final HttpServletRequest request) {
        return null;
    }

    /**
     * Whether the username this filter names for the request (see {@link #getUsername(HttpServletRequest)}) is an
     * account whose failures also count from every client address together. The default says it is. A filter that names
     * the id of a client application whose secret the endpoint checks says it is not: client ids are not secret, and
     * counting them from every address would let anyone lock the application out, so its failures count under the
     * client address and that id alone, as the client authentication of the OAuth endpoints counts under the address.
     *
     * @param request the request
     * @return true if the failures of the username count from every client address
     */
    default boolean isAccountUsername(final HttpServletRequest request) {
        return true;
    }

    @Override
    default int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
