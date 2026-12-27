# Palantir admin dashboard: pages

Part of the `cas-palantir` skill; read its SKILL.md first.

## Lookup pages and user tools

- A lookup panel inside a page (passwordless account, interrupt inquiry in `palantir-interrupts.js`) uses the
  `passwordless-account-*` classes: search form, banner message, result card, detail/capability grids, chips, and a
  DataTable per list; reveal its inner tab with `showElements($("#<id>").parent())` only when its endpoint exists.
  The Users page links to it with `openInterruptInquiry(username)` (`data-user-navigate`, not `data-user-action`).
- Verifiable credentials (`PalantirCredentialStatus`, palantir-credential-status.js, authentication bundle; tab
  `#credentialstatus-tab`, link `#authentication/credentials`) read `oidcVcStatus/{principal}` and POST
  `oidcVcStatus/{statusListId}/{index}` with `{status}` (VALID, SUSPENDED, INVALID); credentials are keyed by
  `statusListId/index`, named from the issuer metadata's `credential_metadata.display` (read once, optional), and the
  client is named from `registeredServicesById` when it is loaded. Revoking, and reinstating a revoked credential, ask
  first; the maintainer chose to allow reinstating a revoked one. The Users page card links to it with
  `data-user-navigate="credentials"`; the `oidc-verifiable-credentials` scenario drives it.
- To send the user from one page to a lookup on another (an impersonation card's *Fetch Attributes* opening attribute
  resolution, `resolveSurrogateAccountAttributes` in `palantir-authn.js`): click the rail item, `await
  initializeDashboardTab(Tabs.X)`, select the inner jQuery UI tab, set the field and float its MDC label (the
  `--label-floating`, `--float-above` and `--notched` classes), then click the page's own lookup button.
- A page that shows one username's records (Throttles, Consent, Audit Events) uses the same form: the
  `passwordless-account-search throttles-username-search` form with a Username field, a filter button and a hidden
  *Show All* button, and a `throttles-username-hint` line that says what is shown and, when filtered, how many records
  the username has. Ask the endpoint for that username rather than filtering in the page, ignore a response that
  belongs to an earlier filter, and keep the filter across polling.
- Access Check (`PalantirAccessCheck`, palantir-authz.js; access tab): the `serviceAccess` endpoint answers
  `{allowed, reason, steps, service, registeredService, authentication}` for 200, 401 and 403 alike; steps are
  private `AccessStep` records of the endpoint (`id`, `title`, `outcome` PASSED/FAILED/SKIPPED/INFO, `detail`, `rules`, inner
  `steps`) built by its private `AccessExplainer`. The application field sends `client_id` (OAuth/OIDC),
  `entityId` (SAML2) or `service` from one field (`#accessApplication`); `PalantirAccessCheck.resolve` mirrors how
  CAS finds the application: OAuth/OIDC only by client id (case-insensitive), SAML2 only by entity id, and a plain
  service URL only among CAS applications, each in evaluation order, so a catch-all of one protocol never captures
  another's requests and `update()` shows it under
  the field. Suggestions are hidden once the value resolves. `PalantirAccessCheck.openFor(id)` backs the applications'
  *Check Access* menu item. The endpoint runs the enforcer once and then explains; strategies that call out or run
  scripts are never invoked again to explain. Every check returns only a summary of the application (no definition; the UI reads the definition from
  `registeredServices`), a failure to check answers 500 and is not a decision;
  `client_id` or `entityId` alone is enough to name an application. The sorted application list is cached per
  `PalantirRegisteredServices.version`; bump it after changing `registeredServicesById`. Recent checks live in
  `localStorage["PalantirAccessChecks"]`, never with passwords.
