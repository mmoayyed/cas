---
name: cas-palantir-applications
description: "Palantir's applications pages: the applications table, cards and detail page, the registered-service wizard, the JSON editor, drafts, edit guards, history, import and SAML2 metadata tools. Use when touching palantir-services*.js or the registeredServices endpoints, or when a registered service model change must become configurable in Palantir."
---

# Palantir applications and service wizard

Palantir's shell, helpers, widgets and escaping rules are in the `cas-palantir` skill; read them first.

## Applications table and cards

- Every link to an application lands on its detail page (`PalantirApplicationDetail`, palantir-services-detail.js)
  through `navigateToApplication(id)`, or `openTopApplication(id)` when the application may have been deleted; never
  open the wizard from a link. `PalantirLinks.CLEARED` and `PalantirLinks.LEFT` put the detail away when the page's own
  link is followed or another page is shown, so the rail and Back always show what the address names.
  Single sign-on on the page comes from `PalantirApplicationDetail.singleSignOn(service)`, which combines the access
  strategy (`PalantirApplicationAccess.singleSignOn`) with the participation policy
  (`PalantirApplicationAccess.participation`: always, never, conditional with its condition, or script; a chain counts
  its strictest policy). *Check Access for a User* calls `PalantirAccessCheck.openFor(id, username)`. The *JWT Service
  Tickets* card (`readJwtSigningKey`) shows only when `jwtAsServiceTicket` is true, reads the key from
  `jwtTicketSigningPublicKey` by `id` (not by a service URL, which a pattern cannot give), and is read again by
  `refresh()`; an empty answer means CAS publishes no public key (the signing key is not RSA, or CAS does not sign).
  Tickets the application does not sign and disabled applications are not read; `jwtRead` drops a superseded read.
  The endpoint refuses, with 403 and the body `REFUSED_APPLICATION` ("CAS refuses this application"), every application
  CAS would give no tickets (`ensureServiceAccessIsAllowed`: unknown, disabled, expired, outside a time-based access
  window); the card says CAS refuses the application only for that body, since Spring Security also answers 403 when
  the operator may not use the endpoint, and otherwise says the key could not be read.
  Only `#applicationDetailActivity[hidden]` narrows the page's grid to two columns, so other cards may hide freely.
  While the page
  shows, the Applications page's own content is hidden by `.is-showing-detail`, which the command palette's `isHidden`
  does not count as hidden. Going back to the list closes it with `close(true)`, which focuses the application's card or
  row (`focusListed`); leaving for another page uses `close()`. Code that changes the row selection by hand keeps
  `PalantirApplications.cardsSelection` in step (as `clearApplicationRowSelection` does), or the tbody observer redraws every card
  and drops the focus. The page's access card is built from sections (`renderAccess`), never prose lines; attribute
  pairs use the subgrid list `palantir-application-detail__pairs`. Required and rejected attributes come from
  `attributeRules(strategy)`, which walks chained strategies (nested ones too) and labels each member; a strategy with
  `requireAllAttributes: false` says one required attribute is enough. Recent changes ask
  `entityHistory/registeredServices/{id}?limit=CHANGES+1`, the extra version describing the oldest one shown.
- Application checks (`PalantirApplicationChecks`, palantir-services-checks.js) are made in the browser from the
  definitions in `registeredServicesById`: catch-all (the pattern, as its regex matching strategy applies it and
  ignoring case as CAS does, matches `PROBE`; compiled once per `PalantirRegisteredServices.version`), plain HTTP (the scheme before the
  pattern's first `://`, compiled alone, accepts `http`, and the host after it is not only localhost, 127.0.0.1 or
  [::1], alone or as a group, whatever port follows), same matching strategy and pattern as a CAS application evaluated first (order, name, id; CAS
  applications only: other protocols' locators pick by client id, SAML2 metadata or WS-Federation realm), expired (zone-less date-times read as UTC, as CAS does; a date alone, `yyyy-MM-dd` or `MM/dd/yyyy`, only after its whole UTC day and shown as that date; CAS still
  matches it and refuses sign-ins) and undocumented. SAML2 entity ids are not checked as
  addresses, and a pattern the browser cannot compile is skipped. Cards show `tag(service)`, *Needs a Look*
  (`PalantirApplications.checksOnly`, not remembered) joins the type filter's search, and the page lists them in
  `#applicationDetailChecks`. There is no per-application PKCE setting, so no PKCE check.
