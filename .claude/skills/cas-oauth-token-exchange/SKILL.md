---
name: cas-oauth-token-exchange
description: "OAuth token exchange (RFC 8693) and OIDC native SSO: subject and actor tokens, who may exchange whose tokens (token exchange policy), resources and audiences, requested token types, the act claim, device secrets, proof-of-possession binding, errors. Use when touching the token exchange grant, its policy or native SSO."
---

# Token exchange and native SSO

General OAuth/OIDC protocol rules (resource indicators, DPoP, request objects) are in the `cas-oauth-oidc` skill.

## Token exchange (RFC 8693)

- Subject and actor tokens of the `access_token` and `jwt` types go through `OAuth20Utils.resolveAccessToken`: an opaque id
  or a CAS JWT, verified by `OAuth20JwtAccessTokenDecodableCipher` with the keys of the service its header names
  (`RegisteredServiceCipherExecutor.CUSTOM_HEADER_REGISTERED_SERVICE_ID`, OIDC signs JWT access tokens that way), then
  its `jti` loaded from the registry. The registry token is the subject (principal, scopes, client, TGT); never read
  `sub`/`iss` claims or call `unpack(Optional.empty(), ...)` for tokens CAS issued, which only tries the default keys.
  Service JWT keys may be symmetric secrets the client holds, so claims verified with them prove nothing.
- An ID token is a subject only for native SSO, and only with the device-secret actor
  (`OidcTokenExchangeGrantTypeTokenRequestValidator.ensureDeviceSecretActorToken`, called by the validator and the OIDC
  extractor; `invalid_request`), or for an ID-JAG (below). `BaseTokenSigningAndEncryptionService.decode` checks no `exp` or `aud`. The OIDC
  extractor builds the ID token's user with `buildIdTokenUserProfile`: the subject and the claims other than protocol ones
  (`aud`, `exp`, `sid`, `sid_ref`, `ds_hash`...), never the client profile of the request.
- The exchanged token carries the subject's ticket-granting ticket (`TokenExchangeRequest.ticketGrantingTicket`; native
  SSO: the session of `sid_ref`) and `OAuth20DefaultTokenGenerator.limitExpirationToSubjectToken` caps its lifetime at
  the subject's; keep both when changing the exchange path.
