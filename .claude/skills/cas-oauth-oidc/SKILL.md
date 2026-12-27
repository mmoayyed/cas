---
name: cas-oauth-oidc
description: "CAS OAuth2/OIDC protocol behavior: token endpoint errors, RFC 8707 resource indicators, discovery, DPoP and certificate-bound tokens, client ID metadata documents, device approval, request objects and keys, client registration, response modes, OIDC logout. Use for support/cas-server-support-oauth* and oidc*; see also cas-oauth-oidc-authentication, cas-oauth-token-exchange, cas-oidc-federation and cas-jwt."
---

# OAuth and OpenID Connect

## Reference files

Read the file for the area you touch before changing or reviewing it; its rules are as binding as the ones here.

- [`references/resource-indicators.md`](references/resource-indicators.md): OAuth resource indicators (RFC 8707): the
  `resource` parameter, allowed resources and audiences.
- [`references/dpop.md`](references/dpop.md): sender-constrained tokens: DPoP proofs, nonces and `dpop_jkt`, and
  certificate-bound tokens (RFC 8705).
- [`references/client-registration.md`](references/client-registration.md): client ID metadata documents and client
  registration (redirect URI patterns, dynamic registration).
- [`references/request-objects.md`](references/request-objects.md): request objects, encrypted or signed, and the
  keystore keys that decrypt or verify them.
- [`references/response-modes.md`](references/response-modes.md): authorization response modes (query, fragment and the
  JWT-secured `*.jwt` modes).

## OAuth/OIDC token endpoint error mapping

- `OAuth20AccessTokenEndpointController` turns failures into OAuth errors in two places. A validator returning `false` is `invalid_grant`, but a validator that *throws* lands in the generic catch as `invalid_request`. So a validator must catch its own lookups: `TicketRegistry.getTicket(id, type)` throws `InvalidTicketException` for a missing ticket rather than returning `null`. Exceptions from extractors and generators go through `ACCESS_TOKEN_RESPONSE_EXCEPTIONS`, which is keyed by the exact class name (subclasses do not match) and defaults to `invalid_grant`.
- Grant-neutral exceptions in `org.apereo.cas.support.oauth.validator.token` map to the RFC 8628 / CIBA Core 1.0 polling errors: `OAuth20AuthorizationPendingException` → `authorization_pending`, `OAuth20ExpiredTokenException` → `expired_token`. Use these for any new polling grant rather than the device-code ones (`UnapprovedOAuth20DeviceUserCodeException`, `ThrottledOAuth20DeviceUserCodeApprovalException`, `InvalidOAuth20DeviceTokenException` → `invalid_grant`). The CIBA validator therefore lets expired and unapproved requests through; the extractor reports them.
- `TicketRegistry.getTicket(id)` and `getTicket(id, type)` delete an expired ticket and return nothing, so expired and unknown look the same. To report `expired_token`, look the ticket up with `getTicket(id, _ -> true)`, check `isExpired()`, and delete it yourself. That works only while the registry still holds the ticket: the registry cleaner, or a store with native TTL such as Redis, removes it, and from then on it is reported as unknown. Scenarios that assert `expired_token` set `cas.ticket.registry.cleaner.schedule.enabled=false`.
- `OidcConsentApprovalViewResolver` and `prompt=consent`: the consent view's Allow link is the original authorize URL plus `bypass_approval_prompt` and the approval key, so it still carries `prompt=consent`. Under that prompt, only `isConsentApprovalSubmitted` (a valid approval key) may let the request through; the service-level or global bypass may not. Returning a plain `false` there loops the consent screen forever.
- Consent decisions are remembered only by the browser: the consent page (`handleScopeApproval` in thymeleaf `cas.js`)
  keeps the approval key of the latest decision per client and user in IndexedDB and follows the Allow link by itself
  when the key matches; the server only checks the HMAC key on the Allow link. The key covers client, user, scopes and
  resources, so more (or fewer) scopes ask again; for `request_uri` requests the OIDC resolver adds the pushed scopes
  and resources (the query has none). Without IndexedDB the page must ask, never auto-approve. Deny (`#cancel`) is the
  same authorize URL with `deny_approval_prompt` and a separate denial key (HMAC over `deny/` + the approval input, so a
  logged deny URL never approves) in `approval_key` (`deniedApprovalUrl`); with a valid denial key
  `OAuth20AuthorizeEndpointController.redirectToCallbackWithError` reads the request as a grant would (PAR,
  request object) and sends `access_denied` + `state` to its validated redirect URI through the builder that would have
  answered (response mode, JARM, RFC 9207 `iss`; fragment by default for token response types), never to the access
  strategy's `unauthorizedRedirectUrl`. `oidc-debugger-code-login-par` (form_post, `iss`) and `oauth2-login-authzcode`
  (query) cover it; the latter also covers RFC 7009 revocation refusals.
