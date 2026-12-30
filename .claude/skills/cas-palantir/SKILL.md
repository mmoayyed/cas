---
name: cas-palantir
description: "Palantir, the CAS admin dashboard (palantir/ templates, palantir-*.js, palantir.css): layout, navigation and command palette, shared script helpers, widgets, escaping server values, lookup, MFA and Home pages, metrics, feature toggles and endpoint access. Use when touching Palantir UI code, controllers or scenarios; the applications pages are in cas-palantir-applications."
---

# Palantir admin dashboard

General view, theme and template rules are in the `cas-ui` skill.

Palantir's templates (`templates/palantir/`, `templates/fragments/palantir/`), scripts (`static/js/palantir*.js`) and
`static/css/palantir.css` live in `support/cas-server-support-palantir/src/main/resources`, not in the Thymeleaf
module, so deployments without Palantir do not carry them. `bootRun` adds that folder to its resources when
`casModules` (`-DcasModules` or `CAS_MODULES`) includes `palantir`, so edits there are picked up without a rebuild.

## Reference files

Read the file for the area you touch before changing or reviewing it; its rules are as binding as the ones here.

- [`references/pages.md`](references/pages.md): the individual pages: lookup panels and user tools (Home cards, QR
  devices), MFA pages, the Home overview, metrics and settings, feature toggles and endpoint access, the Users page,
  protocol pages and the CAS login and MCP Server pages.

## Layout, themes, navigation and accessibility

- Palantir's styles, layout and themes live in one file, `palantir.css`: the tokens first, then the page and widget rules,
  then the Meridian layout rules, which refine them and must stay after them. `--palantir-*` tokens are defined
  for light on `html.palantir-page` and for dark on `html.palantir-page[data-theme="dark"]`, and the shared `--cas-ui-*`/`--cas-theme-*` variables are pointed
  at them inside Palantir. Color new rules with the tokens (`var(--palantir-surface, #fff)`), never a bare
  light color; where the brand color sits behind white text, dark needs `--palantir-brand-fill`.
  A rule that paints a fixed (non-token) chip background keeps its fixed text color; move the text to a token only
  together with the background. When a page rule moves to tokens, drop the Meridian dark override that
  only repeated those tokens for it. Shadows mix `--palantir-shadow-ink`
  (`color-mix(in srgb, var(--palantir-shadow-ink, #1f3549) 8%, transparent)`) instead of a fixed rgba. When checking CSS changes in a
  browser by editing rules live, turn transitions off first: a transition keeps the old computed value. A lone test
  element misses sibling rules (`:last-child`), the extra classes widgets add (`ui-widget-header`) and the jQuery UI
  theme, so a declaration that looks repainted there still needs a read of every rule that reaches the real element. The page head applies the
  stored theme (`PalantirTheme` in localStorage: system, light, dark) before first paint, through the blocking
  `palantir-preload.js` (never `defer`/`async`, never inline); `palantir-theme.js` owns the toggle,
  the settings choice, Chart.js defaults and the `palantir:theme-changed` event. Never set `Chart.defaults.borderColor` or
  `backgroundColor`: Chart.js only applies its dataset palette while both keep their stock values; theme the grid through
  `Chart.defaults.scale.grid.color` and `Chart.defaults.scale.border.color`.
- In Palantir the CAS header (`#app-bar`, an MDC fixed top app bar) is positioned absolute, so it scrolls away and
  Palantir's sticky navigation bar is the one bar left on screen; the narrow-screen navigation panel starts at the very
  top (`inset: 0`), never below a header height.
- Palantir sees an actuator endpoint only through the links Spring Boot resolves, so an endpoint declared with
  `defaultAccess = Access.NONE` (such as `oidcVcStatus`) stays hidden, with its tab, until access is granted
  (`management.endpoint.<id>.access` or `management.endpoints.access.default`), whatever `exposure.include` says.
- Palantir's navigation (`fragments/palantir/navigationsidebar.html`) is a top bar: Applications, grouped menus (Identity,
  Sessions, Platform) and the theme, settings and sign-out buttons. Only destinations may be `<li>` (scripts treat every
  `nav.sidebar-navigation ul li` as one and count them with `:visible`; polling also stops when a destination is not
  `:visible`), so closed menus and the narrow-screen overlay hide with `visibility`, never `display: none`.
  `visibility` is animatable: a `transition: all` on anything inside a menu (cas.css has one on sidebar items and icons)
  keeps it on screen after the menu closes, so transitions there name their properties.
  `updatePalantirNavigationGroups()` hides empty groups, marks the active one and writes the page heading.
  A row of inner jQuery UI tabs with one visible tab is clipped out of sight, not hidden, for the same reason.
  DataTables group header rows come from `palantirTableGroupRow(label, columns)` (palantir-utils.js); never inline-style them.