- Who may exchange whose tokens is the requester's policy: a client always exchanges its own tokens, others' only when
  `allowedSubjectClientIds` lists their client ids (full, case-sensitive match; `verifySubjectClient`, `invalid_request`).
  Actors follow the same rule with `allowedActorClientIds`: the validator resolves the actor (`extractActorClientId`;
  OIDC: an ID token verified with its client's keys; the native SSO device secret names no client) and refuses another
  client's actor in `verifyActorClient`. Keep the two lists named alike.
  Without `allowedAudience`, an `audience` must be a registered client id (`isRegisteredAudience`; OIDC adds its issuer,
  which native SSO sends), else `invalid_target`. Native SSO is cross-client, so the second app's policy lists the first.
  Both policy fields are also Palantir wizard fields (`palantir-services-wizard-oauth.js`, suggestions, and the
  `palantir-services-editor` round trip).
- The JWT access token reads `act` from the token's own authentication (`OAuth20JwtAccessTokenEncodableCipher
  .collectClaimsForAccessToken`), never through the authentication attribute release policy: a service whose release
  policy denies everything still gets `act`, or the delegated token would read as one issued to the subject.
- A refused actor refuses the exchange (never issue without it), and `OAuth20DefaultTokenGenerator.determineActor` keeps
  the subject token's `act`, nesting it under a new actor (RFC 8693 section 4.1). `act` holds `sub` and `client_id`: the
  base extractor stamps the actor token's client id on the actor authentication (`client_id` attribute; ID-token actors
  get it from the authentication builder), and `determineActor` reads it from there. `iss` waits for E1 (external
  actors). Per-user actor authorization is the policy's `allowedActorsAttribute` (in `canSubjectTokenActAs`): the
  subject token's principal attribute of that name must list the actor's `sub`, exactly (never authentication
  attributes, which a client can influence); `may_act` is not issued or read yet. `buildActorTokenAuthentication` drops
  the attributes named by the actor token's requested user info claims (`OAuth20Utils.parseUserInfoRequestClaims`)
  before `requiredActorTokenAttributes` sees them: tokens issued before 8.2 carry those claims, as the client sent them,
  in their authentication.
- The exchanged token goes through `bindProofOfPossession` like other grants, and the validator's `verifyTokenBinding`
  makes a DPoP-bound subject or actor token need a proof with its key (`invalid_dpop_proof`) and a certificate-bound one
  the client's certificate digest on the profile (`invalid_request`).
- Native SSO (Native SSO for Mobile Apps draft 07, section 4): the OIDC extractor's `extractRequest` drops an
  `audience` that is the issuer and asks for a refresh token when the application generates them (the generator issues
  it with the exchanged scopes, in the subject's session); the response adds `id_token` with `openid`
  (`OAuth20AccessTokenResponseResult.subjectTokenType`). The device secret is a proof, not an actor:
  `verifyDeviceSecret` checks `isActorTokenTypeAllowed`, the `ds_hash` (`MessageDigest.isEqual`) and the session, and
  the exchange has no `act`. The OIDC validator's `ensureConsentIsNotRequired` answers `interaction_required`
  (`OAuth20InteractionRequiredException`, mapped by the token endpoint) unless the approval prompt is bypassed.
- Native SSO device secrets (draft 07, sections 3.2 and 3.4.3): `OidcIdTokenGeneratorService.determineDeviceSecret`
  issues them for the code and refresh grants with `device_sso`. A refresh request's `device_secret` (read by
  `AccessTokenRefreshTokenGrantRequestExtractor`, carried by `AccessTokenRequestContext`, the response result and
  `IdTokenGenerationContext`) is kept when valid: the refreshed ID token gets its `ds_hash` and `sid_ref` and the
  response no `device_secret`. A missing or invalid one gets a new secret with an ID token bound to it; never rotate a
  valid one. Validity is a `TransientSessionTicket` record keyed by a digest of the secret itself (never by `ds_hash`,
  which ID tokens disclose) and naming the TGT, expiring with the TGT; stateless TGTs get no record, so each refresh
  there issues a new secret.
- Identity Assertion JWT Authorization Grants (ID-JAG, draft-ietf-oauth-identity-assertion-authz-grant-06):
  `requested_token_type` `OAuth20TokenExchangeTypes.ID_JAG`, OIDC only (`isIdJagRequested`). The OIDC validator's
  `verifyIdJagRequest` runs after the base validation (so the resolution is reused): a confidential client whose
  username attribute leaves the principal id unchanged (the ID-JAG `sub` is the principal id, the same for every client;
  OAuth tokens carry the client's user id and an ID token cannot be traced back to its principal, so pairwise or
  attribute ids are refused), no actor token and no subject that names an actor (ID-JAGs carry no `act` yet; refusing
  keeps delegation from turning into a grant for the subject alone), and an ID token subject (`verifyIdJagIdToken`:
  CAS-issued, positively an ID token by `sid` = `DigestUtils.sha(jti)` and `typ`, unexpired, `aud` and `client_id` the
  requester, and its session still valid: `locateIdTokenSession` finds the TGT among `getSessionsFor(sub)` whose
  `DigestUtils.sha512(id)` is the `jti`, cached as a `SESSION` resolution, and the extractor makes it the exchange's
  session) or a refresh token under the refresh-token-subject rules. `verifyTargets` (base hook, overridden) wants
  exactly one audience (`invalid_request`) listed in the policy's `idJagAudiences` (`invalid_target`); the policy's
  `allowedAudience` does not apply. The base extractor reads ID-JAG scopes from the raw `scope` parameter, split on
  spaces: the resolver's `resolveRequestScopes` drops scopes discovery does not list, and every resolver method URL-decodes
  values the container already decoded (a `+` becomes a space). It takes the audience alone as target; the OIDC
  `extractIdJagRequest` keeps the scopes `filterIdJagScopes` allows (`invalid_scope` when none). The generator builds an
  unstored token as for an ID token, with the requested resources, and hands the attribute filter a copy of the scopes:
  `OidcProfileScopeToAttributesFilter.filter` retains discovery scopes in the set it is given. `OidcAccessTokenResponseGenerator`
  signs the ID-JAG (`typ` `oauth-id-jag+jwt`, the issuer's ID token key, never encrypted) with `client_id` from
  `getIdJagClientId` (default: the requester's), `auth_time`, `cnf` (`jkt` before `x5t#S256`), at most
  `cas.authn.oidc.id-token.id-jag-max-time-to-live`. Discovery adds `identity_chaining_requested_token_types_supported`
  with the token exchange grant. Palantir: two mapped fields (the client id value may be empty), `id-jag` among the
  requested token type suggestions. Not yet: `email`/`aud_sub`, `acr`/`amr`, `tenant`, `act`, accepting ID-JAGs.
- Trusted issuers outside CAS (E1 part 2): `cas.authn.oauth.trusted-issuers` defines them, `OAuth20TrustedIssuers`
  (`DefaultOAuth20TrustedIssuers`, in the configuration context) finds the issuer a JWT claims (unverified `iss`) and
  verifies with nimbus: issuer keys from the settings JWKS (inline, URL, resource) or the metadata `jwks_uri` (OIDC then
  RFC 8414 location; metadata `issuer` must match), asymmetric algorithms only, `typ` given by the caller, `iss`/`sub`/
  `exp` required; an issuer is fetched at most once a minute (also after a failed fetch, which keeps the earlier keys)
  and by one request at a time (per-issuer `ReentrantLock`, `tryLock` when keys are at hand). The policy's `allowedSubjectIssuers` (exact
  match) lists the issuers an application accepts, for token exchange subjects and ID-JAG redemption alike. Token
  exchange: `findOutsideIssuer` (base validator; `jwt`, OIDC also `id_token`; never CAS's own issuers) routes the
  subject to `verifyOutsideSubjectToken` (policy listing the issuer checked before any fetch; `aud` =
  `getOwnAudiences()` or an audience the client's policy lists (`allowedSubjectAudiences`, exact; never issuer-wide settings, which let client B exchange client A's tokens); a token accepted only through `getOwnAudiences()` must name its client (`verifyOutsideSubjectClient`: `client_id`, else `azp`, equal to the requester or `isSubjectClientAllowed`, none refused), no `act`, `cnf` proven through `OAuth20Utils.isConfirmationProven`
  (`invalid_dpop_proof` / certificate `invalid_request`), a public client only with a bound token; claims kept as
  `OUTSIDE_SUBJECT_CLAIMS`) and `verifyOutsideSubject` (no actor token, access token or JWT only); the subject belongs to the requester. The extractor treats the subject as outside only when the validator kept
  those claims, builds the user with `buildOutsideSubjectProfile` (principal resolution of `sub`; a `NullPrincipal`
  falls back to `sub`; no claims copied) and enforces the application's access strategy for that user
  (`verifyOutsideSubjectAccess`, also used by ID-JAG redemption: the user never signed in to CAS), an unstored access token expiring at the outside `exp`, no session, and sets
  `AccessTokenRequestContext.subjectTokenIssuer`, which keeps the generator from recording the exchange and the OIDC
  extractor from treating an outside ID token as native SSO. ID-JAG redemption is its own OIDC validator and extractor
  (`OidcAccessTokenIdJagGrantRequest*`) for jwt-bearer assertions whose `typ` is `oauth-id-jag+jwt`; the self-signed
  jwt-bearer classes skip those, and the interceptor authenticates jwt-bearer requests whose extractor
  `requestMustBeAuthenticated()`. Checks: issuer listed, `aud` exactly the CAS issuer, `client_id` the authenticated
  client, no `act`, `cnf` proven (`OAuth20Utils.isConfirmationProven`: `jkt` against the DPoP confirmation, `x5t#S256` against
  the certificate digest, else refused), `jti` and `iat` present (draft 3.1), a public client only with a bound grant
  (draft 4.4), `jwt-dpop` not supported, resources valid, issued for those the client may ask for (a subset), scopes from
  the `scope` claim, no refresh token. Each grant is redeemed once (draft 4.4.4): a service-less `TransientSessionTicket`
  keyed by a digest of issuer + `jti`, recorded after the access strategy passes and kept until `exp` plus
  `OAuth20TrustedIssuers.MAXIMUM_CLOCK_SKEW` (a stateless registry keeps none). Error codes follow draft 4.4.3:
  verification failures and replays are `invalid_grant` (plain extractor exceptions); a public client with an unbound
  grant is `invalid_client` (`OAuth20InvalidClientException`); no acceptable resource, or an access strategy refusing
  the user (`PrincipalException`/`UnauthorizedServiceException` only), is `access_denied` (`OAuth20AccessDeniedException`);
  an issuer the policy does not list stays `invalid_grant`, checked before any key fetch. `ACCESS_TOKEN_RESPONSE_EXCEPTIONS`
  is a `Map.of` at its 10-pair limit; switch to `Map.ofEntries` before adding another. Discovery adds `authorization_grant_profiles_supported` when jwt-bearer is
  supported and trusted issuers exist. Tests: `OidcAccessTokenEndpointControllerTests.MvcTests` (trusted issuer from
  `trusted-issuer-jwks.json`), `DefaultOAuth20TrustedIssuersTests` (in the OIDC test tree); scenario `oidc-token-exchange` signs with `trusted-issuer-keys.json` (`*.jwks` files under ci/tests/puppeteer are git-ignored).