- `prompt=none` and consent: `OAuth20AuthorizeEndpointController.presentConsentApprovalView` answers `consent_required`
  through `redirectToCallbackWithError` whenever the consent view would be shown, at both /oidc/authorize and
  /oauth2.0/authorize (an OIDC client sent to the OAuth endpoint must not get the page); the page (and so IndexedDB) is
  never loaded, so browser-remembered approvals do not renew silently (Misagh's choice: strict server-side). Client ID
  metadata document clients always get `consent_required`. `oidc-authzcode-login-prompt-none` covers
  it (client `consentclient`).
- Prompt sources: `OAuth20RequestParameterResolver.resolveEmbeddedRequestParameter` (OIDC override) reads a parameter
  of the request object, else of the pushed request (`holder.getParameters()` keeps the pushed form fields, its `request`
  JWT included; read once per HTTP request, only for the client it was issued to). `resolveRequestedPromptValues` adds
  the embedded prompt to the query/form values except `login`: the loop break after a fresh login strips `prompt=login`
  / `max_age=0` from the authorize URL (`OidcCallbackAuthorizeViewResolver`), which a JWT or pushed request cannot be
  stripped of. Embedded `prompt=login`/`max_age=0` are handled instead by `OidcEmbeddedFreshLogin` session records
  (key: digest of client + `request_uri` or request object; `pending:`/`met:` + epoch second; older than 10 minutes counts
  as absent): `OidcCasAuthenticationInterceptor.preHandle` records the request, the callback marks it met after a new
  login (`REQUEST_ATTRIBUTE_NEW_LOGIN`), the profile is usable when the record is met or the profile's
  `authenticationDate` is at or after it (that date is missing when the authentication attribute release policy leaves
  it out, hence the callback mark), the redirect action builder sends `renew`. The interceptor names the record in the
  `REQUEST_ATTRIBUTE_ANSWERED_SESSION_ATTRIBUTES` request attribute, and `OAuth20AuthorizeEndpointController` (both
  `/oauth2.0/authorize` and `/oidc/authorize`) removes those session attributes on grant and on error answers.
  Request-object claims read as `String` accept numbers and booleans (`max_age` is a JSON number); reading them with
  `getStringClaim` used to throw from the callback URL resolver. Embedded `max_age` > 0 is compared with the authentication date (interceptor, builder, callback).
  Under `prompt=none` an embedded fresh login or exceeded `max_age` is `login_required`, else gateway logins loop.
  `getJwtRequestClaim` with `Object.class` returns the raw claim (numeric `max_age`). The callback resolver unions the
  prompts of the saved URL and of the callback request (which carries `request` and `request_uri`).
- `request_uri` is bound to `client_id`: `OidcPushedAuthorizationRequestValidator` records `invalid_request` (no
  callback) on a mismatch or an unknown/expired URI, `OidcPushedAuthorizationRequestUriResponseBuilder.toAuthorizationRequest`
  refuses a pushed request of another client, and `OidcConsentApprovalViewResolver.resolvePushedAuthorizationRequest`
  ignores one. Before this, a mismatch made the validator return false silently, the interceptor treated the request as
  not an authorization request, and the code was built from the other client's pushed request. The refusal is the 401
  error view (`errorWithCallBack=false`), which `oidc-debugger-code-login-par` asserts for a reused `request_uri`; unit
  coverage is `OidcAuthorizeEndpointControllerTests.verifyPushedRequestOfAnotherClientIsRefused` and the validator and
  builder tests. `resolvePushedAuthorizationRequest` (resolver interface, OIDC override) is the client-bound, per-request
  cached lookup; `OidcCallbackAuthorizeViewResolver` uses it to send `login_required` to the pushed redirect URI.

- Claims requested with the `claims` parameter stay on the token (`OAuth20Token#getClaims`,
  `OAuth20Utils.parseUserInfoRequestClaims`). Never copy their values into authentication attributes:
  `OAuth20DefaultTokenGenerator.prepareAuthentication` used to, and the user profile, ID token and JWT access token
  merge released authentication attributes over the principal's, so the request (which the user can edit) chose the
  values of the user's claims. `oauth2-login-jwt-at` asserts forged values reach neither the JWT nor the profile.

## OpenID Connect discovery metadata

- Discovery metadata is a contract, not a description: RFC 8414 makes some entries mandatory *because* of what others advertise. `token_endpoint_auth_signing_alg_values_supported` MUST be present when `private_key_jwt` or `client_secret_jwt` is in `token_endpoint_auth_methods_supported` (and MUST NOT contain `none`). When adding an entry to one list, check whether the specification makes a second entry mandatory as a result.
- A new list (`*_supported`) or boolean in discovery also needs a row in Palantir's discovery panel (`FLOWS`, `SECURITY` or `FEATURES` in `palantir-protocols.js`): `palantir-login` fails on any published list or flag the panel does not show, unless the scenario ignores it on purpose.
- Nothing in CAS's own test suite reads this metadata as a client would, so missing entries stay invisible until a real relying party parses it. Treat a third-party client's complaint about metadata as a CAS defect until the specification says otherwise.
- Do not assert that encoding a JWT twice gives the same string. The OIDC test `keystore.jwks` holds an RSA key marked
  `"use": "enc"` and an EC key; only the EC key signs, and ECDSA (like RSA-PSS and any JWE) is randomized. Compare decoded
  values or headers, and hash the token actually issued (`IdTokenGenerationContext.encodedAccessToken`) when checking
  `at_hash`.

## Device user code approval

- The approval form at `/oauth2.0/device` carries `approvaltoken`, an HMAC of the ticket-granting ticket id keyed by the
  TGC signing and encryption keys (the TGT id itself when they are blank, so it holds on every node), and
  `OAuth20DeviceUserCodeApprovalEndpointController` checks it before it looks the user code up. Spring Security CSRF covers
  only the endpoints that configurers declare, and the authorization endpoint sets no CSRF cookie, so nothing else protects
  that POST: keep the check, and keep the hidden input in `deviceCodeApproval.html`. Error keys live under
  `cas.oauth.device.error.*`.
- CSRF protection for `CasWebSecurityConfigurer`s (how to declare protected paths): see the `cas-web-security` skill.

## Replay records, expressions, service lookups and logout

- Replay records in the ticket registry must outlive acceptance: set `ExpirationPolicy.class.getName()` to a
  `HardTimeoutExpirationPolicy` of `max(transient lifetime, until no longer acceptable)` (transient lifetime from
  `factory.getExpirationPolicyBuilder().buildTicketExpirationPolicy()`). Federation request objects: at most 10 minutes
  (`exp - now`, `exp - iat`); DPoP: `2 x skew` (nimbus accepts `iat` within ±skew). Never rely on the default TST lifetime.
- Never run client-supplied values through `SpringExpressionLanguageValueResolver`: its context exposes `#env`,
  `#environmentVars` and `#systemProperties` as maps, and map indexing needs no method or property access, so the
  allow-listed context still reads them. Service `jwks` goes through `OidcJsonWebKeyStoreUtils.resolveJsonWebKeySet`
  (expressions for locations only, inline JSON literal); federation and dynamic registration store inline JSON, and the
  `kid` of a client's keys is echoed in JWE headers. Dynamic registration also rejects expressions at intake
  (`OidcJsonWebKeyStoreJacksonDeserializer`), federation metadata does not pass through it.
- `WebApplicationServiceFactory.createService(url)` copies the current request's parameters into the service attributes,
  and the OAuth/OIDC service locator finds a service by its `client_id` attribute alone. Looking up a URL taken from the
  request (a redirect or logout URI) that way finds the requesting client whatever the URL is. Remove `client_id` from
  the service first, or check that the located service matches the URL (`OidcLogoutEndpointController`).
- Endpoint detection from requests: `OidcRequestSupport.isRequestForEndpoint` (decoded path within the application, no
  path parameters or trailing slash, as handler mappings match); never `getRequestURI()`/`getRequestURL().endsWith`,
  which `/oidc/oidcAuthoriz%65` or `;x=y` bypasses. `OAuth20HandlerInterceptorAdapter.doesUriMatchPattern` strips
  `;params` before decoding, so the OAuth/OIDC interceptors see `/oidc/oidcPushAuthorize;x=y` as PAR. MockMvc tests of encoded paths need `get(URI.create(...))`
  (the String template re-encodes `%`).
- The CIBA verification link (`oidcCiba/{clientId}/{requestId}`, emailed to the user) requires the user the request
  names, signed in to CAS: `OidcHandlerInterceptorAdapter.isCibaVerificationRequest` runs
  `requiresAuthenticationAuthorizeInterceptor` (login redirect and back, `401` for `XMLHttpRequest`), and the controller
  compares the profile it leaves in `REQUEST_ATTRIBUTE_AUTHENTICATED_PROFILE` with the request's principal id exactly,
  answering `403` otherwise (also for the `/**/oidcCiba/...` mappings the interceptor does not cover). The request
  principal is resolved from the hint (`login_hint=casuser@apereo.org` gives principal id `casuser@apereo.org`), so the
  profile matches when its id equals the request principal id, a value of one of the profile attributes named by
  `cas.authn.oidc.ciba.verification.principal-attributes` (default `email`) does, or, for a request named by
  `id_token_hint`/`login_hint_token` only, the subject CAS issues to the link's client for the signed-in user equals the
  hint's raw `sub` (`OidcCibaRequest.ATTRIBUTE_HINTED_SUBJECT`, an authentication attribute of the request, kept by
  `OidcCibaRequestCompactor` as an optional last field) (`determinePrincipalForClient`), exactly, case included. Never
  compare the client subject with a `login_hint`: with a username attribute provider (nickname), the user whose value is
  `bob` would approve `login_hint=bob` meant for someone else. Neither hint is a subject CAS issued: a `login_hint_token`
  `sub` is whatever the client signed. So the tokens are always issued for the approving user, never for the principal the
  hint resolved to: `determineApprovingPrincipal` returns the client principal of the signed-in user (id = username for
  the client, attributes = CAS principal attributes merged with the released ones) and the controller replaces the
  request's principal with it (`OidcCibaRequest.approvedBy`, keeping the request's authentication attributes) before
  every delivery handler; poll and ping store that request with `updateTicket`
  (`OidcCibaControllerTests.verifyTokensAreIssuedForApprovingUser`: Mallory whose nickname is `bob` approves a
  `sub=bob` request and gets tokens with her own attributes). That subject is computed
  forward, never reversed (pairwise cannot be): the CAS principal of the profile's TGT (`TicketGrantingTicket` profile
  attribute; stateless: the `Principal` attribute; else the profile), the client's attribute release policy, then its
  username attribute provider, as `DefaultCentralAuthenticationService` does at service ticket validation, which is where
  ID token subjects come from (the access token principal is already the provider's username; the ID token generator
  applies no provider). The profile id itself may be another client's pairwise id, because the verification link has no
  `client_id` and the interceptor accepts any client's profile, so never compute from it when the TGT is there. A
  `StaticRegisteredServiceUsernameProvider` names everyone alike and never matches a hinted subject. Sending the email still needs the
  attribute repository to resolve the hinted subject (`Principal does not contain required attributes`), which a
  pairwise id usually is not. The POST is also CSRF-protected
  (`oidcProtocolEndpointConfigurer.getCsrfProtectedEndpoints`), and the link's client id must be the request's, since
  tokens go to the link's client. A POST to the link without a CAS login is `401`, never saved and redirected
  (`OidcCasAuthenticationInterceptor.getLoginResumption`, see `cas-oauth-oidc-authentication`). `oidc-login-ciba` signs in as
  `casuser` (JSON attribute repository: `email=casuser@apereo.org`) for `login_hint=casuser@apereo.org` and shows
  `otheruser` (other id and email) refused; a stub attribute repository gives every user the same email, so it cannot
  show a refusal. `OidcCibaControllerTests.verifyOnlyRequestedUserApprovesRequest`, `verifyRequestedUserMatchedByEmailAttribute`,
  `verifyRequestedUserMatchedByPairwiseSubject`, `verifyRequestedUserMatchedByAttributeSubject`.