- A Palantir page is a `Tabs` entry (`PalantirDashboardTab(name, index, shortcut)`), a positional MDC tab button in
  `dashboardtabs.html`, a panel `#attribute-tab-N`, a nav `<li data-tab-index=N>`, its scripts in
  `casPalantirDashboardView.html` and lazy initializers through `registerDashboardTabInitializers`; hide it in
  `processNavigationTabs()` when its endpoints are missing. The Users page (index 16, `palantir-users.js`) is a list of
  `PalantirUserLookup.sources()` (key, title, icon, `available()`, `load(username)`, `render(records, username)`): add a
  per-user source there, not a new page (cards are `<details>`; an empty source keeps a hidden card so a reload can
  bring it back, and only the first non-empty card opens by default; a table is the standard `mdc-data-table__table` DataTable, rendered
  empty and filled in the source's `afterRender`); reads go through `PalantirUserLookup.get` (404 means no records; the audit log
  endpoint needs a form content type even on GET and matches its principal as a regex, so quote it; the events endpoint
  takes exact `principal` and `type` filters, as the Risky Logins card uses).
- Magnify any chart or SVG diagram with markup only: a button with `data-palantir-magnify="<target id>"` (optional
  `data-palantir-magnify-title`), or `data-palantir-magnifiable="Title"` on the target for a click (legend clicks and controls inside are left alone)
  (`PalantirMagnifier` in palantir-utils: Chart.js canvases are redrawn, SVGs zoom and pan).
- Command palette sections are discovered, never listed: every tab of every `.jqueryui-tabs` in a page, at any depth,
  and any element with `data-palantir-search-section="Label"`. New sub-sections need nothing but markup; use
  `data-palantir-search="false"` to hide one, `data-palantir-search-label` / `-keywords` to rename it or add words.
  A tab that a page reveals in its initializer (class `d-none` until then) must declare what it needs with
  `data-palantir-requires="<CasActuatorEndpoints accessor> feature:<CasFeature>"` so search finds it before the page
  is opened; once the page has opened, the page's own show/hide decision wins.
- Short screens: `keepPalantirPopupsInView()` (palantir-utils) caps every `.palantir-dialog` at the window height
  (content scrolls), re-centers dialogs that grow or overflow, and positions select menus upward when there is no room
  below in the window or in their dialog (dialogs clip with `overflow: hidden`). Don't give dialogs fixed heights taller
  than the window, and don't rely on jQuery UI's own `flip` for select menus inside dialogs.
- A row of a label, a jQuery UI selectmenu and buttons uses `.palantir-control-row` (centered, one height).
- Keyboard shortcuts are listed from `palantirShortcutGroups()` (palantir-hotkeys.js) for both the `?` overlay and the
  Settings tab; add a new hotkey there too.
- A page whose link can name something (`PalantirLinks.DETAILS`) also clears it when its bare link is followed
  (`PalantirLinks.CLEARED`), so Back to `#users` shows no user; decide whether an application exists from its own
  read, never from the list read earlier.
- Link a username, service URL, ticket-granting ticket or tenant to its page with `PalantirEntityLinks`
  (palantir-dashboard.js: `user`, `service`, `ticket`, `tenant`, or `link(kind, value, content, classes)`); it draws
  plain markup when that page isn't offered, and one delegated handler follows `[data-palantir-open]` (a button can
  carry it too). A service URL opens the application `registeredServices/matches` selects. Tickets never go into the
  address (`#tickets` only, looked up with `lookUpPalantirTicket`); tenants have `#tenants/<id>`.
- `PalantirPanelFocus` (palantir-utils.js) focuses the first usable text field of a page or inner tab when it is shown;
  don't add per-page focus calls on activation. Mark a better field `data-palantir-autofocus`, or keep a region out with
  `data-palantir-no-autofocus`. Esc in a page field blurs it. A scenario that presses single-key shortcuts after switching
  pages must press Escape (or blur) first.
- Row context menus: always `initializeDataTableContextMenu({table, selector, items, callback})` (palantir-utils; jQuery
  contextMenu, already themed and keyboard-reachable); `items` may be a function of the row context, items take
  `visible` and `write: "<endpoint>"`. Search for `initializeDataTableContextMenu`/`$.contextMenu` before building any menu.
  Never call `$.contextMenu` with fixed `items` and no `build`: jQuery contextMenu renders such a menu into the page,
  hidden, as soon as it is registered, and that list then sits before every menu opened later, where scenarios waiting
  for `.context-menu-list .context-menu-item` to be visible keep finding the hidden one. `initializeContextMenu` builds
  every menu, fixed items included, when it opens.
