# OAuth and OpenID Connect: client registration and client ID metadata documents

Part of the `cas-oauth-oidc` skill; read its SKILL.md first.

## Client ID metadata documents

- `OidcClientIdMetadataDocumentResolver` (`DefaultOidcClientIdMetadataDocumentResolver`) runs at the top of
  `OidcHandlerInterceptorAdapter.preHandle` for every OIDC endpoint with a `client_id` parameter: an `https://` client id is
  fetched, checked and saved as an `OidcRegisteredService` (property `oidcClientIdMetadataDocument`, refresh instant in
  `oidcClientIdMetadataDocumentRefresh`, expiration = last fetch + retention with delete-when-expired, evaluation order
  `Integer.MAX_VALUE`) so every other client lookup works unchanged. Off by default
  (`cas.authn.oidc.registration.client-id-metadata-document.enabled`).
- It reuses the DCR translator and then undoes what does not fit: no client secret, exact `\Q...\E` redirect URIs instead
  of the translator's `|`-joined regex, empty post-logout URIs (the translator maps them to `logoutUrl`, which CAS calls
  for back-channel logout). Metadata CAS would fetch server-side (`jwks_uri`, `sector_identifier_uri`, back-channel
  endpoints) is refused, because only the document fetch is SSRF-checked.
- `DefaultOidcClientIdMetadataDocumentFetcher` resolves the host, requires every address to be public
  (`isPublicAddress`) and pins them with `HttpExecutionRequest.resolvedAddresses`, with redirects off, one attempt,
  `maximumResponseSize` 5 KB and the CAS `httpClient` for TLS. Tests inject a permissive address policy and host resolver
  and serve the document over plain HTTP from `MockWebServer(false, ...)`: with pinned addresses the request gets a
  dedicated client, and the self-signed `MockWebServer(true, ...)` certificate fails the handshake there. Never add a
  setting that relaxes the address check. Expiration dates on services are written as a `ZonedDateTime` truncated to
  seconds; a `LocalDateTime` with fractions makes `DateTimeUtils.zonedDateTimeOf` warn on every expiration check.
- Consent for these clients is never bypassed (`OidcConsentApprovalViewResolver`); `confirm.html` shows `clientIdHost`,
  `redirectHost` and a loopback warning (`screen.oidc.confirm.cimd.*`, every bundle).

## Client registration

- Redirect URIs to service ids: always `OidcClientRegistrationUtils.toServiceId` (delegates to
  `OidcRedirectUriUtils` in oidc-services: `(?-i)^(Pattern.quote|...)$`, full-regex match; `(?-i)` because
  `RegexUtils.createPattern` is case-insensitive by default) and back with `toRedirectUris` for registration responses
  (older `^(\Q..\E)$` ids still parse); never join raw URIs (`.` matched look-alike hosts, `?` broke URIs with a query,
  `,` never matched). Used by dynamic registration, client ID metadata documents, federation. Anything that reads a
  host from a service id must go through `toRedirectUris` (`UriComponentsBuilder` finds no host after `(?-i)`); the
  pairwise sector identifier does: first redirect URI host, else the client id for built ids, else null.
- Pairwise subjects for clients CAS registers: `cas.authn.oidc.core.pairwise-subject-salt`, read at generation time from
  the `Environment` by `PairwiseOidcRegisteredServiceUsernameAttributeProvider` for generators without a salt (never
  stored in service definitions). Federation refuses an RP that asks for `pairwise` without it; dynamic registration
  registers a salt-less provider when it has none, else `withSalt(random)`; an update keeps the provider and its
  generator (`assignSaltIfMissing` only salts a salt-less Shibboleth generator when CAS has no salt); read the salt with
  `getPairwiseSubjectSalt(Environment)` (federation too, through a `Supplier`); a salt-less generator is cloned
  (`SerializationUtils.clone`, keeps subclasses; falls back to a default generator with the same attribute when it
  cannot be serialized) and salted at runtime. Sectors must be verified: for CAS-built service ids only
  `OidcRedirectUriUtils.toSectorHost` (web URIs, `http(s)://` with a readable non-loopback host, Spring
  `UriComponentsBuilder`) and `toSectors` (that host, or "" for the client's own sector for any other or loopback URI;
  `https:/x` or hostless web URIs refused); never `new URI(uri).getHost()` (drops IDN/underscore hosts, throws on `{`)
  nor hosts of private-use schemes. Hand-defined service ids (`toRedirectUris(id) == [id]`) keep the lenient
  `UriComponentsBuilder.fromUriString(serviceId).getHost()` (`^https://host/...` gives `host`, `^https?://host/...` none,
  `^https://.*` gives `.*`); no host at all gives the client id as sector, never null. Legacy dynamic ids (`a|b` joined
  before 8.1) are hand-defined for this rule until a client configuration PATCH rebuilds them with `toServiceId`, which
  changes their sector and `sub`; hand-written `^(\Q…\E)$` ids count as CAS-built. The generator copy WARNs once per
  generator class. Sector URIs need a non-blank host equal to `toHost`. DCR fetches `sector_identifier_uri` with a `DefaultOidcClientIdMetadataDocumentFetcher` (public
  addresses, no redirects, one attempt, 64 KB, any content type, strict JSON); federation fetches it through the federation client inside the
  resolution (counted in the budget), refuses http/refused targets/4xx/bad lists, and throws
  `OidcFederationResolutionUnavailableException` for IO/5xx/budget so the RP is not negative-cached.
