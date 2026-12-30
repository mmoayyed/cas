# OAuth and OpenID Connect: request objects and keys

Part of the `cas-oauth-oidc` skill; read its SKILL.md first.

## Request objects and keys

- Encrypted request objects (OIDC Core 6.3.1): `OidcRequestObjectDecrypter` (oidc-core-api, bean `oidcRequestObjectDecrypter`)
  decrypts with every encryption key of the OIDC keystore with a private key, any rotation state (read through
  `OidcJsonWebKeystoreGeneratorService`, like the JWKS endpoint; the keystore cache holds only current keys, but clients
  encrypt to whatever the JWKS lists; the decrypter takes it as a `Supplier` because it is an `@EventListener` for
  keystore events that the generator publishes while it is created, so a direct dependency is a circular reference
  whenever the keystore is generated at startup), by `kid` or each key in turn; algorithms limited to the discovery lists, `zip`
  refused; an encrypted unsigned payload becomes a `PlainJWT`. It runs through the
  `DefaultOAuth20RequestParameterResolver.decryptRequestObject` hook (OIDC resolver overrides it) before
  `JwtBuilder.unpack`, which verifies with the client's keys; never let `unpack` see a JWE: its service cipher decrypts
  with the private keys of the client's own JWKS. The federation interceptor decrypts through an `ObjectProvider` (no OIDC
  bean on TA/intermediate instances) and keeps replay digests on the encrypted object. Discovery defaults advertise only
  `RSA-OAEP`, `RSA-OAEP-256`, `ECDH-ES*` (no `RSA1_5`, no symmetric key wrap).
- Request objects that cannot be decrypted or verified: `OAuth20RequestParameterResolver.isRequestObjectVerified`, checked
  in `BaseOAuth20AuthorizationRequestValidator.preValidate` after the redirect URI, refuses with `invalid_request_object`
  (callback). The resolver itself still answers such a request from the query parameters (the claims are dropped), so
  anything reading parameters before the validators must not trust them; tests that pass a `request` must sign it with
  a key the client's JWKS publishes for signing.
- Request objects: `DefaultOAuth20RequestParameterResolver.unpackRequestObject` is the verification hook; the unpacked
  request object is cached as a request attribute, so tests need a fresh request for each verification they assert;
  `OidcRequestParameterResolver` verifies `HS*` with the client's secrets that `OAuth20ClientSecretValidator` (expiry,
  cipher executor) keeps, decoded (min length per alg via
  `MACSigner.getMinRequiredSecretLength`), the rest through `JwtBuilder.unpack` with the client's keys. Clients without
  keys otherwise fall back to CAS's own token keys, which never verify a client's object.
- `OidcRequestObjectDecrypter.getDecryptionKeys()` is the cached (JWKS cache period) source of CAS encryption keys in
  any rotation state; the OID4VP verifier decrypts `direct_post.jwt` with it after its current keys. `RSA1_5` is filtered
  from the permit list and from discovery. `oidcDefaultJsonWebKeystoreCache` holds CURRENT keys only.
- OIDC keystore key algorithms: `OidcJsonWebKeyStoreUtils.getSigningAlgorithm(JsonWebKey)` is the one curve-to-`alg`
  map (P-256/384/521, secp256k1, RSA → `RS256`, else null); reuse it (OID4VC issuer and verifier do) instead of writing
  another. Generated EC signing keys carry it, EC encryption keys carry no `alg` (like RSA ones). Key size 384 → P-384,
  512 or 521 → P-521, anything else → P-256.
  `OidcJsonWebKeystoreGeneratorService.toJsonWebKeyStore` corrects stored EC keys whose `ES*` `alg` does not match
  the curve (and drops it from `enc` keys), so every reader of the keystore (cache, JWKS endpoint, rotation, decrypter)
  sees fixed keys; rotation persists them. `isSigningAlgorithmCompatible` checks the curve for EC keys. jose4j refuses
  to sign with an `ES*` algorithm of another curve ("expects a key using P-521 but was P-256").
- Use `OidcIssuerService.determineIssuer(Optional.empty())` (strips the trailing slash) for identifiers others compare
  to the entity id (OID4VP `openid_federation:` client id); the raw `cas.authn.oidc.core.issuer` may end with `/`.
- Request object claims (authorize and PAR, OAuth and OIDC; `DefaultOAuth20RequestParameterResolver.validateRequestObjectClaims`,
  run in `unpackJwtRequest` once the object verifies; the OIDC resolver skips the CIBA endpoint, which applies its own
  stricter CIBA Core 7.1.1 checks and error messages): `iss` = client, `aud` names CAS (OIDC: `OidcIssuerService` for the
  client; plain OAuth: server prefix or `/oauth2.0`), `exp` required and at most `MAX_REQUEST_OBJECT_LIFETIME` (60 min)
  after `nbf`, else `iat`, else now; `nbf`/`iat` not in the future; skew from `cas.authn.oidc.core.skew`. The reason goes
  to `REQUEST_OBJECT_ERROR` and becomes the `invalid_request_object` description. Pushed objects re-read at authorize
  (`resolveJwtRequestParameter(String, service, …)`) are not re-checked. A `jti` is one-time: consumed in
  `OAuth20AuthorizeEndpointController.buildAuthorizationForRequest` (TST `OAuthRequestObject:<client>:<sha256(jti)>`), not at
  validation, so login/consent re-entry still works; PAR answers a reused one with 400 JSON
  (`OidcPushedAuthorizeEndpointController.refuseReusedRequestObject`). Test fixtures: `withRequestObjectClaims` in
  `AbstractOAuth20Tests` (JSON) and `AbstractOidcTests` (`JWTClaimsSet`); puppeteer `oidc-authzcode-jwt-request-*` sign at
  runtime with `client-signing-key.json`.