- *Compare* (`PalantirApplicationCompare`, palantir-services-compare.js) shows in the selection bar only with exactly
  two applications selected, reads both definitions again, and draws Changed Only and All Fields in a DataTable
  (`palantirTextColumn` cells) or the JSON difference through `PalantirServiceHistory.compare`/`table`. Its dialog lives
  outside `#dashboard`, so its filter buttons are styled through `.palantir-compare-dialog`.
- A wizard field's own button (generate, remove) sits next to the field's `<label class="mdc-text-field">`, never
  inside it (a button inside a label joins the input's accessible name), in a two-column grid with `align-items: end`
  so it lines up with the input rather than its label (`.registered-service-client-secret-field`).
- Per-application menu actions go in the `applicationsTable` context menu items (palantir-services.js) with `write` naming
  the endpoint they change and `visible` deciding which applications get them, dispatched in `PalantirApplications.actionHandler`;
  e.g. Rotate Client Secrets (`PalantirClientSecretRotation`, palantir-services-actions.js) for OAuth and OIDC apps.
  Actuator `@PostMapping` operations (such as oidcJwks rotate/revoke) must be called with POST, and a SweetAlert answer
  is read from `result.isConfirmed`, never from the result being truthy.
- The applications type filter is a `$.fn.dataTable.ext.search` function limited to `#applicationsTable`, so the cards,
  paging and summary follow it; `updateApplicationTypeFilter` rebuilds its choices in `fetchServices`. Filter the cards
  through the table, never on their own.
- DataTables 3 renamed the settings fields (`nTable` is now `table`, `sTableId` is `tableId`): in `ext.search` functions and
  events, find the table through the API, `new $.fn.dataTable.Api(settings).table().node()`, never a settings field.
- After an application is added, changed or deleted, Palantir calls `fetchServices`: it alone refreshes the table, cards,
  services chart, SAML2 metadata sources and the search's application index. Removing a table row alone leaves them stale.
- Palantir applications: the card view (`#applicationsCards`) is drawn from the DataTable's filtered current page on every
  draw and when a row's class changes, so search, paging and the selected row apply to both views; card buttons call
  `PalantirApplications.actionHandler(key, context)`, the same handler as the row context menu, with `applicationRowContext(id)`.
- The applications selection bar is `position: fixed` at the bottom of the window (it must not push content). It is
  moved to `<body>` on initialization, since an ancestor would otherwise turn fixed into scrolling with the page, so
  style it outside `#dashboard` (its own selectors), hide it when the Applications page is not shown, and lift it
  above the CAS footer (`--palantir-selection-bar-offset`). Palantir scrolls an inner container, not the window.
- Disabling applications (`PalantirApplicationAccess`, palantir-services-actions.js): only
  `DefaultRegisteredServiceAccessStrategy` has `enabled` (serialized only when false, `NON_DEFAULT`); any other strategy
  is combined in an AND `ChainingRegisteredServiceAccessStrategy` with a bare disabled default strategy, which enabling
  removes (a chain left with one strategy is unwrapped). Disabled = default off, AND chain holding one, OR chain of only
  those. Selection (`PalantirApplicationSelection`) is a set of ids shown through checkboxes in the type column and the
  cards; their `change` events are taken in the capture phase, because the table's Material data-table component
  treats any checkbox change inside it as its own row checkbox and throws. Bulk delete goes one DELETE per id with
  `PalantirProgress`; Delete All is `DELETE registeredServices` (it removes stored definitions, so the Palantir
  scenarios never run it).
- `fetchServices` keeps the applications table's search when it reloads (it used to clear it, so disabling or deleting
  while searching lost the search, and scenario steps that searched right after a reload raced the reset). Scenario
  steps that rely on a row being drawn must search for it: the Palantir scenarios can have more applications than one page shows.
- Import posts the chosen file to `registeredServices/import` with the content type of its extension (JSON, YAML, or
  octet-stream for a zip, which the endpoint reads as a zip of JSON files); the file input's `change` handler is bound
  once in `initializeServiceButtons` (namespaced) and the input is cleared, so never bind it inside the button's click.
