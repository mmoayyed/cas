package org.apereo.cas.support.oauth.web.response.callback.mode;

import module java.base;
import org.apereo.cas.support.oauth.OAuth20ResponseModeTypes;
import org.apereo.cas.support.oauth.services.OAuthRegisteredService;
import org.apereo.cas.support.oauth.web.response.callback.OAuth20ResponseModeBuilder;
import org.apereo.cas.support.oauth.web.response.callback.OAuth20ResponseModeFactory;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import lombok.val;

/**
 * This is {@link DefaultOAuth20ResponseModeFactory}.
 *
 * @author Misagh Moayyed
 * @since 7.0.0
 */
public class DefaultOAuth20ResponseModeFactory implements OAuth20ResponseModeFactory {
    private final Map<String, OAuth20ResponseModeBuilder> builders = new LinkedHashMap<>();

    @Override
    @CanIgnoreReturnValue
    public OAuth20ResponseModeFactory registerBuilder(final OAuth20ResponseModeBuilder builder) {
        builders.put(builder.getResponseMode().getType(), builder);
        return this;
    }

    /**
     * The builder of the response mode that {@link OAuth20ResponseModeFactory#determineResponseMode} picked for the
     * response: callers determine the mode with the response type of the request, since only the response type tells
     * whether the response carries tokens that must never go in the query, and this factory then uses that mode as it is.
     * Without a mode, the one the application registers applies, else the query. A JWT-secured mode with no builder, as
     * without OpenID Connect, falls back to its plain variant.
     *
     * @param registeredService the registered service
     * @param responseMode      the response mode picked for the response
     * @return the builder
     */
    @Override
    public OAuth20ResponseModeBuilder getBuilder(final OAuthRegisteredService registeredService,
                                                 final OAuth20ResponseModeTypes responseMode) {
        val type = responseMode == null || responseMode == OAuth20ResponseModeTypes.NONE
            ? OAuth20ResponseModeFactory.determineResponseMode(registeredService, OAuth20ResponseModeTypes.NONE, null)
            : responseMode;
        return Optional.ofNullable(builders.get(type.getType()))
            .orElseGet(() -> builders.get(switch (type) {
                case FRAGMENT_JWT -> OAuth20ResponseModeTypes.FRAGMENT.getType();
                case FORM_POST_JWT -> OAuth20ResponseModeTypes.FORM_POST.getType();
                default -> OAuth20ResponseModeTypes.QUERY.getType();
            }));
    }
}