- CIBA `login_hint_token` (`OidcCibaController.verifyLoginHintToken`): CIBA Core leaves its format to the deployment
  (7.1) and asks that it be signed by its issuer (14); CAS reads it as a JWT signed by the client whose `sub` names the
  user, verified like the client's request objects through `OAuth20RequestParameterResolver.resolveJwtRequestParameters`
  (client `jwks`, HMAC with client secrets in the OIDC resolver, JWE to CAS decrypted, `alg: none` refused). Unverifiable
  or no `sub` is `invalid_request` ("Login hint token cannot be verified"), a past `exp` (plus skew) is
  `expired_login_hint_token` (CIBA 13). It used to parse `getLoginHint()` unverified, so the token never named anyone
  (`OidcCibaControllerTests.verifyLoginHintToken`).
- CIBA signed authentication requests (`OidcCibaController.validateRequestObject`): asymmetric only, `iss` = client,
  `aud` contains the issuer, `exp`/`iat`/`nbf`/`jti` required, within the OIDC core skew, `iat` not in the future,
  exp − iat and exp − nbf at most 60 minutes (FAPI CIBA), `jti` kept as a transient session ticket until exp + skew;
  refused with `invalid_request`. The controller wraps a request without `client_id` with the authenticated client id
  (`withAuthenticatedClientId`), since the request parameter resolver verifies request objects with the client of the
  `client_id` parameter.
