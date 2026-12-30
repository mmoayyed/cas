---
name: cas-actuators
description: "Review and change CAS actuator endpoints: the security filter chain, access levels and IP access, REST actuator endpoints, exposure vs access, unmasked responses, request-path regexes, auditing, configuration encryption ({cas-cipher}, casConfig encrypt/decrypt) and the actuator scenarios. Use when touching actuator endpoints, management security or encrypted configuration."
---

# Actuator endpoints

## Actuator endpoints review discipline

- There are ~63 endpoints. Inventory them with
  `grep -rl --include=*.java -E "@(RestControllerEndpoint|ControllerEndpoint|Endpoint|WebEndpoint)\(id"`;
  `support/cas-server-support-reports-core` owns about a third, the rest are scattered across
  feature modules. Review them as one attack surface, not one module at a time.
- The whole security boundary is a single `SecurityFilterChain` built by
  `CasWebSecurityConfigurerAdapter.configureHttpSecurity`. Rules are added in order --
  ignored patterns (permitAll) -> each `CasWebSecurityConfigurer.configure` -> per-endpoint
  `cas.monitor.endpoints.endpoint.*` -> `configureEndpointAccessToDenyUndefined` -> static
  resources -> form login -- and Spring Security takes the first match, so anything a
  `getIgnoredEndpoints` contributes wins over every endpoint rule that follows.
- `prepareProtocolEndpoint` emits `/<ep>**` as well as `/<ep>/**`. The first form is a
  within-segment wildcard, so an ignored endpoint also permits sibling paths sharing its
  prefix. Check that before adding an entry.
- That chain disables security headers and logout globally, and CSRF everywhere except the paths that configurers
  declare through `getCsrfProtectedEndpoints()` (CIBA verification, WebAuthn). It is the same chain that serves the
  actuator. Any browser-reachable session credential (`cas.monitor.endpoints.form-login-enabled`) therefore leaves
  mutating actuator operations unprotected against cross-site requests.
- `ActuatorEndpointProperties.access` defaults to `DENY` and the `endpoint` map always
  carries a synthetic `defaults` key. The adapter iterates the map and calls
  `EndpointRequest.to("defaults")`, which resolves to no path and silently registers nothing;
  the real default comes from `configureEndpointAccessToDenyUndefined`. Do not read the loop
  as the place defaults are enforced.
- `configureEndpointAccessToDenyUndefined` gives every endpoint without a rule of its own the
  `defaults` rule, which denies access unless it is configured. `management.endpoint.<rootPath>.access`
  only decides whether an endpoint is turned on: `NONE` denies, and any other value never opens the endpoint
  to anyone (up to 8.1 it did, and there the `defaults` rule only wins once it is configured). Tests and
  scenarios that turn on an endpoint need a rule for it, or `defaults`; `AbstractCasEndpointTests` sets
  `defaults` to `ANONYMOUS` for its subclasses.
- `IP_ADDRESS` access is evaluated by `IpAddressAuthorizationManager`, which reads
  `cas.audit.engine.alternate-client-addr-header-name` straight off the request when it is defined,
  and the remote address otherwise. Since 8.2 no header is defined by default, because any client can
  send one (spoofing `X-Forwarded-For: 127.0.0.1` passed loopback-only endpoints). A deployment that
  names the header must have a proxy that overwrites it, or let Tomcat's remote IP valve resolve the
  address from trusted proxies instead. Never give this setting a default again; spoofing through a
  header the deployer chose to trust is not a CAS finding. `RegexUtils.matchesIpAddress` takes an IP
  address or CIDR range, and otherwise a regular expression that must match the entire address (never
  `find()`, which let `127.+` match `10.127.0.1`); a comma-separated list never matches.
- `BaseCasRestActuatorEndpoint` endpoints are NOT Spring Boot operations. They are discovered by
  CAS's own `RestActuatorEndpointDiscoverer`, mapped by `RestActuatorEndpointHandlerMapping`, and
  their handlers are Spring MVC mappings rather than `@ReadOperation`/`@WriteOperation` methods.
  Boot applies an access level by filtering operations, and these endpoints declare none, so
  `management.endpoint.<id>.access=READ_ONLY` does not stop their `@PostMapping`, `@PutMapping`,
  `@PatchMapping` or `@DeleteMapping` handlers the way it stops a Boot write operation. That is
  the gap `RestActuatorEndpointHandlerMapping.isMappingPermittedByAccessLevel` closes: it resolves
  the endpoint's access through the `EndpointAccessResolver` bean and applies the same rules Boot
  applies to operations, registering nothing under `NONE` and only `GET`/`HEAD`/`OPTIONS` mappings
  under `READ_ONLY`. `configureEndpointAccessToDenyUndefined` maps `NONE` to `denyAll`, so
  a `NONE` endpoint is usually refused by security before the missing mapping matters.
  `ActuatorEndpointAccessControlTests` covers all of it, with `releaseAttributes` beside
  `registeredServices` as the Boot operation endpoint that has always behaved this way.
