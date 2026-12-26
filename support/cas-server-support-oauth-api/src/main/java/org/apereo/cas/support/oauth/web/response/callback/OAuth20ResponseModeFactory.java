package org.apereo.cas.support.oauth.web.response.callback;

import module java.base;
import org.apereo.cas.support.oauth.OAuth20ResponseModeTypes;
import org.apereo.cas.support.oauth.services.OAuthRegisteredService;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;

/**
 * This is {@link OAuth20ResponseModeFactory}.
 *
 * @author Misagh Moayyed
 * @since 7.0.0
 */
public interface OAuth20ResponseModeFactory {
    /**
     * Default bean name.
     */
    String BEAN_NAME = "oauthResponseModeFactory";

    /**
     * Determines whether the response mode type is form post.
     *
     * @param registeredService the registered service
     * @param responseType      the response type
     * @return true/false
     */
    static boolean isResponseModeTypeFormPostJwt(final OAuthRegisteredService registeredService,
                                              final OAuth20ResponseModeTypes responseType) {
        return responseType == OAuth20ResponseModeTypes.FORM_POST_JWT
               || (registeredService != null
                   && Strings.CI.equals(OAuth20ResponseModeTypes.FORM_POST_JWT.getType(), registeredService.getResponseMode()));
    }

    /**
     * Determines whether the response mode type is form post.
     *
     * @param registeredService the registered service
     * @param responseType      the response type
     * @return true/false
     */
    static boolean isResponseModeTypeFormPost(final OAuthRegisteredService registeredService,
                                              final OAuth20ResponseModeTypes responseType) {
        return responseType == OAuth20ResponseModeTypes.FORM_POST
               || (registeredService != null
                   && (Strings.CI.equals("post", registeredService.getResponseMode())
                       || Strings.CI.equals(OAuth20ResponseModeTypes.FORM_POST.getType(), registeredService.getResponseMode())));
    }

    /**
     * Determines whether the response mode type is fragment.
     *
     * @param registeredService the registered service
     * @param responseType      the response type
     * @return true/false
     */
    static boolean isResponseModeTypeFragment(final OAuthRegisteredService registeredService,
                                              final OAuth20ResponseModeTypes responseType) {
        return responseType == OAuth20ResponseModeTypes.FRAGMENT
               || (registeredService != null && Strings.CI.equals(
            OAuth20ResponseModeTypes.FRAGMENT.getType(), registeredService.getResponseMode()));
    }

    /**
     * Determines whether the response mode type is fragment JWT.
     *
     * @param registeredService the registered service
     * @param responseType      the response type
     * @return true/false
     */
    static boolean isResponseModeTypeFragmentJwt(final OAuthRegisteredService registeredService,
                                                 final OAuth20ResponseModeTypes responseType) {
        return responseType == OAuth20ResponseModeTypes.FRAGMENT_JWT
               || (registeredService != null && Strings.CI.equals(
            OAuth20ResponseModeTypes.FRAGMENT_JWT.getType(), registeredService.getResponseMode()));
    }

    /**
     * Determines whether the response mode type is query JWT.
     *
     * @param registeredService the registered service
     * @param responseType      the response type
     * @return true/false
     */
    static boolean isResponseModeTypeQueryJwt(final OAuthRegisteredService registeredService,
                                              final OAuth20ResponseModeTypes responseType) {
        return responseType == OAuth20ResponseModeTypes.QUERY_JWT
               || (registeredService != null && Strings.CI.equals(
            OAuth20ResponseModeTypes.QUERY_JWT.getType(), registeredService.getResponseMode()));
    }

    /**
     * The response mode an authorization response, or an error sent to the redirect URI in its place, is delivered with.
     * The response mode the application registers is required and wins over the one the request asks for; the mode the
     * request asks for applies when the application registers none; without either, the fragment when the response type
     * returns a token or an ID token from the authorization endpoint and the query otherwise (OAuth 2.0 Multiple Response
     * Type Encoding Practices, sections 2.1 and 5). Responses of such response types are never put in the query, so a
     * query mode becomes the fragment for them, and a JWT-secured query mode the JWT-secured fragment. An application that
     * registers a JWT-secured mode (JARM) therefore always gets JWT-secured responses.
     *
     * @param registeredService the registered service, if any
     * @param requested         the response mode the request asks for, {@link OAuth20ResponseModeTypes#NONE} when none
     * @param responseType      the response type of the request, blank when unknown
     * @return the response mode, never {@link OAuth20ResponseModeTypes#NONE}
     */
    static OAuth20ResponseModeTypes determineResponseMode(final @Nullable OAuthRegisteredService registeredService,
                                                          final @Nullable OAuth20ResponseModeTypes requested,
                                                          final @Nullable String responseType) {
        val registered = toResponseMode(registeredService == null ? null : registeredService.getResponseMode());
        val mode = registered != OAuth20ResponseModeTypes.NONE || requested == null ? registered : requested;
        val tokens = Arrays.stream(StringUtils.split(StringUtils.defaultString(responseType), ' '))
            .anyMatch(type -> Strings.CI.equalsAny(type, "token", "id_token"));
        return switch (mode) {
            case NONE -> tokens ? OAuth20ResponseModeTypes.FRAGMENT : OAuth20ResponseModeTypes.QUERY;
            case QUERY -> tokens ? OAuth20ResponseModeTypes.FRAGMENT : mode;
            case QUERY_JWT -> tokens ? OAuth20ResponseModeTypes.FRAGMENT_JWT : mode;
            default -> mode;
        };
    }

    /**
     * The response mode of the given name, as an application registers it ({@code post} is {@code form_post}).
     *
     * @param name the name
     * @return the response mode, {@link OAuth20ResponseModeTypes#NONE} when blank or unknown
     */
    static OAuth20ResponseModeTypes toResponseMode(final @Nullable String name) {
        if (Strings.CI.equals("post", name)) {
            return OAuth20ResponseModeTypes.FORM_POST;
        }
        return Arrays.stream(OAuth20ResponseModeTypes.values())
            .filter(type -> Strings.CI.equals(type.getType(), name))
            .findFirst()
            .orElse(OAuth20ResponseModeTypes.NONE);
    }

    /**
     * Register builder for mode factory.
     *
     * @param builder the builder
     * @return the oauth response mode factory
     */
    OAuth20ResponseModeFactory registerBuilder(OAuth20ResponseModeBuilder builder);

    /**
     * Gets builder.
     *
     * @param registeredService the registered service
     * @param type              the type
     * @return the builder
     */
    OAuth20ResponseModeBuilder getBuilder(OAuthRegisteredService registeredService, OAuth20ResponseModeTypes type);
}