- Application Matching (`PalantirApplicationMatcher`, palantir-access-matching.js; access bundle, tab
  `#applicationmatching-tab`, link `#access/matching`, needs `registeredServices`) asks
  `registeredServices/matches?service=` and never matches in the browser: the endpoint answers `{service, selected,
  matches}`, the matches being the active, non-internal applications whose `matches(service)` is true, in evaluation
  order, each `SELECTED` (what `findServiceBy` picks), `SHADOWED` (after it) or `PASSED_OVER` (before it, or every
  match when CAS picks none of them: nothing, or an application outside the matches such as an OAuth client found by
  client id or an internal one), the row's note saying which. A selected application outside the matches is
  shown first, without a place; `internal: true` marks one of CAS's own applications, which has no link. The address
  goes as `service`, plus `entityId` when sent as a SAML2 entity id (the factory copies request parameters and the
  address's own query parameters, such as `client_id`, into the service attributes the locators read). Answers are
  parsed with `palantirParseJson`. A URL the service factory refuses (user info, no host) answers 400. Each other row
  opens the application through `openTopApplication`.
- Each card is a source in `PalantirUserLookup.sources()`; a source with `counted: false` (the attribute release
  preview) shows no count and is left out of the summary. Token ids are bearer tokens: the tokens card keeps them in
  `PalantirUserLookup.tokens` and puts only an index and a masked id in the page.
- `oauthTokens` takes an optional `username`; never list every token in the browser to filter them there. The tokens
  card is `lazy`: it is read when opened, since the endpoint scans the ticket registry.
- `PalantirAttributeRelease` previews `releaseAttributes` (a POST, so it needs the endpoint writable) on the Users page
  and from an application's menu.

### Home
- The QR Code Devices card reads `qrDevices/{username}` (an array of device ids), authorizes with
  `POST qrDevices/{username}/{deviceId}` and removes with `DELETE qrDevices/{deviceId}`; it is `shownEmpty`, so its
  card stays when the user has no device (a source flag `loadSource` honors). Every card action names its endpoint in
  `ACTION_ENDPOINTS`.
- The Throttles page summary (`PalantirThrottlingSummary`, palantir-throttles.js) reads `health/authenticationThrottling`
  (503 with the same body while down; details only when the health endpoint shows them) and the `cas.authn.throttle.*`
  meters with one request per tag value; a meter never recorded answers 404 and counts as zero. Records come from the
  health details, else from the `records` gauge by `state`. The meter names are kept five minutes; while a throttling
  meter is missing from them they are read again once the store's record count changed (failures add records) or a
  minute passed, so a meter counted for the first time shows without a names read on every poll. The page's poll
  returns `palantirAllRead([summary, list])`, and `read()` answers false when the health or a meter failed.
- `GET throttles` lists at most `limit` records (1000 by default, 0 for the count alone, negative is 400) and always
  sends `X-Total-Count`; the Throttles hint says "Showing N of M" (or "N of M ... are shown" when filtered) from it.
- A throttle record of a client address alone (`admin;`, `mcp;` keys) has no `username`: the Throttles table shows its
  `attemptedUsername` in the user column as escaped text (`tried: <name>`), never as a link to the user's page, since
  unlocking that user does not lift the record.
- Users page sources all load together; a source that would need a scan of every ticket gets a by-user lookup on the
  server (as `oauthTokens?username=` uses `TicketRegistry.query` by type and principal), never an on-request button.

## MFA pages

- MFA › providers (`PalantirMfaProviders`, `palantir-mfa.js`) reads each provider's settings from the `env` endpoint
  (first property source wins, so each setting shows once), defaults and descriptions from a configuration metadata
  search, registrations from the repository summaries and Duo reachability from `duoPing?providerId=`; secrets are
  masked by name and never matched by the filter. Duo settings are a list: the entry is the one whose `id` or `name`
  is the provider's, else `[0]`.
- MFA provider settings are the standard DataTable (`#mfaProviderSettingsTable`, hidden group column with group rows
  like the configuration table), rebuilt by `renderDetail`, which destroys the previous instance first.
- MFA providers resolve their type (`PalantirMfaProviders.typeOf`) from the `cas.authn.mfa.*.id` settings, then the
  fixed friendly name, then the default id; never derive a settings prefix or repository from the provider id alone.
  Repository summaries go through `PalantirCredentialRepositories.summary(repository, fresh)`, shared by the provider
  overview and the repository cards. Archive imports go through `BaseCasRestActuatorEndpoint.importArchive` and answer
  `{imported, skipped}`, with 422 when nothing was stored and 413 when the archive is too large.
- An actuator endpoint whose operations all take selectors is listed only by its templated links, keyed
  `<id>-<selector>` (`oidcVcStatus-principal`, `duoAccountStatus-username`), never by its plain id. Its
  `CasActuatorEndpoints` helper must find the link by that prefix and strip the trailing templates, or every check on it
  (the page's tab, `PalantirAvailability`, the Users page) quietly reports the endpoint missing.
- Duo account tools (MFA › Providers, Duo only): `duoAccountStatus` (selector-only, so its link may be listed as
  `duoAccountStatus-username`; `CasActuatorEndpoints.duoAccountStatus()` strips the template) and `duoAdmin` (GET user,
  POST `bypassCodes`, PUT user with status, firstName, lastName, email; writes carry `data-palantir-write="duoAdmin"`).
  State lives in `PalantirMfaProviders.duoAccounts` per provider so `renderDetail` can redraw; the username field keeps
  focus across redraws. Never create bypass codes or edit accounts in scenarios: the Duo test account is shared.
- Repository-wide tools (MFA › Multifactor Credential Repositories) are cards over the repository endpoints: counts come from a
  `?summary=true` request that answers `{records, users}` rather than from loading the records, so secrets such as
  Google Authenticator keys never reach the page; *Delete All* asks with plain Delete all/Cancel buttons (no typed name, Misagh); import
  sends a zip as `application/zip` and a single record as JSON.

## Home, metrics and settings

- Home (tab 17, `PalantirHome`, palantir-home.js; `PalantirOverview` + `PalantirOverviewController` in the palantir
  module, `GET /palantir/dashboard/overview`): one summary, sections computed in parallel on virtual threads with a
  3 s budget, cached per section (stale value or `pending` when slow), only for exposed endpoints and for
  administrators beyond server/health/resources. Health runs each `HealthIndicator` bean with its own 2.5 s limit
  (`SLOW`), timed on its own thread; a check still running is reused, never restarted. HTTP and runtime numbers
  come from the `MeterRegistry`; recent application changes from the shared Javers history when installed
  (`PalantirApplicationChanges`, adapted in `CasPalantirServiceHistoryConfiguration`, `@ConditionalOnClass`, javers is
  `compileOnly`), otherwise from saved/deleted events kept per node in an `AtomicReference` list (no `synchronized`:
  Misagh's preference; no audit trail reads); internal services are skipped. Misagh removed attention, activity and login widgets.
  The MDC tab bar is positional, so Home's tab button is the 18th. A new visit lands on Home; a reload keeps
  `sessionStorage["PalantirSelectedTab"]`. Widgets can be reordered only (no hide/add/reset, Misagh's call).
  Widget buttons use `data-home-for`, never `data-home-widget` (that marks
  the widget); jQuery UI hijacks `draggable` in element props, so set it with `attr`.
- Home draws from `/palantir/dashboard/overview`, asking only for the sections its visible cards read. The Refresh
  button and each card's refresh action pass `fresh=true`, which skips the server's cached sections. A refresh keeps the
  cards that are already on the page and replaces only their bodies, and updates the health chart in place. The grid is
  rebuilt only when the cards shown change.
- The overview's health section lists health indicators and composite health contributors, one entry per bean, with the
  worst status of a composite's checks in the health endpoint's configured status order (CAS puts `WARN` first).
- The page and its cards read sections independently; `PalantirHome.apply` numbers each request and keeps a section only
  from an answer newer than the one it last came from, so a slow page refresh never overwrites a card refreshed since.
- System metrics (`PalantirMetrics`, palantir-metrics.js): the metrics endpoint answers current values only; trends
  are sampled by the page at the refresh interval (rates per minute from successive COUNTs), breakdowns ask
  `metrics/{name}?tag=k:v` once per tag value (first 15). Pins live in `localStorage["PalantirPinnedMetrics"]`. Class
  names: the toolbar is `__toolbar`; `__bar` is a breakdown row.
- Zen mode (`PalantirZenMode`, palantir-settings.js; `html[data-palantir-zen]`, set before paint from
  `localStorage["PalantirZenMode"]`): the navigation is moved off screen, never `display: none`, because the page
  shortcuts and the search find destinations with `nav.sidebar-navigation ul li[...]:visible`.

## Features and endpoint access

- A feature with modules is managed in one dialog (`CasFeatureToggles.manage`): a switch for the feature itself and one
  per module, each starting at what it will do after a restart. CAS reads a module's flag on its own
  (`CasFeatureEnabledCondition`), so turning the feature itself off writes its own flag and every module's. Only the
  flags that change are written. A module card and a feature without modules keep Turn On and Turn Off (`change`).

### Users page
- Palantir's feature catalog (`palantir-cas-features.js`) groups `CasFeatureModule.<Feature>[.<module>]` names into one
  card per feature; `CAS_FEATURE_TITLES` holds titles the casing can't split. `CAS_FEATURES` stays the flat name list
  other scripts read.
- Endpoint access levels reach Palantir as `actuatorEndpointAccess` (endpoint id to `READ_ONLY`/`UNRESTRICTED`, resolved
  with the `EndpointAccessResolver` the REST mappings use). A control that sends anything but a GET carries
  `data-palantir-write="<endpoint id>"` (disabled by `applyPalantirEndpointAccess`, also when drawn later), a context
  menu item carries `write: "<endpoint id>"`, and a `$.ajaxPrefilter` refuses what slips through (status text
  `palantir-read-only`, which `displayBanner` ignores). Mark every new write control. A POST that changes nothing is
  marked `@RestActuatorReadOperation` on the server, listed in `CasActuatorEndpoints.READ_OPERATIONS` (endpoint and path,
  which the prefilter lets through) and its control carries no `data-palantir-write`: today `casConfig/encrypt`,
  `heapDumpAnalysis` and `groovyCache/resources/validate`. Writes on purpose: `serviceAccess` (checks passwords, audits),
  `casConfig` decrypt and retrieve (reveal secrets), `registeredServices/validate` (deserializes a caller's definition),
  `releaseAttributes` (a Boot `@WriteOperation`), `scim/connection` (has CAS call the server it is given) and the
  protocol testers (they issue tickets). Compare endpoint ids case-insensitively:
  Boot keys the links of CAS REST endpoints in lowercase (`ticketregistry`) while the access map uses the id
  (`ticketRegistry`); a case-sensitive match lets writes through.
- The SCIM Account card (`scim` endpoint: `/targets`, `/users/{username}?service=`, `/connection`) keeps the picked
  SCIM server in `PalantirUserLookup.scimService`; the wizard's SCIM Provisioning section (`PalantirWizardScim`) owns
  the `scim*` service properties: `take()` strips them from the definition before the Properties section is filled,
  and each field's `beforeGenerate` writes them back. A section that owns other properties follows the same pattern.
- Feature catalog switches (`CasFeatureToggles` in `palantir-cas-features.js`): a feature with modules is switched
  through its modules' flags only, never `CasFeatureModule.<feature>.enabled`, which also governs the feature itself;
  store `CasFeatureModule.<feature>[.<module>].enabled`
  in a chosen dynamic source via `casConfig/update`; feature conditions are read at startup, so the catalog shows
  pending states from the env endpoint and asks for a restart instead of offering a refresh.

## Protocols

- The OpenID Connect discovery panel (`PalantirOidcDiscovery`, palantir-protocols.js) names the document's keys it
  shows in its ENDPOINTS, FLOWS, SECURITY and FEATURES lists; a key worth showing goes in one of them, and the rest
  stays behind View JSON. Lists are label-and-values rows across full-width cards, not label columns in narrow cards. Copy buttons write to the clipboard themselves and never log an
  error, since puppeteer counts console errors.
- The Entity Configuration inner tab (`PalantirFederationEntity`) reads `${prefix}/oidc/.well-known/openid-federation`
  as text and decodes the JWT in the browser (no signature check: CAS signed it); the signing `kid` is matched to the
  `states` of `oidcFederationJwks`, and rotating, retiring or revoking keys reads it again (revoking the current key makes
  the future key sign it; `palantir-system` asserts the new kid without a reload). Entity types other than
  `federation_entity` show their addresses only; the rest is behind View JSON.
- The Federation Keys inner tab (`PalantirFederationKeys`) reads `oidcFederationJwks`, whose `states` map gives each
  published key's lifecycle state; Nimbus `toJWKSet()` drops the custom `state`, so the endpoint answers it apart.
- Simple MFA *Issue Token* (palantir-mfa.js) sends the `Credential` header as UTF-8 base64 of `user:password`; the
  endpoint splits on the first colon only, so the username may not hold a colon but the password may.

## CAS login

- Palantir's CAS login entry point: see the `cas-web-security` skill.
- Applications: the table and cards, the service wizard, the JSON editor, drafts and SAML2 tools are in the
  `cas-palantir-applications` skill.
- MCP Server page under Platform (`Tabs.MCP_SERVER`, `mcptab.html`; `palantir-mcp.js` + `palantir-mcp-access.js` in the lazily loaded `mcp` bundle): catalog from the `mcpServer` endpoint
  (MCP module, `CasMcpServerEndpoint`: `McpSyncServer` lists plus changesCas/role/timeLimit); calls go to the MCP endpoint
  with `fetch` (`credentials: "omit"`, Basic or Bearer kept in memory only), declare `elicitation.form`, read SSE answers
  and answer `elicitation/create` with a dialog. Scenario: `palantir-mcp-server`.
  The panel has inner tabs (`#mcp-server-tabs`): Workbench, Access and Sessions (`palantir-mcp-access.js`, same bundle,
  `PalantirMcpAccess.show()` beside `PalantirMcp.show()`). Access reads `auditLog` with `MCP_*` action patterns and its
  `/summary` for the chart; Access also charts the slowest tools from `mcpSessions/calls` (this node's timers); Sessions reads `mcpSessions` (all
  nodes sharing the ticket registry) and ends a session from the row menu. Each tab
  is hidden when its endpoint is missing. A tenant picker (`#mcpTenantPicker`, shown when the `multitenancy` endpoint
  lists tenants) sets `PalantirMcp.tenant`: MCP calls and the `mcpSessions` requests carry `X-Tenant-Id`
  (`PalantirMcp.tenantHeaders()`), a change ends the session and reconnects with the same credentials, and Access filters
  audit records by `clientInfo.tenant`.
  Sign In With CAS: offered when the catalog carries `signIn` (MCP + OIDC + Palantir). The popup is opened inside
  `preConfirm` (user gesture) as about:blank, then sent to the discovered authorization endpoint with PKCE S256, state,
  nonce and `resource`; `/palantir/mcp-callback` (`casPalantirMcpCallbackView` + `palantir-mcp-callback.js`) posts the
  query string to `window.opener` on the same origin; the page exchanges the code (`credentials: "omit"`) and shows the
  id_token `sub`. A 401 with a CAS token drops the connection with a "sign in again" message. Scenario: `palantir-mcp-signin`.
  Elements toggled with the `hidden` attribute inside a flex container need `[hidden] { display: none; }` in the CSS.
  Swal dialogs built from `html` with their own inputs do not submit on Enter; bind keydown on the inputs to `Swal.clickConfirm()`.
  Count filter chips reuse the shared `.palantir-type-filter` component (buttons with `aria-pressed`, `__dot`, `__count`),
  as Applications does; add only a dot colour per kind (the MCP catalog uses `is-mcp-<kind>`).
  Audit actions are always drawn with `palantirAuditAction(action)` (palantir-utils.js; outcome from
  `PALANTIR_AUDIT_OUTCOMES`: failure, warning, success, else unknown); never show an action as plain code.
  Secrets that must survive a reload (only the CAS-issued MCP access token) go through `PalantirSessionSecrets`
  (sessionStorage, `palantir.secret.*`, bound to `data-palantir-user` of `#palantirPageTitle`, with expiry); logout calls
  `forgetAll()`. Never keep Basic credentials there.
  Deferred Issuance (`palantir-credential-deferred.js`, authentication bundle, `#credentialdeferred-tab`, link
  `#authentication/credentials/deferred-issuance`; an inner tab of Verifiable Credentials, `#credentials-tabs`, beside Issued Credentials): DataTable of `oidcVcDeferred`, Approve/Deny/Copy in the row menu, status shown
  with the `audit-action-*` pill classes; scenario step in `oidc-verifiable-credentials`.
  Libraries used by a few pages are bundles too: `highlight` (highlight.js; configuration, protocols, system, logging),
  `tomselect` (fields, configuration) and `palette` (the command palette, fetched by `openPalantirCommandPalette` in
  palantir-hotkeys.js). The application edit guard is in the applications bundle and drops expired drafts from
  `PalantirScripts.LOADED.applications`; the feature catalog UI is palantir-cas-feature-catalog.js in the system bundle,
  while core keeps only `CAS_FEATURES`/`fetchCasFeatures`. Templates carry no inline scripts that need a library:
  `palantir-login`'s `verifyScriptsOnFirstUse` counts the page's own deferred scripts (9).
  A page bundle that draws a chart must list `charts` in `PalantirScripts.NEEDS`; it works by accident when another page
  loaded Chart.js first, and fails when the page is the first one opened (reload, link). Page initializers run one after
  another, so an initializer must not await slow network work that later ones do not depend on.
  Make every data table with `palantirDataTable(table, options)` (palantir-utils.js): it sets `pageLength: 10` and
  `autoWidth: false` and decorates rows and cells after each draw, then runs the table's own `drawCallback` with the
  same `this`. Pass only what differs; never call `.DataTable({...})` directly (`.DataTable()` to get the API is fine).
  Lookup forms (Username + button) are composed from `fragments/palantir/lookup.html`: `field(id, label)` with optional
  icon/type/required/describedBy, and `button(id, label, icon)` with optional type/outlined/hidden/write/title; the form
  element keeps its own id and classes. Inside `th:` expressions never write `__` (it is Thymeleaf's preprocessing
  marker): put BEM classes in the plain `class` and the variable part in `th:classappend`.
  Material caps `.mdc-dialog__surface` at 560px; a wide `mdc-dialog` needs `html.palantir-page .mdc-dialog.<name>` selectors
  for both the container and the surface.