- A REST actuator mapping that is a POST but changes nothing (validate, check, compute) carries
  `@RestActuatorReadOperation`, so `isMappingPermittedByAccessLevel` keeps it under `READ_ONLY`; tell Palantir too
  (`CasActuatorEndpoints.READ_OPERATIONS`). Never mark anything that stores, deletes or issues tickets, checks a
  password (a password oracle that can lock directory accounts), reveals secrets (decrypt, raw property values) or
  deserializes a definition from the request.
- A REST actuator endpoint that streams its response runs each request on a virtual thread of its own, never on a shared
  single thread, and never shuts that executor down with the bean: the handler mapping keeps calling the instance created
  at startup after a configuration refresh, which would then refuse every request. Read inside the repository's transaction
  and send after it, so a slow client holds no database connection. `MockMvcBuilders.standaloneSetup` does not map these
  endpoints: use the application's `mockMvc`.
- Keep REST actuator handler beans in a private identity map; do not convert it with `Map.copyOf`.
  HotswapAgent's Spring proxies delegate `equals` to their target, so `proxy.equals(proxy)` can be false;
  `Map.copyOf` then returns null even for a key obtained from its own key set, aborting handler registration.
  `RestActuatorEndpointDiscovererTests` uses a delegating CGLIB endpoint proxy and verifies GET access and POST refusal.
- Before changing what an access level does to these endpoints, measure the blast radius rather
  than reasoning from the annotation: every REST actuator endpoint declares
  `defaultAccess = Access.NONE` and the web application ships `management.endpoints.access.default=NONE`,
  which suggests widespread breakage, but in fact all 44 test classes and all 69 puppeteer scenarios
  that call one already declare `management.endpoint.<id>.access` or `management.endpoints.access.default`
  explicitly. Walk the test tree and `ci/tests/puppeteer/scenarios/*/script.json` and count.
- Do not confuse that with exposure. A REST actuator endpoint left out of
  `management.endpoints.web.exposure.include` answers `403`, not `200`: no rule is registered for
  it in `configureEndpointAccessToDenyUndefined`, and Spring Security denies a request no matcher
  claims. Verify the status a given combination of exposure and access actually produces before
  describing any of it as reachable.
- When `management.server.port` differs, `CasCoreWebManagementContextConfiguration` registers the
  handler mappings in the child management context but no `SecurityFilterChain`. Verify what
  actually secures that port before assuming the main chain applies.
- Several endpoints are authentication primitives, not diagnostics: `casValidate`,
  `samlValidate` and `samlPostProfileResponse` mint CAS assertions and signed SAML responses
  for an arbitrary username, and the `password` parameter is optional -- with no password they
  fall through to `PrincipalResolver` and succeed. Anything that widens actuator access widens
  impersonation. `tokenAuth` only validates a JWT and answers the principal with the service's
  id, name and service id; it no longer issues tokens, and must never return service properties.
- These endpoints return configuration values and service definitions unmasked, unlike Boot's own
  `/env` and `/configprops`. `casConfig` `/retrieve` returns raw property values and
  `registeredServices` serializes `OAuthRegisteredService.clientSecrets` (the `value` field carries
  no `@JsonIgnore`). Masking was proposed and rejected, so do not re-propose it without agreeing
  the approach with the maintainer first. `casConfig` `/encrypt` and `/decrypt` are a deliberate
  operator tool that Palantir exposes in its UI, not an oracle to close.
- Before proposing masking on any actuator response, work out how the admin UI consumes it: grep
  `support/cas-server-support-palantir/src/main/resources/static/js/palantir-*.js`. Palantir's
  service editor does a full `GET /registeredServices/{id}` -> edit -> `PUT` round-trip
  (`palantir-services.js`), so masking any path it reads would write the mask back into the
  registry, and `/export` has the same requirement; redacting there needs the save path to preserve
  existing secrets first. `casConfig` `/retrieve` does not have that problem, because
  `palantir-pac4j.js` reads only `name` and `propertySource` from it.