- Service history (`palantir-services-history.js`) is a jQuery UI dialog over the `entityHistory` endpoint: versions in
  `#entityHistoryTable` (latest first, row data carries `serviceId`/`revisionId`/`index`), a side-by-side diff drawn with
  the jsdiff webjar (global `Diff`) over JSON with sorted keys, the right side always the selected version; restore goes
  through `PalantirServiceHistory.restore` from the footer and the row context menu.
- A deleted application comes back through `PalantirApplicationRestore` (palantir-dashboard.js), which posts
  `entityHistory/registeredServices/{id}/restore` (409 when the id exists again, 404 without a recorded deletion).
  Deleting offers Undo through `PalantirApplicationRestore.deleted`; Home's latest changes offer Restore for cluster
  deletions. Delete All isn't recorded by the Javers aspect, so it can't be undone.
- `fetchServices` returns a promise that resolves with `true` once the table holds the applications, or `false` when
  they could not be read; never race it against a timer. After a change, call `PalantirApplicationSelection.reload()`,
  which tells the operator when the change was saved but the list could not be read again. Navigation to an application
  goes through `navigateToApplication(id)`, which marks its one row by id via `revealApplicationRow`; never search the
  table for an id or a name to find a row.

## Service wizard

- Wizard option lists of types that live in optional modules filter on what the deployment carries: access strategies
  use `PalantirDashboardConfiguration.accessStrategyAvailable(className)`, fed by the dashboard model's
  `supportedAccessStrategies` scan; do not hard-code a module's strategy as always present.
- The wizard is split by what each part does, all loaded together by `PalantirScripts.load("applications")` in the order
  the template lists them: `palantir-services-wizard.js` (dialog, type picker, building the definition),
  `-fields.js` (inputs, selects, mapped values, validity; its own `fields` bundle, as other pages use it), `-release.js`, `-access.js`, `-policies.js` (the sections),
  `-populate.js` (filling from a definition) and `-suggestions.js`. The System page is split the same way:
  `palantir-system.js` (wiring and state) with `-startup.js`, `-dependencies.js`, `-http.js` and `-memory.js` holding
  functions that use no state of `initializeSystemOperations`. A new helper that needs that state stays inside it.
- The wizard check for settings it leaves out (`PalantirServiceEditor.paths`) follows lists item by item. Moving between
  the wizard and the JSON editor goes through `PalantirServiceEditGuard.handOver`: the source dialog's draft is
  removed only after the other dialog holds the edits, unsaved edits stay guarded there, and the saved definition the
  edit started from (for the conflict check) moves with them. `PalantirServiceEditor.carry` starts from what the wizard
  generated and adds back only settings no wizard field writes (`wizardSettings`); it goes inside parts whose type the
  wizard only chooses, and takes maps the wizard edits as a whole (`wizardMaps`) from the wizard, so removals and
  ordered maps stay.
- The wizard turns numeric-looking text into numbers only for fields that are not text settings (`isWizardTextSetting`):
  ids, names, secrets, keys and URLs stay strings. A numeric setting gets a `number` field.
- Wizard contacts are built per contact tab (`wizardContactSlots`); contacts after the third are kept as they are.
- The wizard opens on the first section of its Basics step (`RegisteredServiceSections.start()`) and shows one
  section at a time. A scenario that uses a protocol field (the SAML2 metadata location and its buttons) brings that
  section on screen first with `RegisteredServiceSections.activate("<panel id>")` and `render()`, as the wizard's
  navigation does; it never waits for such a field right after opening the wizard.
