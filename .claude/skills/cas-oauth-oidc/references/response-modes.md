# OAuth and OpenID Connect: authorization response modes

Part of the `cas-oauth-oidc` skill; read its SKILL.md first.

## Authorization response modes

- `OAuth20ResponseModeFragmentBuilder` percent-encodes every parameter name and value (`UriUtils.encode`, so a space is
  `%20`) and keeps the redirect URI's query as it was encoded. Spring's `RedirectView` expands `{...}` as URI template
  variables by default: a decoded `state` carrying JSON (1Password's "Unlock with SSO") failed the redirect with
  `Model has no value for key`, and `&`, `=`, `#` or spaces broke the fragment. A builder that assembles the whole URL
  itself encodes the values and calls `setExpandUriTemplateVariables(false)`; the query mode leaves its parameters in the
  model, which `RedirectView` encodes when it appends them.
- Where an authorization response or an error sent to the redirect URI goes has one rule,
  `OAuth20ResponseModeFactory.determineResponseMode(service, requested, responseType)`: the service's `responseMode` is
  required and wins (the docs say "required"), the `response_mode` of the request applies only when the service
  registers none, else `fragment` when the response type has `token` or `id_token` and `query` otherwise; `query`
  becomes `fragment` and `query.jwt` becomes `fragment.jwt` for those response types (so the `invalid_request` that
  refuses `response_mode=query` for `token` lands in the fragment), and a JARM-registered service therefore always gets
  JWT responses. Every caller determines the mode with its response type: the code and token builders, the VC
  builder's error, and every error path (`OAuth20InvalidAuthorizationResponseBuilder`,
  `OAuth20AuthorizeEndpointController.redirectToCallbackWithError`, `OidcUnmetAuthenticationRequirementWebflowExceptionHandler`,
  the `login_required` of `OidcCallbackAuthorizeViewResolver`). `DefaultOAuth20ResponseModeFactory.getBuilder` then uses
  the mode it is given as is (only `NONE` is determined there, without a response type): determining again there,
  without the response type, let a registered `query` put an implicit token response back in the query. Never default
  to a mode by hand.
- `OAuth20ResponseModeQueryBuilder` (and `query.jwt`) set the redirect view's encoding to UTF-8 and turn off URI template
  expansion: `RedirectView` encodes model values with the request's character encoding, ISO-8859-1 when the request has
  none, which turned a `state` of `é€` into `%E9?`.
- Tests that read only `RedirectView.getUrl()` never reach template expansion: render the view with
  `MockHttpServletRequest`/`MockHttpServletResponse` and decode the `Location` fragment (`DefaultOAuth20AuthorizationModelAndViewBuilderTests`).
  `oidc-debugger-code-login-fragment` sends a JSON `state` end to end.