- OIDC logout follows a `post_logout_redirect_uri` that matches any registered CAS service, not only the client's own
  URIs. That is intended: deployments are expected to tighten the service registry and remove the catch-all
  `^(https|imaps)://.*` service, so do not report it as an open redirect
  (`OidcLogoutEndpointControllerTests.verifyPostLogoutRedirectToAnotherRegisteredApplication`).
- Error responses take `state` from the request object (or pushed request) first, then the raw URL/form parameter
  (`OAuth20InvalidAuthorizationResponseBuilder`, RFC 9101 section 6.3), as the redirect URI is resolved;
  `resolveEmbeddedRequestParameter` reads the request object in plain OAuth too (OIDC adds pushed requests). Never read
  `state` through `resolveRequestParameter` alone: its fallback URL-decodes the already decoded parameter again.
- OpenID Federation: see the `cas-oidc-federation` skill. Unsigned JWTs and token signing rules shared with other modules: see the `cas-jwt` skill.
- Public clients (`OAuth20Utils.isPublicClient`: no non-blank secret, and method blank, `none` or a `client_secret_*`
  method, since such a client authenticates with anything) must use S256 PKCE
  (`OAuth20Utils.isProofKeyForCodeExchangeAcceptable`): checked by `OAuth20AuthorizationCodeResponseTypeAuthorizationRequestValidator`
  (only when its supported response types include `code`, so the implicit `token` subclass is exempt; error with callback)
  and, for PAR, by `OAuth20AuthorizationCodeAuthorizationResponseBuilder.verifyPushedAuthorizationRequest` (the VC builder
  falls back to it). Puppeteer scenarios with public clients send the RFC 7636 example challenge
  (`E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM`, verifier `dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk`). Discovery lists only
  S256 by default; an unsupported method in a request becomes blank and is checked as `plain` for confidential clients.
  Refresh tokens of public clients always rotate (`AccessTokenRefreshTokenGrantRequestExtractor.isTokenRedeemedOnce`).
  RFC 9207 `iss` is on by default.
  Compare the method exactly (`Strings.CS`): the authorize endpoint keeps only exact matches of the supported methods on
  the code, so a check that ignores case lets `s256` through and the code ends up checked as `plain`. Test helpers that
  build services without a secret (cleared `clientSecrets`, bare `new OAuthRegisteredService()`) make public clients, so
  their code-flow requests need an S256 challenge (`EncodingUtils.encodeUrlSafeBase64(DigestUtils.rawDigestSha256(verifier))`).