- User-supplied strings are compiled into regular expressions on the request path:
  `configurationMetadata/{term}` (then matched over every known property in a `parallelStream`)
  and `casConfig` `/retrieve`. Treat these as ReDoS/CPU-exhaustion boundaries. Failed administrative
  logins (actuator HTTP Basic answered with 401, the admin login form) are throttled per client address by
  `CasAdministrativeLoginThrottleFilter` (`admin;<address>` records in the throttle store, 429 with `Retry-After`),
  which reserves each login before the chain and settles it after (`ClientAddressThrottle.reserve`/`recordFailure`/
  `giveBack`), so parallel guesses cannot all be checked: at the threshold until a login of the address authenticated
  on that node (`giveBack(request, true)`, read from the security context), then at threshold times the address
  concurrency factor while none failed since and the open window counts no failure; the endpoints themselves are not
  rate limited. A successful administrative login does not clear those failures, so a
  scenario that fails admin logins clears the throttles at its start (`actuator-form-login`).
- No actuator endpoint carries `@Audit`. Session destruction, service deletion, key rotation,
  configuration mutation and token minting all happen without an Inspektr record. Check for this
  before claiming an administrative action is traceable.
- Puppeteer coverage: `actuator-endpoint-cors`, `actuator-endpoint-login-jdbc`,
  `actuator-endpoint-management`, `actuator-endpoint-metrics`, `actuator-endpoint-reports`,
  `actuator-endpoint-roles`, `actuator-form-login`, `actuator-form-login-ldap`,
  `actuator-form-login-ldap-roles`, `actuator-form-login-ldap-userauthz`,
  `configuration-refresh-endpoint`, `sso-sessions-endpoint`, `tomcat-forwarded-headers`
  (the only `IP_ADDRESS` scenario). Every one of them asserts that an *authorized* caller gets
  200; none asserts 401/403 for an unauthenticated one, and 158 scenarios run with
  `management.endpoints.web.exposure.include=*`. A change to endpoint security therefore needs a
  new negative scenario rather than a rerun.
- `gcpLogs` preserves missing log timestamps as null. Its `LogEvent.timestamp` must remain `@Nullable` to match
  `DateTimeUtils.zonedDateTimeOf(Instant)`; do not substitute the current time for a missing event timestamp.
- `ThrottledSubmissionHandlerEndpoint` obtains entries from a raw `ThrottledSubmissionsStore`; declare the local
  `Stream<ThrottledSubmission>` explicitly so username-filter predicates receive submissions instead of `Object`.
- `GET throttles` never returns the whole store: at most `limit` records (default `DEFAULT_LIMIT`, 1000), with the
  number that match in the `X-Total-Count` header (`TOTAL_COUNT_HEADER`); the body stays a plain JSON array, which
  scenarios and Palantir read as is. A listing endpoint that a page polls gets the same treatment.

- CAS runs with `spring.aop.proxy-target-class=false`, so beans that carry `@Audit` or `@Transactional` reach an
  endpoint as JDK proxies. To match a bean by its class (such as a SAML2 metadata manager looked up by class name), use
  `AopProxyUtils.ultimateTargetClass`, not `ClassUtils.getUserClass`, which only unwraps class-based proxies.

## Configuration encryption

- `{cas-cipher}` values are decrypted while configuration files load (`BaseConfigurationPropertiesLoader`); dynamic
  (`MutablePropertySource`) sources, also when wrapped in `BootstrapPropertySource`, are decrypted by
  `CasConfigurationDecryptionInitializer` into the `casConfigurationDecryptedProperties` source, ahead of all others, at
  startup (a bootstrap `ApplicationContextInitializer` ordered after Spring Cloud's property source bootstrap) and on every
  `EnvironmentChangeEvent` before `ConfigurationPropertiesRebinder` rebinds. Decrypt nothing at bind time: a `BindHandler`
  sees values after conversion, so a boolean would fail before it could be decrypted.
- `casConfig` `/encrypt` and `/decrypt` answer 400 when the cipher fails; Palantir only offers encryption when the dashboard
  model's `configurationEncryptionAvailable` is true.
- Imports: an archive goes through `BaseCasRestActuatorEndpoint.importArchive` (1 MiB a record, 64 MiB in all, 413 above);
  a single JSON record goes through `readImportedRecord` (same 1 MiB, `importedRecordTooLarge()` answers 413). Never read
  a request body with `IOUtils.toString`/`readAllBytes` in an endpoint: the body is unbounded.