- Token exchange resolves each token, application, ID token and native SSO session once per request through
  `OAuth20TokenExchangeResolution` (oauth-core-api): the validator `begin`s it, the extractor reads through it and `end`s
  it in a `finally`, keyed by what the request presented (`accessToken`, `registeredService`, `resolve(kind, key, ...)`;
  OIDC: `OidcTokenExchangeGrantTypeTokenRequestValidator.verifyIdToken`, `locateTicketGrantingTicket(request, claims)`).
  New lookups on the exchange path go through it, not straight to the registry or the services manager.
- A token exchanged by another client than the subject's is issued for the requester's service
  (`AuthenticationBuilder.buildService`), as other grants do; only a same-client exchange keeps the subject's service.
- An exchanged access token is built by `OAuth20DefaultTokenGenerator.exchangeTokenForAccessToken`, not
  `createAccessToken`: it records `TOKEN_EXCHANGE` and response type `NONE`, keeps only how the user signed in
  (`keepUserAuthentication`: date, `authenticationMethod`, handlers, `credentialType`, the MFA context attributes; from
  the session, else the subject token) and runs the customizers through `customizeAccessToken`. Never copy the subject's
  authentication attributes wholesale: scope, DPoP/`cnf`, `act` and claims belong to the subject's request.
- An access token created for response type `id_token` (implicit `id_token`, the ID-token token exchange) only carries
  what the ID token is built from: the generator never stores it (`isAccessTokenStored`), and
  `OAuth20DefaultAccessTokenFactory` neither tracks it under the session nor applies `maxActiveTokens` to it. It keeps
  its session reference: the ID token's `jti`, `sid` and `auth_time` come from the session.