- Settings CAS reads from a chain itself rather than its members (the access strategy's `unauthorizedRedirectUrl`) are
  listed as `lift` on the chain kind: the fields show the chain's value and packing moves it back to the chain.
- Picking a registered application from a text field uses `PalantirApplicationSuggestions.attach` (the access
  check's menu), never a `<select>`. Wizard field suggestions go in `PalantirWizardSuggestions.FIELDS` (map keys as
  `path:key`), never a bare jQuery UI autocomplete; their lists are cached per wizard open by `choicesOf`.
- Code that runs on every wizard generation or every key typed must not walk all wizard fields or compile a pattern per
  application: cache what only changes with the fields or the application type (`PalantirWizardChains.modeled()`), read
  a section's options once per drawing, and compile service id patterns once (`PalantirAccessCheck.pattern()`).
- A nested policy chosen by type (delegated authentication, access strategy activation, consent) is a select whose
  renderer writes `{"@class": value}` plus fields carrying the type's short name as a class; its change handler calls
  `showWizardPolicyType(section, select)`, which shows that type's fields and, outside population, empties the rest
  and puts switches back. Give such selects an explicit `id` (the generated one keeps dots after the first) and never
  reuse a section header's id. Prove a new policy with a round trip through `/validate` in palantir-services-editor.
  A type with no fields of its own needs `data: {markerClass: true}` on its option, or generation drops the bare
  `{"@class"}`; options only some application types offer carry `serviceClass` and are added per type (SAML2 in
  `createSamlRegisteredServiceAttributeReleasePolicy`, OIDC in `createOidcRegisteredServiceFields`). Several fields can
  write one nested object (a persistent id generator's salt and attribute): each renderer returns the object with
  its `@class` and `mergeWizardPolicy` joins them; give each a `data("reader")` that picks its value out on populate,
  or the field shows `[object Object]`. When the object's type varies (the identifier generator), the reader notes the opened
  type and the renderer reuses it, forgotten on a type change, so saving never swaps the type.
  Map fields sharing a path across types (`accessStrategy.context`) are filled
  into the container carrying the policy's short class name.
  A type handler empties fields and calls `resetWizardSwitches(section)` only when `!PalantirWizard.populating`: populate
  fills inputs before it sets selects, and each select's handler runs then, so an unguarded handler wipes what was
  just filled in. Never reset switches by clicking those whose `param-selected` is true; that turns default-on
  switches off. Two options must never share a value: populate picks the first.
- The service id field (`#registeredServiceIdFieldContainer`) is created in General and moved into the type's
  protocol section by `placeRegisteredServiceIdField` when the wizard opens; a protocol section holding it must not be
  advanced-only, or its required field drops out of validation.
- Suggested values for wizard text fields live in `PalantirWizardSuggestions.FIELDS`
  (`palantir-services-wizard-suggestions.js`), keyed by the field's dotted path, or `path:key` / `path:value` for the two sides of a
  map field; `list: true` completes comma-separated entries one at a time. A new field with standard values gets an
  entry there, not its own autocomplete; values come from the spec or the CAS model (check the Java setter accepts
  them), never `none` for JWS algorithms. They attach on focus, so map rows added later get them too.
- The service wizard's fields are built in the background once the applications are loaded and the browser is idle
  (`prepareRegisteredServiceWizardWhenIdle`; palantir-services-editor checks the `palantir-wizard-built` mark follows
  `palantir-dashboard-shown`), or on first open if sooner, after the Applications panel ran
  `initializePalantirWidgets`; `buildRegisteredServiceWizardFields` initializes the form's widgets afterwards, so dropdowns
  get the change callback that runs their `data-change-handler` functions. A bare `.selectmenu()` has no such callback.
- The wizard's markup names each section's builder in `<template data-palantir-wizard-field="name">` (plus
  `data-palantir-wizard-arg` for one argument), in document order; `PalantirWizardFields.builders()` runs global builder
  functions by name, or a `SECTIONS` entry for a section that builds more than one thing. No inline `<script>` in
  servicestab.html.
- New or reworked wizard sections are written as definition lists for `createWizardFields(containerId, [...])`
  (palantir-services-wizard-fields.js): `type` (input by default, select, multi, mapped), the field builder's options,
  `renderer` (`palantirCollectionRenderer`, `palantirClassRenderer` or a function), `groovyEditor` and `then`; write a
  conditional field as `condition && {...}`. Keep fields that must come after an asynchronous step in their own list
  inside that step, so the order in the form stays the same.
- A registered service description is HTML (the login page renders it with `th:utext`). Palantir shows it through
  `renderPalantirDescription`, an allowlist of `p`, `br`, `b`/`strong`, `i`/`em` and `u` without attributes, and uses
  `describePalantirDescription` for plain text (search, tooltips); never `escapePalantirMarkup`, which shows the markup.
  The wizard's editor saves a single paragraph without its `<p>` wrapper (`unwrapDescriptionParagraph`, its `renderer`).
  Server-side views write it with `th:utext="${#cas.sanitizeHtml(...)}"` (jsoup, same allowlist); never a bare `th:utext`.
- Links to URLs an application supplies (information, privacy, metadata location) are built only with `applicationLink`,
  which links `http`/`https` URLs alone, in the table and the card view; `escapePalantirMarkup` inside an `href` does not
  stop a `javascript:` URL.
- The wizard's key/value fields (`createMappedInputField`) emit `java.util.TreeMap`, which sorts the keys; a map whose
  order matters (MFA provider selection mappings, first match wins) passes `mapType: "java.util.LinkedHashMap"`.
- A wizard field that several policy types share lists each type's simple class name in `cssClasses`
  (`"hide TypeA TypeB"`); the type's change handler shows `.<Type>` and hides the rest. Fields of different types may share
  a `paramName` (`attributeReleasePolicy.entityIds` is a string for one policy and a set for others): population fills
  every input with that name, and generation skips the hidden ones.
- `generateServiceDefinition` leaves out fields whose container is switched off, judged by `isWizardContainerSwitchedOff`
  (inline `display: none`, or the `hide` class with no inline display), since type handlers reveal fields with either
  `showElements` or jQuery `show()`. Don't judge it by `:visible`: the wizard hides every section but the current one.
- Palantir's service wizard (`palantir-services-sections.js`) maps section groups to `STEPS` (Basics, Protocol,
  Access & attributes, Policies) plus a review. Every available section keeps a tile with `data-section-key` even when its
  step is not shown (the `palantir-services-editor` scenario clicks them by key), and `activate(key)` leaves the review. The type is
  chosen in `chooseRegisteredServiceType()` (SweetAlert with cards), not a select. Every Policies section is an
  `advanced-option`: `advancedSectionsOf(step)` keeps that step clickable while advanced options are hidden, and
  `showStep` turns them on through `#hideAdvancedOptionsButton`. Footer buttons are in DOM order (Cancel, Validate, Copy,
  Save); don't reorder them with CSS `order`, which leaves the keyboard order behind.
- Wizard fields nested under a policy (`multifactorPolicy.x`) must carry `paramType` unless a type selector of that
  policy sets its `@class`; otherwise a definition that only sets those fields is generated without `@class` and CAS
  cannot read it. Fields built from the discovery profile are created in `fetchIfNeeded().always(...)`, never `.done`:
  without the profile they would not exist and their values would be dropped when an application is edited.
- Filling the wizard (`populateWizardFromServiceDefinition`) is event-driven: it starts right after the wizard is set
  up, mapped rows fill synchronously (the add button builds its row at once), and the definition is generated when
  the rows are done; a light `.is-populating` overlay replaces the old "Loading Service Definition" alert. Do not
  reintroduce fixed delays: `buildRegisteredServiceWizardFields` loads the discovery profile first and waits for the
  description editor, and `setDescriptionEditorValue` applies only the latest value and regenerates when it lands late.
- Wizard performance traps: never call `cas.attachFields()` (every text field of the page, plus another set of
  listeners each time) from a per-row or per-open path; use `attachPalantirTextFields(scope)`. Bind handlers in code
  that runs per open or per reload with a namespace and `.off(...)` first (switch buttons, the applications table's
  `draw`). `generateServiceDefinition` coalesces calls into one run. Fields built from a remote document (discovery
  profile, OIDC discovery) must still be created when it fails, with free entry, or their values are dropped on edit.
  Profile with a realistic harness (features, 400 attributes, a rich OIDC application), not the bare mocks.
- Chained policies in the wizard live in palantir-services-chains.js (`PalantirWizardChains`). Its `KINDS` table names
  each chainable setting (path, section, chain class, members key, combine key). The fields hold one member: the
  definition is unpacked (outer chains first) before `populateWizardFromServiceDefinition` and packed (inner first)
  in `buildWizardServiceDefinition`, which `generateServiceDefinition` now wraps. Switching members refills the whole
  wizard from the packed definition. A new chainable setting only needs a `KINDS` entry; members whose type the
  section's select lacks are edited as JSON.

## JSON editor, drafts and edit guards

- Old drafts are redacted at start-up (`removeExpiredDrafts`, marked `secretsLeftOut`), not only when written.
- Matching a draft's list entries to the saved definition (to restore secrets) never goes by position alone.
- Edit conflicts: `PalantirServiceEditGuard.remember(key, definition)` records the server definition an edit of an
  existing application starts from (drafts keep it as `original`, and a resumed draft restores it);
  `checkConflict(mode, text)` re-reads the application before a PUT and returns `save`, `overwrite` or `cancel`. The
  check is client side: the registry has no version to lock on.
- JSON editor (`#editServiceDialog`, `PalantirServiceEditor` / `PalantirServiceTemplates` in `palantir-services-editor.js`):
  two views, a template start screen for new definitions and the editor; footer buttons carry `data-editor-view`.
  Templates reach the page as `serviceTemplates` (`{source, type, definition}`): built in from the palantir module's
  `service-definitions/*.json` (a template's `name`/`description` are its card title/summary; put the telling setting
  first, it is the card's peek; `"..."` client id/secret are replaced on use; `DashboardControllerTests` fails if a
  template loses a field when CAS reads it), and shared from the templates directory (read per view); there are no
  per-browser templates. Use `PalantirServiceEditor.editor()`, not `initializeAceEditor("serviceEditor")`, which would put
  the cobalt theme back; the code theme is `ace/theme/palantir` (`.ace-palantir`, `--palantir-code-*` tokens). Switching
  to the wizard lists settings the wizard dropped and hands the edit-conflict original over.
- `registeredServices` `validate`, POST and PUT answer 400 `{"error": <Jackson message>}` for a definition CAS cannot
  read (`RegisteredServiceJsonSerializer.from` only logs and returns null); Palantir shows it via `showUnreadableDefinition`.
- The wizard and the plain editor are guarded by `PalantirServiceEditGuard` (`palantir-services-guard.js`): each dialog's
  `beforeClose` asks when its JSON differs from the settled baseline, drafts live in localStorage under
  `PalantirServiceDraft:<wizard|editor>:<id|new:<class>>` as `{text, savedAt}` (drafts older than 30 days or without a
  readable `savedAt` are dropped on read and swept by `initialize()`), and a successful save must call `saved(mode)` before closing.
  Scripts and scenarios that cancel a dialog after changing fields must answer "Discard your changes?" (deny button).

### Drafts, comparisons and navigation
- Drafts of application definitions live in `localStorage` for up to thirty days, so they never hold secrets:
  `PalantirServiceEditGuard.writeDraft` replaces the values of secret settings (client secrets, passwords, keys,
  `jwks`) with a marker, also in text that is not valid JSON yet (`redactText`), and resuming a draft puts them back
  from the definition the dialog opens with. A new setting
  that carries a secret under a name the guard does not recognize needs adding to `SECRET_NAMES`.
- Unsaved-change detection and the history diff share `PalantirServiceHistory.sortKeys`: keys are sorted except in
  maps typed as ordered (`LinkedHashMap`), whose order is part of the definition.

## SAML2 tools

- Uploading SAML2 metadata to a metadata manager goes through `PalantirSamlMetadataUpload` (in
  `palantir-protocols.js`), shared by Protocols › SAML2 › Metadata Management and the wizard's Upload Metadata button
  beside the metadata location. The dialog markup lives in `protocolstab.html`, which only administrators get, so the
  wizard checks `PalantirSamlMetadataUpload.available()` before offering it. A managed application's metadata
  location is its manager's source id, such as `mongodb://`. Manage Metadata, beside it under the same condition,
  closes the wizard through its usual `beforeClose` question and calls `showSamlMetadataManager(sourceId)` on
  `dialogclose`; Keep Editing triggers `palantir:closecancelled` on the dialog, which drops that pending handler.
  `palantir-services-saml` covers both with a MongoDb metadata manager.
  A manager's `store` must throw when the document was not stored; the metadata endpoint then answers 500 with the
  reason and the wizard leaves the metadata location alone.
- SAML2 wizard "From Metadata" (`PalantirSamlMetadataImport` in `palantir-services-wizard-saml2.js`): URLs go through
  `samlIdPRegisteredServiceMetadataCache/preview` (browsers cannot read most metadata URLs: no CORS), pasted/chosen XML
  is parsed with `DOMParser`; the definition parts are merged over the wizard's JSON and filled with
  `populateWizardFromServiceDefinition`, which fills contacts through `populateRegisteredServiceContacts` (the generic
  input loop skips `contacts`). The endpoint id is `samlIdPRegisteredServiceMetadataCache` (capital P), which link keys
  keep; the accessor must accept that spelling.
- Palantir SAML2 metadata health (`PalantirSamlMetadataHealth`, palantir-services-wizard-saml2.js) is an applications menu
  item for SAML2 applications: it downloads through the cache endpoint's `/preview`, resolves through the cache endpoint
  itself, and reads certificate expiry in the browser; it never writes. There is no separate SAML2 metadata sources tab.
