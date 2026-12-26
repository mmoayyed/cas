package org.apereo.cas.support.oauth.web.response.callback.mode;

import module java.base;
import org.apereo.cas.services.RegisteredService;
import org.apereo.cas.support.oauth.OAuth20ResponseModeTypes;
import org.apereo.cas.support.oauth.web.response.callback.OAuth20ResponseModeBuilder;
import lombok.RequiredArgsConstructor;
import lombok.val;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.view.RedirectView;

/**
 * This is {@link OAuth20ResponseModeQueryBuilder}.
 *
 * @author Misagh Moayyed
 * @since 7.0.0
 */
@RequiredArgsConstructor
public class OAuth20ResponseModeQueryBuilder implements OAuth20ResponseModeBuilder {
    /**
     * Build the redirect that carries the response parameters in the query of the redirect URI. The redirect view appends
     * them, each value encoded as UTF-8 (RFC 6749, appendix B) whatever the character encoding of the request, to the
     * query the redirect URI already has; with the request's encoding, which defaults to ISO-8859-1, a {@code state}
     * with characters outside it came back to the client changed. The redirect URI is not a URI template: were its
     * {@code {...}} expanded with the response parameters, a {@code state} would land in it with only the encoding of a
     * path segment, which leaves {@code &} and {@code =} as they are.
     *
     * @param registeredService the registered service
     * @param redirectUrl       the redirect url
     * @param parameters        the response parameters
     * @return the model and view
     */
    @Override
    public ModelAndView build(final RegisteredService registeredService,
                              final String redirectUrl,
                              final Map<String, String> parameters) {
        val mv = new RedirectView(redirectUrl);
        mv.setExpandUriTemplateVariables(false);
        mv.setEncodingScheme(StandardCharsets.UTF_8.name());
        return new ModelAndView(mv, parameters);
    }

    @Override
    public OAuth20ResponseModeTypes getResponseMode() {
        return OAuth20ResponseModeTypes.QUERY;
    }
}