- Revoke OAuth tokens with `OAuth20Utils.revokeToken(registry, id)`, never a bare `deleteTicket`: it takes a refresh
  token's access tokens and, recursively, the tokens exchanged from a token, which the generator records under the
  subject (`getExchangedTokensTicketId`, `EXCHANGED_TOKENS`, a transient ticket expiring with the latest recorded token).
  The revocation endpoint, code replay and the token management endpoint use it. Such index records are created
  without a service: a transient ticket is a `ServiceAwareTicket`, and `ticketRegistry.countTicketsFor(service)` (the
  `maxActiveTokens` check) would count one that names the application.
- Token exchange policy `requireActorToken` (interface `requiresActorToken()`, deliberately not a bean getter so Jackson
  adds no property) is checked in the validator; the native SSO device secret does not satisfy it. `maxTimeToLive` is
  applied by the generator's `limitExpirationToTokenExchangePolicy` to exchanged access tokens and, in
  `generateRefreshToken` for the token exchange grant, to the native SSO refresh token, through the same
  `limitExpiration` as the subject cap; exchanged ID tokens follow the access token.
- Refresh tokens in token exchange (RFC 8693 section 3). As subject: only the client's own, only with the requester's
  `allowRefreshTokenSubject` (`allowsRefreshTokenSubject()`, not a bean getter; `verifyRefreshTokenSubject` runs before
  `verifySubjectClient`, so `allowedSubjectClientIds` never extends to them); resolved by
  `OAuth20Utils.resolveRefreshToken` (JWT decoded as the refresh grant does) through `OAuth20TokenExchangeResolution`.
  The exchange path takes the subject as `OAuth20Token` (`determineActor`, `keepUserAuthentication`, the scope filter's
  five-argument `filter`). The access token factory copies `authorization_details` from the token it is given
  (`OAuth20Utils.getAuthorizationDetails`: codes and refresh tokens), so `exchangeTokenForAccessToken` clears them on
  the exchanged token: exchanged tokens carry none. As issued token: `isIssuableTokenType` needs `generateRefreshToken` and the refresh grant;
  `exchangeTokenForRefreshToken` builds it like an exchanged access token (`buildExchangedAuthentication`), with the
  targets as audience and both caps, refuses a stateless registry (compact tickets drop `act`), and the response is the
  RFC shape (`buildRefreshTokenResponseModelForTokenExchange`: `access_token`, `N_A`, no `refresh_token` member). Such a
  refresh token is recognized by its authentication's `grant_type` (token exchange), which rotation hands on
  (`isExchangedRefreshToken`); it carries the exchange's requested resources (the extractor sets the context's
  `resources`), so the refresh grant's `narrowRequestedResources` holds requests to them. The refresh grant keeps its
  audience and expiry on refreshed and replacement tokens (`keepExchangedRefreshTokenLimits`; a request naming other
  resources narrows the access token's audience to them only when they are among the targets, checked by
  `verifyExchangedRefreshTokenTargets` before the refresh token is consumed, else `invalid_target`) and records them under it (`recordTokensRefreshedFromExchange`, which also links a
  renewed refresh token's record both ways), so revoking the subject still reaches them.
- Token exchange policy patterns match the whole value: resources and client-id lists case-sensitively
  (`RegisteredServiceOAuthResourceMatcher`), `allowedAudience`, the token-type lists and `requiredActorTokenAttributes`
  ignoring case (the policy's `matches`); never `RegexUtils.find`. Every requested audience must match.
- Targets (RFC 8693 section 2.1): read every repeated `resource` and `audience` with `resolveRequestedResources` and
  `resolveRequestedAudience`; `resolveRequestParameters` reads only the first value of a parameter (split on spaces).
  The extractor puts audiences then resources in `AccessTokenRequestContext.tokenExchangeTargets` (the first resource
  stays the token's service), and the generator makes them the exchanged token's audience, which the JWT and
  introspection take through `OAuth20Utils.determineAudience`.
- A requested ID token is the issued token (RFC 8693 section 2.2.1): the OIDC response generator's
  `buildIdTokenResponseModelForTokenExchange` puts it in `access_token` with `TOKEN_TYPE_NOT_APPLICABLE` (`N_A`) and its
  own `expires_in`, no `id_token` member, and generates it with response type `id_token`, so it has no `at_hash` over
  the transient access token, which is never stored. The validator's `isIssuableTokenType` admits access tokens and
  JWTs, and OIDC adds ID tokens for OIDC applications; `OidcIdTokenGeneratorService.limitExpirationToAccessToken` caps
  an exchanged ID token at the exchanged (so the subject) token's expiry.
- Token exchange errors follow RFC 8693 section 2.2.2: the validator throws (generic catch, `invalid_request`) for an
  invalid request or subject token and `OAuth20InvalidTargetException` when the policy's `isTargetAllowed` refuses;
  extraction-phase refusals of the actor throw `OAuth20InvalidRequestException` (mapped to `invalid_request` by
  `ACCESS_TOKEN_RESPONSE_EXCEPTIONS`; a plain `IllegalArgumentException` there is `invalid_grant`). The native SSO
  device-secret path keeps `invalid_grant` for an ended session, as the draft asks. A disallowed grant type is still
  `invalid_grant`, as for every grant.
- An access token issued with a DPoP proof is always returned as a JWT (the encodable cipher's
  `shouldEncodeAsJwt`), whatever the service says; tests read an access token from a response with
  `OAuth20Utils.resolveAccessToken(ticketRegistry, accessTokenJwtBuilder, value)`, never `ticketRegistry.getTicket(value)`.
- Tests encode a mock access token as a JWT with `OAuth20JwtAccessTokenEncoder.toEncodableCipher(context, service, token,
  token.getService(), true)` after `servicesManager.save(service)`, which assigns the id the JWT header names. Scenarios:
  `oauth2-token-exchange` (also `maxTimeToLive`, refresh token subjects, the revocation cascade checked by introspection),
  `oidc-token-exchange` (JWT subjects, another client, native SSO refusals, ID-JAG), `oidc-token-exchange-delegation` (actor
  client lists, `requireActorToken`, nested `act`, `allowedActorsAttribute` and `requiredActorTokenAttributes` against
  the `claims` parameter, DPoP-bound subject and actor tokens).