- Supported scopes come from `OidcServerDiscoverySettingsFactory.resolveScopesSupported` (discovery scopes, credential
  scopes, MCP scopes), used by the request parameter resolver, discovery, consent and the registration translator; use
  it rather than `getDiscovery().getScopes()` where a request scope is accepted. `resolveRequestedOnlyScopes` (credential
  scopes not among the discovery scopes, `mcp:write`) are given to self-registered clients only when they ask for them.
- An explicit `code_challenge_method` not in `OAuth20RequestParameterResolver.resolveSupportedCodeChallengeMethods()`
  (discovery list, case-sensitive) is refused by the code validator with `invalid_request` (RFC 7636 4.4.1); a challenge
  without a method asks for `plain` (RFC 7636 4.3) and is refused the same way when `plain` is not in that list (the
  default). A verifier mismatch is a grant error, not a client one: `OAuth20ProofKeyCodeExchangeAuthenticator` throws an
  `OAuth20ClientAuthenticationResponseException` with 400 `invalid_grant` (RFC 7636 4.6), which the client
  authentication interceptor writes as is; a plain authentication failure there only yields a bare 401. Public clients
  may never use a refresh token as token exchange subject. Validator
  error redirects go through `OAuth20AuthorizationModelAndViewBuilder` (the OIDC one adds RFC 9207 `iss`), never the
  response mode factory directly.