- Cards that stand in for table rows: draw them with `palantirRowCards(table, row => row.record, card)` (or
  `renderPalantirRecordCards`), pass `cards: "<cardsId>"` to `initializeDataTableContextMenu`, and give each card at
  most one primary button `data-palantir-card-action="<menu key>"` plus `palantirRecordCardMenuButton(label)`; never
  add per-card click handlers or repeat menu actions as card buttons, and never `.off("click")` a cards container.
- Long JSON goes in an MDC dialog with an Ace editor (call `editor.resize()` on `MDCDialog:opened`), not inline in a
  side panel.
- `initializeTableAndDialogAccessibility()` (palantir-utils.js) names every DataTable and its pagination, names icon-only
  controls from their `title`, marks modal dialogs `aria-modal` and names jQuery UI select menus from their label (jQuery
  UI points the label's `for` at the button). Tables with a row context menu get focusable rows (Enter clicks, Shift+F10
  opens the menu) through `initializeDataTableContextMenu`. jQuery UI tabs still trip axe's nested-interactive rule.
- The command palette (`palantir-command-palette.js`, Ctrl/⌘+K and `/`) reads its entries from the nav, the outer inner-tab
  row of each panel, `registeredServicesById` and a few actions each time it opens, so a new page or inner tab shows up on its
  own; it is a jQuery UI dialog with a categorized autocomplete, not another library. Ctrl+K, `/` and `?` are one document keydown
  handler in `initializeCommandPalette`: Ctrl+K works inside fields, `/` and `?` are matched on `event.key` (not
  hotkeys key codes) so they work on any layout and the numeric keypad, and are ignored while typing in a field.
  It reopens with the last query (selected) and marks the last chosen label, from `localStorage["PalantirCommandPalette"]`;
  the mark is applied once, in the autocomplete `open` event after `autoFocus`, only for the search the dialog opens with.
  Entries for the text typed itself (a username, an address, a ticket id) come from `typedEntries`; a ticket id is
  never remembered (`isSecret`: ticket ids and JWT-shaped tokens; an entry with `remembered: false`).
- Save a file the browser built or fetched with `savePalantirFile(blob, name)` (palantir-utils.js).
- A request that carries an `Authorization` header of its own (Heimdall's simulation, the MCP page) goes through
  `fetch` with `credentials: "omit"`, never `$.ajax`: a refusal whose `WWW-Authenticate` offers Basic (Heimdall, the
  MCP endpoint) otherwise makes the browser hold the request behind a sign-in prompt, which never ends in headless
  scenarios. Such a request also sends nothing of the session the operator did not type.
- Never ask for something CAS may not have and let it answer 404: scenarios count every failed request. A Micrometer
  counter exists only once something was counted, so read the meter names (`GET metrics`) and skip absent meters, as
  `PalantirMetrics` and `PalantirThrottlingSummary.names` do. Health checks are off in CAS unless turned on: the dashboard
  configuration's `healthContributors` lists the ones CAS has (`DashboardController`, named as the health endpoint names
  them, `PalantirOverview.healthCheckName`); read `health/<name>` only when it is listed.
- A polled table refreshes through `replacePalantirTableRows(table, rows, draw)`: one `rows.add`, one draw, and nothing
  at all when the rows equal what it shows. `highlightElements(root)` highlights only the code blocks in `root`; log
  panes carry `hljs nohighlight` and are never highlighted. The log file is read with `Range` requests from where the
  last read stopped (`PalantirLogStreams.readFile`), CAS events with `since` from the newest one shown (`PalantirCasEvents`).