- A registration request (no given service) always builds a new client: never look up an existing client by redirect URI,
  which handed that client's id, secret and a registration access token to whoever registered a matching URI
  (fixed for 8.2 in `4c28dff2c167`, backported to 7.3.x/8.0.x in December 2026). The client configuration endpoint's
  token must be issued to the request's `client_id` (RFC 7592, section 1.2); in the pac4j-based maintenance lines a
  profile's `client_id` attribute is copied from the token and proves nothing.
- The DCR translator validates the request before touching the given service, and the client configuration endpoint
  translates a `SerializationUtils.clone` of the registered service (the services manager hands out its cached
  instance); any clone or translation failure is `400 invalid_client_metadata`. GET renews an expired secret on a clone
  too, falling back to the cached instance only when it cannot be cloned.
- Scopes of clients CAS registers (DCR and client ID metadata documents, both through the translator): the requested
  `scope` within `discovery.scopes`, all of them except the UMA scopes (`REQUESTED_ONLY_SCOPES`) when none is asked,
  never `client_registration_scope` or
  `client_configuration_scope` (the protected registration endpoint takes any token with the registration scope, so a
  registered client holding it could mint registration tokens through a login; `OAuth20Utils.withoutUnregisteredPrivilegedScopes`
  withholds these and the UMA scopes at authorize, CIBA, JWT bearer and pre-authorized code unless the service lists them), `offline_access` only with the
  `refresh_token` grant (`OidcServiceRegistryListener` turns `generateRefreshToken` on for `offline_access` at every
  load, so the two must agree). The listener (`reconcileRegisteredClient`) applies the same rules to such clients
  registered earlier: no registration scopes, `offline_access`/`generateRefreshToken` only with the refresh grant (a
  client without grant types is left alone), rotation for public clients. Evaluation order does not matter for them:
  OAuth/OIDC services are located only by `OAuth20ServicesManagerRegisteredServiceLocator`, which requires the request's
  `client_id`, so a registered client cannot shadow another application whatever its order.
- `OidcServiceRegistryListener.reconcile` keeps the assigned attribute release policy (scope-free) when the service's
  scopes are only `openid` and `device_sso` (`CLAIMLESS_SCOPES`); any claim-bearing scope turns it into the scope
  policies, and no matching policy means `DenyAllAttributeReleasePolicy`, which also withholds authentication attributes.
  Adding a scope to a scenario's service can therefore silently change what its tokens carry.
- Consent for clients that registered themselves (`OidcConsentApprovalViewResolver`): client ID metadata document clients
  always consent; dynamically registered ones (`OidcClientRegistrationUtils.isDynamicallyRegistered`) consent unless the
  client's own `bypassApprovalPrompt` is set, so the global OAuth bypass does not cover them. Both get the redirect host and
  loopback warning (`prepareRedirectHostModel`, which reads the pushed request's redirect URI, else the request object's,
  else the query's); the browser remembers an approval per client, user and scopes. Refused registrations
  (`IllegalArgumentException` from the translator) log a warning without a stack trace; anything else logs an error.
  The registration access token is built directly by the factory and needs no service scope.
- Secrets of clients CAS registers: `OidcClientRegistrationUtils.usesClientSecret` (blank method or `client_secret_*`);
  `none`, key and certificate methods get none and lose an existing one on update, and the response then has neither
  `client_secret` nor `client_secret_expires_at` (`0` for a secret without expiry, RFC 7591 3.2.1). The method must be
  in the effective discovery settings (`OidcConfigurationContext.getDiscoverySettings()`, which adds the attestation
  methods), not the raw properties. Public clients with refresh tokens rotate them (`renewRefreshToken`, RFC 9700).
- Address policy shared by core and federation: `DefaultOidcClientIdMetadataDocumentFetcher.isPublicAddress` (client
  documents) and `isAllowedWithPrivateNetworks(InetAddress|URL)` (federation, client `jwks` URLs: only
  link-local/any-local/multicast refused; IP literals always checked, federation delegates hostnames routed through an HTTP proxy to that proxy). IPv4-mapped
  `::ffff:0:0/96` is a 16-byte `AddressBlock` built from bytes: `InetAddress.getByName("::ffff:…")` returns an
  `Inet4Address`, so tests of mapped DNS answers need `Inet6Address.getByAddress(null, bytes, null)`. Client JWKS fetches resolve once, validate every address and pass the same set to
  `HttpExecutionRequest.resolvedAddresses`. Pinned requests require a direct route and retain the URL hostname for TLS.
- Service JWKS cache reads preserve the deadline set when the keys were loaded. Returning the full duration from
  `expireAfterRead` allows regular traffic to keep retired client keys trusted indefinitely.