- `DefaultOAuth20ClientSecretValidator` accepts any secret from a client that has none, so grants meant for confidential
  clients must refuse public clients themselves: `OAuth20ClientCredentialsGrantTypeTokenRequestValidator.validateInternal`.
- `OidcHandlerInterceptorAdapter` covers `/oidc/**` only; `/oauth2.0/authorize` takes OIDC clients too. An OIDC rule that
  must hold on every authorize path, such as required PAR, needs its own interceptor on the OAuth path
  (`OidcPushedAuthorizationRequiredInterceptor`, registered in `OidcEndpointsConfiguration.oidcWebMvcConfigurer`).
- `OidcMultifactorAuthenticationTrigger` reads `acr_values`, else the `acr` claim of `claims` (`id_token` or `userinfo`,
  `value` or `values`), each from the request or from the query of the `service` URL the login flow carries.
- Redirect URIs are checked by `OAuth20Utils.checkCallbackValid`: a loopback URI (`http`, `localhost`/127.0.0.0/8/[::1])
  also matches without its port, or against a `\Q...\E` literal of the service id on another port. Never compare redirect
  URIs with `service.matches` alone where a request redirect URI is validated.
- The authorize endpoint binds the request's `redirect_uri` to the code as an authentication attribute
  (`bindRedirectUri`, like `dpop_jkt`; retained by the stateless code compactor); the code grant validator requires the
  token request's `redirect_uri` to equal it exactly. Codes built in tests without that attribute skip the check.
- `OidcJwtAuthenticator` accepts a client assertion only with the issuer (`determineIssuer(registeredService)`) as its
  sole `aud` and `typ` absent, `JWT` or `client-authentication+jwt` (rfc7523bis). Tests build assertions with the issuer
  as audience, never the token endpoint.
- `OAuth20TokenResponseTypeAuthorizationRequestValidator` (also the `id_token` validators) refuses `query`/`query.jwt`
  response modes, from the request or the service's `responseMode`, and `id_token` requests without `nonce`.
- `maxActiveTokens` (access and refresh token expiration policies, else `max-active-tokens-allowed`) is a client-wide
  quota shared by all users: it counts the client's unexpired tokens of that kind, whatever the user, session (or none:
  client credentials, refresh, token exchange) and redirect URI (`OAuth20Utils.isActiveTokenLimitReached`); it used to
  apply only with a ticket-granting ticket and counted every ticket naming the redirect URI. The count asks the registry
  with `TicketRegistryQueryCriteria.filter` (client match) and `count` = the limit, so registries stream, decode and
  stop at the limit; below the limit (the usual case) it is still a scan of that token type per token issued. The OIDC
  dynamic registration access token (scope `client_configuration_scope`) is neither refused nor counted, or a client
  registered under a limit of one could never get a token. The access token that stands for a token exchange subject
  token CAS did not issue (ID token, outside issuer) comes from `OAuth20AccessTokenFactory.createSubjectTokenRepresentation`,
  which is never stored, so it is neither counted nor refused. Stateless compactors expand through the same factories,
  which then query the stateless registry and find nothing.
- `/actuator/oauthTokens?username=` matches the user exactly (`TicketRegistryQueryCriteria.exactPrincipal`), as the
  account profile does; never list tokens to an operator or user by a case-insensitive principal match.
- A refresh token issued by the refresh grant is capped at the presented refresh token's maximum expiration
  (`keepRefreshTokenGrantLimit`); token responses add `refresh_token_expires_in`.
- `device_code` stays in the `response-types-supported` setting (it turns the device flow on) but is filtered out of the
  discovery document.