- A panel read once, or when asked, shows its read status with `PalantirReadStatus.track(panel, name, read)` (a pill
  like a poll's, with Refresh); call the function it returns to read again so the pill follows. Both kinds draw their
  pill with `PalantirStatusPill` (`in(panel, …)`, `show(pill, state, text)`); a new status pill uses it too. A lookup that fills a
  panel goes through `PalantirBusy.during`; a request nobody awaits still gets a `.fail`. Outcomes use
  `PalantirDialogs.done/error/info/confirm/wait`, never `Swal.fire("Success", ...)`. Remove table rows with
  `removePalantirRows(rows)`, which keeps the focus on the table and takes `table.row(...)` (whose API has
  `node()`) as well as `table.rows(...)` (`nodes()`). "Single Sign-On" in labels, both parts capitalized.
- A library only one page uses goes into that page's bundle (`scripts` in casPalantirDashboardView.html), its
  stylesheet too: `PalantirScripts` loads a `.css` entry as a stylesheet placed before Palantir's own. Palantir's
  layout sets `deviceScriptsDisabled`, so fragments/scripts.html leaves out fingerprintjs and dexie.
- Suggestions in a SweetAlert input: a jQuery UI autocomplete with `appendTo: popup` (in `didOpen`) and
  `palantir-suggestion` items, as `suggestPalantirLoggerNames` does; appended to the body, the menu (z-index 1000)
  hides behind the dialog. Enter on a highlighted suggestion fills it and confirms the dialog. The open menu covers the
  dialog's buttons, so a scenario closes it (`$(Swal.getInput()).autocomplete("close")`) before clicking one; otherwise the
  click can land on a suggestion and leave the dialog open (`palantir-login`).
- Palantir's DataTables use `table-layout: fixed`, so a percentage or `1%` width does not size a column to its content.
  A column holding controls (a select plus a button) gets a class (`columnDefs` `className`) with an explicit
  border-box width that fits the controls plus the cell padding, `overflow: visible`, and the controls fixed widths;
  the text column beside it wraps (the loggers' level column). Check such a layout with the real DataTables, MDC and
  Bootstrap stylesheets, not a bare table.
- To look at Palantir without a running CAS: render `palantir/casPalantirDashboardView` with Thymeleaf, the layout dialect,
  OGNL and a stub `#cas` expression object (jars from a built war; SpEL `?:` inside `${}` and `T(...)` need rewriting for
  OGNL), serve `static/` with the webjars (npm for those not in the war), and stub the actuator URLs in Playwright.
- Palantir dialogs sit outside `#main-content`, so `applySharedDialogStyle()` (palantir-utils.js, called from
  `initializePalantir`) adds `cas-ui palantir-dialog` on `dialogcreate`; style dialogs through those classes, qualified enough
  to beat the Cupertino theme (`.ui-dialog.palantir-dialog …`). Use the `classes` option, not the deprecated `dialogClass`.
  jQuery 4 dropped `isWindow`/`isFunction`, which the jQuery UI 1.12 position plugin shipped with contextMenu still calls and
  which replaces jQuery UI's own position: `installJQueryCompatibility()` must run before any dialog, menu or tooltip opens.
  Tom Select wrappers carry `z-index: 10000`; open select menus are raised above them.
- Text fields never draw the `#dashboard :focus-visible` ring (one rule at the start of the Meridian section of palantir.css): a
  field inside a rounded search wrapper shows focus on the wrapper with `:focus-within`, a bordered field changes its
  border color. A new search wrapper needs its own `:focus-within` rule.
- Every switch and checkbox in Palantir has one look: a pill track, `--palantir-toggle-off` grey and `--palantir-toggle-on`
  green, with a white knob (`palantir.css`, end of file). MDC switches keep their markup and classes, since
  scripts read and set `mdc-switch--selected` and `aria-checked`; only their drawing is overridden. Visible checkboxes
  are drawn the same way with `appearance: none`; checkboxes marked `palantir-sr-only` and `role="switch"` inputs with
  their own track are left alone. A new switch reuses the switchbutton fragment, an MDC switch or a checkbox, never a
  look of its own.

### Feature catalog
- Chart.js copies axis defaults into each chart when it is made, so theme colors are given as functions
  (`PalantirTheme.chartColors`), never as values read once; code that needs the grid or text color reads
  `PalantirTheme.chartColors`, not `Chart.defaults`.
- Pages are named by their stable key (`Tabs.X.key`, rail `data-page`), not their index: show one with
  `PalantirPages.open(Tabs.X)`, check it with `PalantirPages.available`, and never click a rail item by
  `data-tab-index`. Links are `#<key>`, `#<key>/<detail>` and `#<key>/<tab>/<inner tab>` (`PalantirLinks`); a page with
  details registers a handler in `PalantirLinks.DETAILS` and calls `PalantirLinks.shown(tab, detail)` when it shows one.
  A tab's name in a link is its label slug without the page's name (`PalantirLinks.slug`); give a short or stable one
  with `data-palantir-link` on the `<li>`, keep names unique within a row and never numeric (on a page with details,
  the rest of a link is a detail unless every name in it matches a tab). Switching panels replaces the address (`panelChanged`), so scenarios compare a page's
  link with `PalantirLinks.parse(location.hash).tab`, not `#<key>`. Inner jQuery UI
  tabs are remembered by panel id (`palantirInnerTabIndex`).

## Scripts and shared helpers

- Only the scripts every page uses are `<script>` tags (theme, palantir, dashboard, endpoints, utils, settings, charts,
  discovery, features, command palette, hotkeys, edit guard). Every page's own scripts, Ace (minified build) and the
  diff library are bundles under `scripts` in the dashboard configuration, fetched by `PalantirScripts`
  (palantir-utils.js): `PalantirScripts.PAGES` names each page's bundles, `PalantirScripts.NEEDS` the bundles a bundle
  needs (a page with an Ace field needs `ace`; a page building dialogs with the wizard's field builders needs
  `fields`). A new page script goes in its page's bundle, never in the static list.
- Scripts share one global scope, so core code (and a page reaching into another page) never names another bundle's
  function directly: register tab initializers as `() => initializeX()`; answer "can this be offered" from
  `PalantirAvailability` (palantir-endpoints.js), not from the page's class; before calling into another page, open it
  with `initializeDashboardTab` or `await PalantirScripts.ready("bundle")`; when the other page only needs refreshing
  if it was opened, guard with `typeof x === "function"`. State or helpers several pages use (`registeredServicesById`,
  `applicationProtocolOf`, audit targets, `refreshCasServerConfiguration`) live in core. Page scripts run no code at
  load other than declarations, because they may load after `DOMContentLoaded`.
- Chart.js and the shared chart code (`palantir-charts.js`) are the `charts` bundle, not page scripts: a page that
  draws charts lists `charts` in `PalantirScripts.NEEDS` (applications, home, system, tasks, logging, metrics), page
  charts live in their page's bundle (`palantir-system-charts.js`, `initializeTasksCharts` in palantir-tasks.js), and
  `PalantirScripts.LOADED.charts` applies the theme's chart colors once Chart.js is there. Core code checks
  `typeof Chart` first. Application names and audit targets, which pages without charts use, live in core
  (palantir-dashboard.js).
- The Tickets page browses with `ticketRegistry/query` (`type`, `id`, `principal`, `decode=true`, `count`), always
  bounded by the Show count; `PalantirTicketBrowser` keeps the decoded tickets by row key (`t<index>`), never by id, so
  ticket ids stay out of the DOM's attributes and the address; the table shows them shortened, Copy copies the whole id.
- A new logger is set in CAS at once (`POST loggers/{name}` with the chosen level) and the loggers are read again; never
  add a row that exists only on the page.
- System page reads that rarely change are cached on `PalantirSystemCharts` (metric names for ten minutes, the audit
  events chart once a minute); do not read a list endpoint at every refresh.
- Check cross-bundle references after moving code with a dependency analysis (espree and eslint-scope from
  `ci/tests/puppeteer/node_modules`): every reference from one bundle into another not in its `NEEDS` must be guarded,
  lazy, or behind a page init.
- In a `th:inline="javascript"` block, never write `[` directly before an inlined `/*[[...]]*/` (as in `[/*[[...]]*/]`):
  Thymeleaf reads `[/` as a closing element and the page fails to render. Put the value on its own line.
- Pop-ups go through `PalantirDialogs` (palantir-utils.js): `wait(title, text)`, `confirm({title, text, ...})` (whose
  answer has `isConfirmed`; it shows a deny button only without `showCancelButton: true`, so a pop-up that wants deny and
  cancel both, like the MCP elicitation's Decline and Cancel, passes `showDenyButton: true`), `error(title, text)` and
  `done(title, text)`; titles are text. Use `Swal.fire` directly
  only for pop-ups with their own buttons or content, such as forms.
- Anything read again on its own goes through `PalantirPolling.every(name, run, {tab, panel, when, every})`: one clock,
  paused while the browser tab is hidden or the poll does not apply, one request at a time. The clock asks `applies`
  (which lays the page out for a panel) only once a poll is due; a poll that was due while it did not apply is asked
  again on `PalantirPolling.beat(true)`, which the page, panel and window changes send, so a new kind of context change
  calls `notifyPalantirPollingContextChanged()`. Never add a `setInterval` poller.
- A lookup that fills a panel goes through `PalantirBusy.during({region, after, button, label, failure, request})`,
  never `PalantirDialogs.wait`: the panel is marked busy, a line under the form shows a bar, what is looked up and
  Cancel (the request must have `abort()`), the old results stay dimmed, and a failure is reported on that line.
  Clear and redraw the results only once `answered` is true. `PalantirDialogs.wait` is kept for server-wide operations
  (refresh, import, Groovy cache). A restart goes through `PalantirRestart.start()` (palantir-system.js): progress with
  the elapsed time, `PalantirPolling.suspended` while CAS is away, CAS seen down and up again through `probe()` (which
  answers `{state, started}`, `started` being the overview's `server.contextStarted`, the application context's start
  time: a restart through the actuator keeps the JVM, so `server.started` does not change), a new start time counting
  as restarted, then Reload or Stay; tests replace `request`, `probe`, `reload` and `POLL`.
- A poll that fills a panel passes `status: "#panel"` (and `focus: true` when its run checks the panel itself), so the
  panel shows when it last read, whether it is paused, waiting in the background or failed, with Pause. A run reports
  failure by rejecting or answering `false` (never by catching and finishing normally), and `null` when it read
  nothing; a jQuery request returned as is counts as read once answered, whatever its body, so a body of `false` or
  `null` is not taken for either. Every request a run starts is returned or awaited, never left running, and a run that makes several reads
  waits for all of them with `palantirAllRead(reads)`. A page's first read goes through the returned run, or through `PalantirPolling.counts(run, started)`, so
  the pill does not wait for the clock. A lookup passes `showing` so a failure names what the old results are of. A panel with a toolbar marks the pill's place with
  `data-palantir-poll-status`.
- The session is `PalantirSession` (palantir-dashboard.js): checked every 15 seconds and at once when a jQuery or fetch
  answer is a 401 or comes from the login page (`/adminlogin`; jQuery's own XHR is kept on the settings as
  `palantirXhr` for its `responseURL`). The check asks `/dashboard/session`, so nothing else ends the session. It also
  logs unhandled promise rejections, ignoring aborted and read-only requests.
- A data table wider than its page scrolls inside its `.dt-layout-cell` (one rule at the end of palantir.css);
  do not add per-table `overflow-x` wrappers around a DataTable.
- `palantirSettings()` is read from the browser once and kept; whatever writes the settings calls
  `forgetPalantirSettings()` (another tab's change is picked up from the `storage` event).
- Polled tables redraw with `draw(false)` so paging survives a refresh, and each poll is wrapped in `palantirOneAtATime`
  (palantir-utils.js) so a slow endpoint never gets a second request while the first is on its way; a reload after a
  change calls the unwrapped function. Every value in an actuator URL path or query goes through `encodeURIComponent`.
- Durations and times use the shared helpers in palantir-utils.js, never a page's own formatter: `PalantirDurations.millis(value,
  unit)` reads a number in the given unit or an ISO-8601 duration (`PT1H30M`, `P1DT2H`) and answers milliseconds or
  null, and `short` (requests), `nanos` (trace spans), `clock` (sessions), `span` (uptime) and `exact` (configured
  intervals) format milliseconds; `palantirLocalTime(value)` shows a server time. A data table decorates its rows with
  `decoratePalantirTableRows(selector)` in its `drawCallback` and its search, length and paging controls with
  `applyMdcDataTableControls(selector)`.
- A page initializer stays short: a part of the page with its own tables and state is a class with static state, a
  static `initialize()` that builds its tables and static methods that read and draw (the System page:
  `PalantirSystemCharts`, `PalantirSystemInfo`, `PalantirHttpActivity`, `PalantirHeapDump`, `PalantirLiveMemory`), or a
  function that builds it and returns what loads it later (`initializeSpringBeans()` on the Configuration page). Move
  nested functions out with the scope analysis (espree and eslint-scope): a nested function is movable when it reads
  none of its parent's variables, and references are rewritten from the scope's references, never by text search.
- Definition JSON is read with `palantirParseJson` and written with `palantirStringifyJson` (palantir-utils.js), never
  plain `JSON.parse`/`JSON.stringify`: ids above 2^53 are kept as their digits and written back as numbers. A field
  that produces such an id registers it with `palantirLargeId`; digit strings that were text stay text.

## Forms, dialogs and widgets

- Every label, caption, heading, tab, button, chip, switch label, column header, card title, dialog title and dialog
  button in Palantir is title case, including the ones built in JS and the step titles the access check endpoint returns:
  "Chain Several Strategies", "Look Up User casuser", "3 Applications Deleted". Short words (a, an, the, and, or, of, in,
  on, to, for, by, with, at, as, from, via, per, than, into) stay lowercase unless first or last; acronyms keep their
  capitals (SAML2, SSO, MFA); hyphenated words capitalize each part (Sign-On); particles of phrasal verbs are capitalized
  (Turned On, Look Up). Sentences stay sentence case: tooltips (`title` attributes), screen-reader-only text, help and
  hint text, placeholders, dialog body text, notes, toasts and long "Are you sure ...?" confirmations. When a string
  changes, update the puppeteer scenarios that assert it (`grep` the `palantir-*` scenarios).
- Palantir forms: Enter submits through the form's primary button, which is `type="submit"` while the form keeps
  `onsubmit="return false;"` (the button's click handler does the work); every dashboard form needs that attribute, since a
  form with one text field and no handler reloads the page on Enter. Don't add per-input Enter key handlers.
- Palantir file pickers are drop zones: an invisible file input covers a themed `<label>`, so click, keyboard and drop reach
  the native input (`.palantir-saml-metadata-import__file`); don't leave a bare `type="file"` in a themed dialog.
- Palantir date fields use the jQuery UI date picker: give the input the `jquery-datepicker` class and, for a format other
  than the picker's default, a `dateFormat` data value (`createInputField({data: {dateFormat: "yy-mm-dd"}})`; quoted text is
  literal, e.g. `yy-mm-dd'T'00:00:00` for a date-time field). `initializeDatePickers` attaches it and fires `input` on pick.
  The picker's `#ui-datepicker-div` is raised above dialogs in `palantir.css`. Don't add another date library.
- A SweetAlert opened over a modal jQuery UI dialog can only take focus because `allowAlertsOverModalDialogs` extends
  `_allowInteraction`; without it the dialog pulls focus back and the alert's inputs cannot be typed into.
- `PalantirProgress` (palantir-utils.js) is the modal progress dialog for waits: `open(title, message, detail)`,
  `update(message, percent)` with `null` for "busy" (an animated bar; the server reports no progress), `close()`.
  Import uses it: real upload percentages from `xhr.upload` progress events, busy while CAS imports, busy while the table
  refreshes. Start busy rather than at 0%: intercepting proxies (and Playwright routes) deliver no upload events.
  SweetAlert2 calls `didOpen` after the popup has opened, so an `update` made right after `open` (a request answered at
  once) would be overwritten by the first message; the dialog keeps the latest message and percent and `didOpen` shows
  those. Any Swal content filled in `didOpen` needs the same care.
- jQuery UI tooltips (one `$(document).tooltip`) close on `mouseleave` or jQuery's `remove` event; markup replaced
  with `innerHTML` (the wizard step bar, toolbars) fires neither, so `closeOrphanedTooltips` watches the targets of open
  tooltips and closes those detached or hidden. Prefer `$(x).html(...)` for new redraws anyway.
- MDC dialogs (`MDCDialog.attachTo`) whose only content is an Ace editor fail to open (MDC's focus trap throws
  "Element must have at least one focusable child"); show documents with `showPalantirCodeDialog(dialogId, title, text,
  mode)` (jQuery UI, editor id = dialog id + "Editor"). Ten MDC dialogs with buttons remain (consent, tenants, pac4j,
  attribute definitions, SAML metadata entries, changelog, sessions, HTTP traces, thread dumps).
- A Tom Select that accepts names it does not suggest (`create: true`), such as the configuration property name, sets
  `addPrecedence: true`, so Enter takes what was typed and a suggestion is picked with the arrows or a click; an exact
  match is still chosen. Search the id first (weighted `searchField`), and turn a typed but unchosen value into an
  option before `setValue`, which ignores values that are not options.

### Switches and checkboxes
- A SweetAlert2 question that moves focus once answered passes `returnFocus: false`; otherwise SweetAlert2 hands focus
  back to the element that had it after it closes, undoing the move.
- After a scenario answers a SweetAlert2 question, it waits for `.swal2-container` to leave the page before clicking
  anything else: the backdrop fades out (`swal2-backdrop-hide`) and takes clicks until it is removed, which drops the
  next click on a slower CI runner. Asking the same question again is the worst case: a check on the dialog's title then
  passes against the closing dialog, whose buttons no longer answer (`palantir-users`, unlocking twice).
- A scenario clicks an item of a list Palantir may redraw after it first appears (the MFA providers) inside the page,
  `page.$eval(selector, (item) => item.click())`: `page.click` resolves the element first and fails with "Node is
  detached from document" when the redraw lands in between (`palantir-users`, Simple MFA).
- Enter is checked by pressing it in a scenario (`page.focus(field)`, `page.keyboard.press("Enter")`), not by clicking
  the button: the QR Code Devices card's `<form data-palantir-no-submit>` and the Simple MFA Issue Token dialog's
  inputs (keydown bound to `Swal.clickConfirm()` in `didOpen`) are both covered that way in `palantir-users`.

## Escaping server values and session security

- `notyf` messages are text: `palantirTextNotifications` (palantir.js) escapes every message, since Notyf sets them
  with `innerHTML`; don't pre-escape them or pass markup.
- Markup that CAS sends to be shown as HTML (interrupt messages) goes through `sanitizePalantirHtml` (palantir-utils.js:
  inert parse, allow-listed tags without attributes, http/https/mailto links only); use `palantirHtmlText` for plain-text
  cells. Never put such markup in the page with `.html()` directly.
- Values from the server go into markup through `palantirCode(value)` (escaped `<code>`) or
  `escapePalantirMarkup`; outside `palantirHtml`, never `<code>${value}</code>`. User agents, principals and attribute values are
  attacker-controlled.
- Text that comes from the server or from users, such as log messages, logger names and metric tag values, is put in
  the page with jQuery `text` or text nodes, or `escapePalantirMarkup` inside markup, never as raw HTML.
- New markup is built with the `palantirHtml` template tag (palantir-utils.js): it escapes every value, in text and
  attributes, so write `${value}`, not `${escapePalantirMarkup(value)}`. Nested `palantirHtml` templates and arrays of
  them (`${items.map(item => palantirHtml`<li>${item}</li>`)}`, no `.join("")`) go in as markup when built in the same
  step (no `await` between); between tags `null`, `undefined` and `false` write nothing. Inside a tag (attribute
  values) every value is escaped text, made markup included, and booleans print, so `aria-checked="${checked}"` works. Every
  markup helper returns `palantirHtml` output (a helper whose result is also used outside templates, such as a table cell,
  returns ``palantirHtml`${parts}` `` over an array rather than a joined string); `palantirHtml.raw` is left only for markup
  given as a parameter (`PalantirEntityLinks.link` content) and for an already escaped lone value.
  Attribute fragments such as ` disabled title="…"` cannot be a value inside a tag: write the tag once per variant.
  A lone value as text is `escapePalantirMarkup(value)`, never ``palantirHtml`${value}` ``, which would let text equal
  to markup made in the same step through unescaped.
- A page's `initialize*Operations` function stays a short entry point; the work lives in static classes per panel
  (`initialize`, `read`, renderers, menu and dialog methods), as on Tasks (`PalantirThreadDump`, `PalantirScheduledTasks`)
  and Logging (`PalantirLoggers`, `PalantirLogStreams`). When splitting one, keep the entry name, ids, requests and texts,
  convert its markup helpers to `palantirHtml`, and compare old and new rendering in a browser harness.
  Every Palantir script is a classic script sharing one global scope: a new top-level class, `let`, `const` or
  `function` name must not exist in any other script (a clash stops a whole file with a SyntaxError, and a second
  function of the same name silently replaces the first), so check before naming one. Mutable state is never a
  top-level `let`: it is a static field of the class that owns it (`PalantirPages.active`, `PalantirWizard.populating`,
  `PalantirStatusCharts.signInsChart`), and code in another bundle that may run before that bundle loads tests
  `typeof PalantirWizard !== "undefined"`. `notyf` is the one shared global instance.
- No inline event handlers (`onclick=`, `oninput=`, `onsubmit=`…) in Palantir templates or in markup built in scripts,
  and no `style` attributes in templates: bind handlers with jQuery after the markup is inserted, put layout in
  palantir.css, and mark a form that must never submit with `data-palantir-no-submit`. A computed style in built
  markup (a progress width) goes in `data-palantir-style="width: 40%"`, which palantir-utils.js applies through the
  style object. The dashboard's server-side settings are the JSON block `#palantirDashboardConfiguration`, read through
  `PalantirDashboardConfiguration`; add a setting there as a JSON member, not as a script.
- Every Palantir scenario runs under CAS's default content security policy (no empty `content-security-policy`
  override); palantir-access, palantir-login-cas, palantir-mcp-server and palantir-mcp-signin also fail on any policy
  violation. Keep Palantir free of
  scripts from other hosts and of workers not served by CAS or made from a blob.
- There is one escaper, `escapePalantirMarkup` in palantir-utils.js; do not add file-local `escapeHtml` helpers.
  DataTables renders every column as HTML, hidden ones included: a column of plain text declares
  `render: palantirTextColumn` and its rows hold the raw value (so sorting, searching and group rows see the real
  text); a column that holds built markup escapes each value with `escapePalantirMarkup` or `palantirCode`.
- To check a Palantir Copy button in a scenario, replace `navigator.clipboard.writeText` on the page for the click and
  restore it: headless Chrome grants no clipboard access (`palantir-system`, Copy Entity ID).
- jQuery UI dialog titles (`title`, `dialog("option", "title", …)`) are set as text: never escape what goes in them,
  or `&` shows as `&amp;`. Swal is the opposite: `title` is markup, `titleText` is text.
- Descriptions from configuration metadata may carry markup: show them with `sanitizePalantirHtml` and search them
  with `palantirHtmlText`.
- Swal titles with names or other outside text use `titleText`, never `title`, which is markup.
- Administrator checks in Palantir's Java use `PalantirAuthorities.isAdministrator`.
- Writes to the actuator and to Palantir made with the browser's session need the CSRF token (Palantir declares those
  paths through `getCsrfProtectedSessionEndpoints`). `PalantirCsrf` in palantir-utils.js adds `X-CSRF-TOKEN` to every
  same-origin `$.ajax` and `fetch` write; a form posted by script, such as Logout, calls `PalantirCsrf.addTo(form)`.
  A raw `XMLHttpRequest` write must set the header itself. Clients with an `Authorization` header are not asked.
- `/palantir/dashboard/session` answers only the signed-in name; never hand the session id to scripts.
