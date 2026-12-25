/* global $, CAS_FEATURES, CasActuatorEndpoints, openRegisteredServiceWizardDialog, activateDashboardTab, Swal, Tabs,
   Chart, PalantirHome, PalantirScripts, ace, Diff, initializeDashboardTab, PalantirLinks, PalantirPages,
   PalantirPanelFocus, registeredServicesById, navigateToApplication, PalantirCsrf, palantirOneAtATime,
   PalantirPolling, PalantirBusy, palantirSettings, forgetPalantirSettings, createInputField,
   createRegisteredServiceAttributeReleasePolicy, createRegisteredServiceAccessStrategy,
   createRegisteredServiceExpirationPolicy, populateWizardFromServiceDefinition, PalantirWizardSuggestions,
   calculateCvssScore, normalizeHttpExchange, formatMemoryBytes, PalantirStartupTimeline, PalantirModules,
   PalantirDashboardConfiguration, replacePalantirTableRows, PalantirCasEvents, removePalantirRows,
   initializeThrottlesOperations, showSamlMetadataManager, PalantirMetrics, PalantirApplicationAccess,
   PalantirApplicationDetail, openTopApplication, PalantirCommandPalette, PalantirServiceEditGuard,
   initializeCasFeatureCatalog, PalantirRestart, palantirBasicCredentials, initializeSystemCharts,
   initializePrometheusCharts, createPalantirChart, notyf, PalantirHeapDump, PalantirStatusCharts,
   PalantirApplicationCharts, PalantirFederationEntity */
const assert = require("assert");
const fs = require("fs");
const os = require("os");
const path = require("path");
const cas = require("../../cas.js");

const DASHBOARD_URL = "https://localhost:8443/cas/palantir/dashboard";

const TRUST_MARK_TYPE = "https://trustanchor/trust-marks/certified-provider";

const TABS = [
    {index: 0, label: "Applications", button: "#applicationsTabButton", tabs: "applications-tabs", tables: ["applicationsTable", "entityHistoryTable"]},
    {index: 1, label: "System", button: "#systemTabButton", tabs: "system-tabs", tables: ["systemTable", "httpRequestMappingsTable"]},
    {index: 2, label: "Tickets", button: "#ticketsTabButton", tabs: "tickets-tabs", tables: ["ticketsTable"]},
    {index: 3, label: "Tasks", button: "#tasksTabButton", tabs: "tasks-tabs", tables: ["scheduledTasksTable", "threadDumpTable"]},
    {index: 4, label: "Access Strategy", button: "#accessStrategyTabButton", tabs: "accessstrategy-tabs", tables: ["accessStrategyAttributesTable"]},
    {index: 5, label: "Logs & Audits", button: "#loggingTabButton", tabs: "logging-tabs", tables: ["loggersTable", "auditEventsTable", {id: "casEventsTable", requires: "events"}]},
    {index: 6, label: "SSO Sessions", button: "#ssoSessionsTabButton", tabs: "ssosessions-tabs", tables: ["ssoSessionsTable", "springSessionsTable"]},
    {index: 7, label: "Configuration", button: "#configurationTabButton", tabs: "configuration-tabs", tables: ["configurationTable", "configPropsTable"]},
    {index: 8, label: "Attribute Resolution", button: "#personDirectoryTabButton", tabs: "attributes-tab", tables: ["attributeDefinitionsTable", "attributeRepositoriesTable"]},
    {index: 9, label: "Authentication", button: "#authenticationTabButton", tabs: "authentication-tabs", tables: ["authenticationHandlersTable"]},
    {index: 10, label: "Consent", button: "#consentTabButton", tabs: null, tables: [{id: "consentTable", requires: "attributeConsent"}]},
    {index: 11, label: "Protocols", button: "#protocolsTabButton", tabs: "protocols-tabs", tables: []},
    {index: 12, label: "Throttles", button: "#throttlesTabButton", tabs: null, tables: ["throttlesTable"]},
    {index: 13, label: "MFA", button: "#mfaTabButton", tabs: "mfa-tabs", tables: ["mfaDevicesTable"]},
    {index: 14, label: "Multitenancy", button: "#tenantsTabButton", tabs: "tenancy-tabs", tables: ["tenantsTable"]},
    {index: 15, label: "Cluster", button: "#clusterTabButton", tabs: "cluster-tabs", tables: []},
    {index: 16, label: "Users", button: "#usersTabButton", tabs: null, tables: []},
    {index: 17, label: "Home", button: "#homeTabButton", tabs: null, tables: []}
];

/**
 * Record every uncaught error and console error for the whole run.
 *
 * Tabs, widgets and wizard sections are all built on demand now, and a builder that throws is
 * caught and logged rather than surfaced, so the console is the only place a broken panel shows up.
 *
 * @param page the puppeteer page
 * @returns {string[]} the live array failures are appended to
 */
function trackFailures(page) {
    const failures = [];
    page.on("pageerror", (error) => failures.push(`pageerror: ${error.message}`));
    page.on("console", (message) => {
        if (message.type() === "error") {
            const url = message.location()?.url;
            failures.push(url ? `console: ${message.text()} [${url}]` : `console: ${message.text()}`);
        }
    });
    page.on("response", (response) => {
        if (response.status() >= 400) {
            failures.push(`response: ${response.status()} ${response.request().method()} ${response.url()}`);
        }
    });
    return failures;
}

/**
 * Wait until the dashboard has finished starting up.
 *
 * The rail is only populated once the feature catalog resolves, so a visible dashboard means
 * initializePalantir got past the point where it decides which tabs exist.
 *
 * @param page the puppeteer page
 */
async function waitForDashboard(page) {
    await page.waitForFunction(() => {
        const dashboard = document.querySelector("#dashboard");
        return dashboard !== null
            && !dashboard.classList.contains("d-none")
            && typeof CAS_FEATURES !== "undefined"
            && typeof PalantirScripts === "function";
    }, {timeout: 60000});
    const features = await page.evaluate(() => CAS_FEATURES.length);
    await cas.logg(`Dashboard ready with ${features} CAS features`);
    assert(features > 0);
}

/**
 * The ticket registry endpoint is read-only in this scenario: its write controls are disabled and a request that
 * would change something through it is refused before it is sent, while other endpoints stay writable.
 *
 * @param page the puppeteer page
 */
async function verifyReadOnlyEndpoint(page) {
    await cas.separator();
    const deletes = [];
    const onRequest = (request) => {
        if (request.method() === "DELETE" && request.url().includes("/actuator/ticketRegistry")) {
            deletes.push(request.url());
        }
    };
    page.on("request", onRequest);
    const outcome = await page.evaluate(async () => {
        let refused = null;
        try {
            await $.ajax({url: `${CasActuatorEndpoints.ticketRegistry()}/clean`, type: "DELETE"});
        } catch (xhr) {
            refused = xhr.statusText;
        }
        return {
            access: PalantirDashboardConfiguration.actuatorEndpointAccess().ticketRegistry,
            writable: CasActuatorEndpoints.writable("ticketRegistry"),
            servicesWritable: CasActuatorEndpoints.writable("registeredServices"),
            cleanDisabled: $("#cleanTicketsButton").prop("disabled"),
            newServiceDisabled: $("#newService").prop("disabled"),
            refused: refused
        };
    });
    page.off("request", onRequest);
    await cas.log(`Ticket registry access: ${JSON.stringify(outcome)}`);
    assert(outcome.access === "READ_ONLY");
    assert(!outcome.writable && outcome.servicesWritable);
    assert(outcome.cleanDisabled && !outcome.newServiceDisabled);
    assert(outcome.refused === "palantir-read-only");
    assert(deletes.length === 0);
    await page.evaluate(() => notyf.dismissAll());
}

/**
 * The Modules tab under System Info lists the CAS modules the server runs. A build that does not record module
 * details, as local builds do not, reports none, and the tab says so.
 */
async function verifyCasModules(page) {
    await page.evaluate(async () => {
        $(`nav.sidebar-navigation ul li[data-tab-index=${Tabs.SYSTEM.index}]`).trigger("click");
        await initializeDashboardTab(Tabs.SYSTEM);
        $("#system-tabs").tabs("option", "active", $("#system-tabs ul li a[href='#systeminfo-tab']").parent().index());
        $("#system-info-tabs").tabs("option", "active", $("#system-info-tabs ul li a[href='#casmodules-tab']").parent().index());
    });
    await page.waitForFunction(() => PalantirModules.modules !== null, {timeout: 30000});
    const modules = await page.evaluate(() => ({
        count: PalantirModules.modules.length,
        cards: $("#casModulesCards .palantir-modules__card").length,
        empty: $("#casModulesCards .palantir-empty-state").text()
    }));
    await cas.logg(`CAS modules: ${modules.count}`);
    if (modules.count === 0) {
        assert(modules.empty.includes("no CAS modules"));
        return;
    }
    assert(modules.cards === modules.count);
    await page.type("#casModulesFilter", "palantir");
    await page.waitForFunction(() => $("#casModulesCards .palantir-modules__card").toArray()
        .every((card) => card.textContent.toLowerCase().includes("palantir")), {timeout: 10000});
    await page.click("#casModulesCards .palantir-modules__card [data-module-action='dependency']");
    const declaration = await page.evaluate(() => $("#casModulesCards .palantir-modules__dependency:not([hidden]) code").text());
    await cas.log(`Declared as: ${declaration}`);
    assert(declaration.includes("org.apereo.cas") && declaration.includes("palantir"));
    await page.evaluate(() => $("#casModulesFilter").val("").trigger("input"));
}

async function verifySystemMetrics(page) {
    await page.evaluate(() => {
        localStorage.removeItem("PalantirPinnedMetrics");
        $(`nav.sidebar-navigation ul li[data-tab-index=${Tabs.SYSTEM.index}]`).trigger("click");
    });
    await page.waitForFunction(() => PalantirPages.active === Tabs.SYSTEM.index, {timeout: 30000});
    await page.evaluate(() => {
        const index = $("#system-tabs ul li a[href='#systemmetrics-tab']").parent().index();
        $("#system-tabs").tabs("option", "active", index);
    });
    await page.waitForFunction(() => $("#metricsTiles [data-metric-tile]").length > 0
        && $("#metricsTiles .palantir-metrics__tile-number").toArray().every((element) => element.textContent !== "…"), {timeout: 30000});
    const tiles = await page.evaluate(() => $("#metricsTiles [data-metric-tile]").map((index, element) =>
        `${$(element).find(".palantir-metrics__tile-name").text()}=${$(element).find(".palantir-metrics__tile-number").text()}`).get());
    await cas.logg(`Metrics board: ${tiles.join(", ")}`);
    assert(tiles.some((tile) => tile.startsWith("jvm.memory.used=") && tile.endsWith("%")));

    await page.click("#metricsExplorerView");
    await page.waitForFunction(() => $("#metricsList [data-metric='jvm.threads.peak']").length === 1, {timeout: 30000});
    await page.click("#metricsList [data-metric='jvm.threads.peak']");
    await page.waitForFunction(() => $("#metricsDetailName").text() === "jvm.threads.peak"
        && $("#metricsDetailStats .palantir-metrics__stat").length > 0, {timeout: 30000});
    const value = await page.evaluate(() => $("#metricsDetailStats strong").first().text());
    await cas.logg(`Peak threads in the explorer: ${value}`);
    assert(/^\d[\d,.]*$/.test(value));

    await page.click("#metricsDetailPin");
    await page.waitForFunction(() => JSON.parse(localStorage.getItem("PalantirPinnedMetrics"))
        .some((pin) => pin.name === "jvm.threads.peak"), {timeout: 10000});
    await page.click("#metricsDetailPin");
    await page.waitForFunction(() => !JSON.parse(localStorage.getItem("PalantirPinnedMetrics"))
        .some((pin) => pin.name === "jvm.threads.peak"), {timeout: 10000});
    await page.click("#metricsBoardView");
    await page.evaluate(() => localStorage.removeItem("PalantirPinnedMetrics"));
}

async function verifySignIns(page) {
    await page.evaluate(() => {
        const index = $("#system-tabs ul li a[href='#systemstatus-tab']").parent().index();
        $("#system-tabs").tabs("option", "active", index);
    });
    await page.waitForFunction(() => /sign-ins · counted at/.test($("#signInsChartStatus").text()), {timeout: 30000});
    const status = await page.evaluate(() => $("#signInsChartStatus").text());
    const counted = await page.evaluate(() => PalantirStatusCharts.signInsChart.data.datasets.map((dataset) => dataset.data.length));
    await cas.logg(`Sign-ins chart: ${status}; hours per series ${counted.join(", ")}`);
    assert(counted.every((hours) => hours === 2));

    await page.waitForFunction(() => /every minute|^No /.test($("#multifactorProvidersChartStatus").text()), {timeout: 30000});
    await cas.logg(`Multifactor by provider: ${await page.evaluate(() => $("#multifactorProvidersChartStatus").text())}`);
    assert(await page.$("#systemstatus-tab #topApplicationsChart") === null);
}

/**
 * Open the Application Startup page twice: the steps are read once, drawn with a progress bar that goes away once
 * they are all shown, and found by name.
 *
 * @param page the puppeteer page
 */
async function verifyStartupTimeline(page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.startup()))) {
        await cas.logy("The startup endpoint is not available; skipping");
        return;
    }
    const requests = [];
    const listener = (request) => {
        if (/\/actuator\/startup/.test(request.url())) {
            requests.push(request.url());
        }
    };
    page.on("request", listener);
    const open = (tab) => page.evaluate((href) => {
        $("#systemTabButton").trigger("click");
        $("#system-tabs").tabs("option", "active", $(`#system-tabs ul li a[href='${href}']`).parent().index());
    }, tab);
    await open("#casstartup-tab");
    await page.waitForFunction(() => $("#startupProgress").prop("hidden")
        && ($("#startupTimelineList .startup-step-row").length > 0 || $("#startupTimelineList p").length > 0), {timeout: 60000});
    await open("#systemstatus-tab");
    await open("#casstartup-tab");
    await cas.sleep(1000);
    page.off("request", listener);
    const drawn = await page.evaluate(() => ({
        rows: $("#startupTimelineList .startup-step-row").length,
        steps: PalantirStartupTimeline.steps?.length ?? 0
    }));
    await cas.logg(`Application Startup drew ${drawn.rows} of ${drawn.steps} steps with ${requests.length} request(s)`);
    assert(requests.length === 1 && drawn.rows === drawn.steps);
    if (drawn.rows > 0) {
        const name = await page.evaluate(() => $("#startupTimelineList > .startup-step-row").last().find(".startup-step-name").first().text());
        await page.evaluate((value) => $("#startupStepFilter").val(value).trigger("input"), name);
        await page.waitForFunction((value) => $("#startupTimelineList .startup-step-row:visible").first()
            .find(".startup-step-name").first().text() === value, {timeout: 10000}, name);
        await page.evaluate(() => $("#startupStepFilter").val("").trigger("input"));
    }
}

/**
 * Open the Authentication Flows page: the flow catalog loads, the diagram renderer is loaded from its WebJAR, at most
 * once, and the first flow is drawn as a state diagram with its definition shown below it. The renderer may already be
 * on the page before this step starts listening, so its presence is checked rather than a fetch counted.
 *
 * @param page the puppeteer page
 */
async function verifyAuthenticationFlowDiagram(page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.springWebflow()))) {
        await cas.logy("The Spring Webflow endpoint is not available; skipping");
        return;
    }
    const renderers = [];
    const listener = (response) => {
        if (/\/webjars\/mermaid\/[^/]+\/dist\/mermaid\.min\.js/.test(response.url())) {
            renderers.push(response.status());
        }
    };
    page.on("response", listener);
    await page.evaluate(() => {
        $("#systemTabButton").trigger("click");
        $("#system-tabs").tabs("option", "active", $("#system-tabs ul li a[href='#caswebflowtab-tab']").parent().index());
    });
    await page.waitForFunction(() => $("#webflowContainer svg g.node").length > 0
        && $("#webflowStatus").prop("hidden"), {timeout: 60000});
    page.off("response", listener);
    const drawn = await page.evaluate(() => ({
        flow: $("#webflowFilter").val(),
        nodes: $("#webflowContainer svg g.node").length,
        definition: $("#webflowMarkdown").text()
    }));
    await cas.logg(`Drew the ${drawn.flow} flow with ${drawn.nodes} node(s); renderer responses: ${renderers.join(", ")}`);
    assert(renderers.length <= 1 && renderers.every((status) => status === 200), `Renderer responses: ${renderers.join(", ")}`);
    assert(await page.evaluate(() => typeof mermaid !== "undefined"
        && $("script[src*='/webjars/mermaid/']").length === 1), "The diagram renderer is loaded once");
    assert(drawn.definition.startsWith("stateDiagram-v2"));
    assert(await page.evaluate(() => !$("#webflowMagnifyButton").hasClass("hide")));
}

/**
 * Import tenants on the Multitenancy page. A file as Export writes it, a list of tenant definitions, chosen with
 * Import, is registered once the operator confirms, and its tenant shows up in the tenants table. A JSON file that
 * holds no tenant definition is refused in the page, naming the file, and nothing is sent to CAS.
 *
 * @param page the puppeteer page
 */
async function verifyTenantImport(page) {
    await cas.separator();
    assert(await page.evaluate(() => PalantirPages.available(Tabs.MULTITENANCY)), "The Multitenancy page is offered");
    await page.evaluate(() => PalantirPages.open(Tabs.MULTITENANCY));
    await page.waitForFunction(() => $.fn.dataTable.isDataTable("#tenantsTable")
        && $("#tenantsTable").DataTable().rows().data().toArray().some((row) => row.tenantId === "shire")
        && $("#importTenantsButton").is(":visible"), {timeout: 30000});

    const tenantId = `palantir-imported-${Date.now()}`;
    const directory = fs.mkdtempSync(path.join(os.tmpdir(), "palantir-tenants-"));
    const exported = path.join(directory, "tenants.json");
    fs.writeFileSync(exported, JSON.stringify([{
        "@class": "org.apereo.cas.multitenancy.TenantDefinition",
        id: tenantId,
        description: "Imported through Palantir"
    }], null, 2));
    const registrations = [];
    const onRequest = (request) => {
        if (request.method() === "POST" && /\/actuator\/multitenancy\/tenants$/.test(request.url())) {
            registrations.push(request.postData());
        }
    };
    page.on("request", onRequest);

    const [chooser] = await Promise.all([
        page.waitForFileChooser({timeout: 10000}),
        page.click("#importTenantsButton")
    ]);
    await chooser.accept([exported]);
    await page.waitForFunction((id) => Swal.isVisible() && Swal.getTitle()?.textContent === `Import Tenant ${id}?`,
        {timeout: 10000}, tenantId);
    const [response] = await Promise.all([
        page.waitForResponse((answer) => answer.request().method() === "POST"
            && /\/actuator\/multitenancy\/tenants$/.test(answer.url()), {timeout: 30000}),
        page.click(".swal2-confirm")
    ]);
    await cas.log(`Registering tenant ${tenantId}: ${response.status()}`);
    assert(response.status() === 200, `CAS registers the imported tenant: ${response.status()}`);
    await page.waitForFunction((id) => Swal.isVisible() && Swal.getTitle()?.textContent === `Tenant ${id} Imported`,
        {timeout: 30000}, tenantId);
    await page.click(".swal2-confirm");
    await page.waitForFunction(() => !Swal.isVisible() && $(".swal2-container").length === 0, {timeout: 10000});
    await page.waitForFunction((id) => $("#tenantsTable").DataTable().rows().data().toArray().some((row) => row.tenantId === id)
        && $("#tenantsTable tbody").text().includes(id), {timeout: 30000}, tenantId);
    assert(registrations.length === 1 && JSON.parse(registrations[0]).id === tenantId, `Registrations: ${registrations.join(" | ")}`);
    await cas.logg(`Imported tenant ${tenantId} is listed`);

    const notTenants = path.join(directory, "palantir-not-tenants.json");
    fs.writeFileSync(notTenants, JSON.stringify({palantir: "not a tenant definition"}));
    await (await page.$("#importTenantsFile")).uploadFile(notTenants);
    await page.waitForFunction(() => Swal.isVisible() && Swal.getTitle()?.textContent === "Nothing Imported", {timeout: 10000});
    const text = await page.evaluate(() => Swal.getHtmlContainer()?.textContent ?? "");
    await cas.log(`Importing a file without a tenant definition: ${text}`);
    assert(text === "palantir-not-tenants.json is not a tenant definition, or a list of them as Export writes it.", text);
    await page.click(".swal2-confirm");
    await page.waitForFunction(() => !Swal.isVisible() && $(".swal2-container").length === 0, {timeout: 10000});
    page.off("request", onRequest);
    assert(registrations.length === 1, `A file without a tenant definition sends nothing to CAS: ${registrations.length}`);
    fs.rmSync(directory, {recursive: true, force: true});
}

/**
 * Analyze the heap of CAS now, from the HTTP Requests panel of the System page. Without retained sizes, CAS reads its
 * class histogram without a heap dump, so the panel lists at most 50 classes by shallow size, largest first, with the
 * totals and when it was updated.
 *
 * @param page the puppeteer page
 */
async function verifyHeapDumpAnalysis(page) {
    await cas.separator();
    await page.evaluate(() => PalantirPages.open(Tabs.SYSTEM));
    await page.waitForFunction(() => typeof PalantirHeapDump !== "undefined" && $("#httprequeststab").is(":visible"), {timeout: 30000});
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.heapDumpAnalysis()))) {
        await cas.logy("The heap dump analysis endpoint is not available; skipping");
        return;
    }
    await page.evaluate(() => $("#httprequeststab").trigger("click"));
    await page.waitForFunction(() => $("#refreshHeapDumpAnalysisButton").is(":visible")
        && !$("#refreshHeapDumpAnalysisButton").prop("disabled"), {timeout: 30000});
    const [response] = await Promise.all([
        page.waitForResponse((answer) => answer.request().method() === "POST"
            && /\/heapDumpAnalysis\/current\?retained=false$/i.test(answer.url()), {timeout: 60000}),
        page.click("#refreshHeapDumpAnalysisButton")
    ]);
    await cas.log(`Analyzing a heap dump CAS takes now: ${response.status()}`);
    assert(response.ok(), `CAS takes and analyzes a heap dump: ${response.status()}`);
    await page.waitForFunction(() => $("#heapDumpClassesTable").DataTable().rows().count() > 0
        && $("#heapDumpAnalysisStatus").text().startsWith("Updated")
        && !Swal.isVisible() && !$("#refreshHeapDumpAnalysisButton").prop("disabled"), {timeout: 60000});
    const shown = await page.evaluate(() => ({
        rows: $("#heapDumpClassesTable").DataTable().rows().data().toArray().map((row) => ({className: row.className, retained: row.retained})),
        summary: $("#heapDumpClassesSummary").text(),
        column: $("#heapDumpSizeColumn").text().trim()
    }));
    await cas.log(`Heap dump analysis: ${shown.rows.length} classes, ${shown.summary}, largest ${shown.rows[0]?.className}`);
    assert(shown.rows.length > 0 && shown.rows.length <= 50, `At most 50 classes are listed: ${shown.rows.length}`);
    assert(shown.rows.every((row, index) => row.className && (index === 0 || shown.rows[index - 1].retained >= row.retained)),
        "Classes are listed by retained size, largest first");
    assert(/objects · /.test(shown.summary), `The totals are shown: ${shown.summary}`);
    assert(shown.column === "Shallow", `Without retained sizes the size column is the shallow size: ${shown.column}`);
    await cas.logg("The class histogram of CAS is read on the server and listed");
}

/**
 * Check that a change sent with the browser's session needs the CSRF token, and that Palantir has the token to send.
 * The requests go around Palantir's own sending, which adds the token, and are expected to fail; their failures are
 * taken off the list of unexpected ones.
 *
 * @param page the puppeteer page
 * @param failures the failures recorded so far
 */
async function verifySessionWritesCarryToken(page, failures) {
    await cas.separator();
    const before = failures.length;
    const answers = await page.evaluate(() => {
        const send = (token) => new Promise((resolve) => {
            const xhr = new XMLHttpRequest();
            xhr.open("POST", CasActuatorEndpoints.health());
            if (token) {
                xhr.setRequestHeader("X-CSRF-TOKEN", token);
            }
            xhr.onloadend = () => resolve(xhr.status);
            xhr.send();
        });
        const token = PalantirCsrf.token();
        return Promise.all([send(null), send(token)]).then(([without, sent]) => ({token: token !== null, without, sent}));
    });
    failures.push(...failures.splice(before).filter((failure) => !/actuator\/health/.test(failure)));
    await cas.log(`A change sent with the session: ${JSON.stringify(answers)}`);
    assert(answers.token, "Palantir has the CSRF token to send");
    assert(answers.without === 403, `A change without the token is refused: ${answers.without}`);
    assert(answers.sent !== 403, `A change with the token gets past the check: ${answers.sent}`);
    await cas.logg("Changes made with the browser's session need the CSRF token, which Palantir sends");
}

/**
 * Check that a poll runs one at a time: calls made while its request is on its way start nothing new.
 *
 * @param page the puppeteer page
 */
async function verifyPollsDoNotPileUp(page) {
    const started = await page.evaluate(() => {
        let count = 0;
        let finish = null;
        const poll = palantirOneAtATime(() => {
            count++;
            return new Promise((resolve) => {
                finish = resolve;
            });
        });
        poll();
        poll();
        poll();
        const whileRunning = count;
        finish();
        return new Promise((resolve) => setTimeout(resolve, 0)).then(() => {
            poll();
            return {whileRunning, after: count};
        });
    });
    assert(started.whileRunning === 1 && started.after === 2, `Polls run one at a time: ${JSON.stringify(started)}`);
    await cas.logg("A slow poll is not started again while it is still on its way");

    const scheduled = await page.evaluate(() => {
        let runs = 0;
        let asked = 0;
        let applies = false;
        let finish = null;
        PalantirPolling.every("scenario", () => {
            runs++;
            return new Promise((resolve) => {
                finish = resolve;
            });
        }, {when: () => {
            asked++;
            return applies;
        }, every: 60000});
        const poll = PalantirPolling.polls.find((entry) => entry.name === "scenario");
        PalantirPolling.beat();
        const notDue = {asked, runs};
        poll.last -= 60000;
        PalantirPolling.beat();
        const whileHidden = {asked, runs};
        applies = true;
        PalantirPolling.beat();
        const askedAgain = asked;
        PalantirPolling.beat(true);
        const once = runs;
        PalantirPolling.beat(true);
        PalantirPolling.beat();
        const notAgain = runs;
        finish();
        PalantirPolling.polls = PalantirPolling.polls.filter((entry) => entry.name !== "scenario");
        return {notDue, whileHidden, askedAgain, once, notAgain};
    });
    assert(scheduled.notDue.asked === 0 && scheduled.notDue.runs === 0,
        `A poll that is not due is not asked whether it applies: ${JSON.stringify(scheduled)}`);
    assert(scheduled.whileHidden.asked === 1 && scheduled.whileHidden.runs === 0 && scheduled.askedAgain === 1,
        `A due poll that does not apply waits for a change of what is shown: ${JSON.stringify(scheduled)}`);
    assert(scheduled.once === 1 && scheduled.notAgain === 1,
        `The scheduler runs a poll once it applies, and not again before its time: ${JSON.stringify(scheduled)}`);
    const settings = await page.evaluate(() => {
        const before = palantirSettings() === palantirSettings();
        const stored = localStorage.getItem("PalantirSettings");
        localStorage.setItem("PalantirSettings", JSON.stringify({refreshInterval: 42}));
        const cached = palantirSettings().refreshInterval;
        forgetPalantirSettings();
        const fresh = palantirSettings().refreshInterval;
        if (stored === null) {
            localStorage.removeItem("PalantirSettings");
        } else {
            localStorage.setItem("PalantirSettings", stored);
        }
        forgetPalantirSettings();
        return {before, cached, fresh};
    });
    assert(settings.before && settings.cached !== 42000 && settings.fresh === 42000,
        `The settings are read once and again after they change: ${JSON.stringify(settings)}`);
    await cas.logg("The shared scheduler runs polls only when they apply, on their own clock");
}

/**
 * A lookup that fills a panel shows that it is busy in the panel, with a way to cancel it, and says in place why it
 * failed, rather than in a pop-up that blocks the dashboard; a panel that reads itself again shows when it last read
 * and can be paused. The failure the lookup is made to report is logged to the console on purpose, so it is not counted
 * as a browser error.
 *
 * @param page the puppeteer page
 * @param failures the failures recorded so far
 */
async function verifyInlineProgress(page, failures) {
    await cas.separator();
    const before = failures.length;
    const busy = await page.evaluate(async () => {
        const region = $("<div>", {id: "scenarioBusyRegion"}).appendTo("body");
        let request = null;
        const running = PalantirBusy.during({
            region: "#scenarioBusyRegion",
            label: "Looking up casuser",
            failure: "The sessions could not be read",
            request: () => {
                request = $.Deferred();
                const promise = request.promise();
                promise.abort = () => request.reject({statusText: "abort"});
                return promise;
            }
        });
        const again = await PalantirBusy.during({region: "#scenarioBusyRegion", label: "Again", failure: "Again", request: () => $.Deferred().resolve(1)});
        await new Promise((resolve) => setTimeout(resolve, 300));
        const line = region.prev(".palantir-busy");
        const shown = {
            busy: region.attr("aria-busy"),
            visible: !line.prop("hidden"),
            text: line.find(".palantir-busy__text").text(),
            popup: Swal.isVisible()
        };
        line.find(".palantir-busy__cancel").trigger("click");
        const cancelled = await running;
        const failed = await PalantirBusy.during({
            region: "#scenarioBusyRegion",
            label: "Looking up casuser",
            failure: "The sessions could not be read",
            showing: () => "the sessions of alice",
            request: () => $.Deferred().reject({status: 503, statusText: "Service Unavailable"})
        });
        const result = {
            again: again.answered, shown, cancelled: cancelled.answered, failed: failed.answered,
            error: line.hasClass("is-error") ? line.text() : "", busyAfter: region.attr("aria-busy") ?? null
        };
        line.remove();
        region.remove();
        return result;
    });
    failures.push(...failures.splice(before).filter((failure) => !failure.includes("The sessions could not be read")));
    await cas.log(`Inline progress: ${JSON.stringify(busy)}`);
    assert(busy.again === false && busy.shown.busy === "true" && busy.shown.visible && !busy.shown.popup);
    assert(busy.shown.text.startsWith("Looking up casuser") && busy.cancelled === false && busy.failed === false);
    assert(busy.error.includes("The sessions could not be read") && busy.error.includes("503") && busy.busyAfter === null);
    assert(busy.error.includes("Still showing the sessions of alice"), `A failure names what is still shown: ${busy.error}`);
    await cas.logg("A lookup shows its progress in the panel, can be cancelled, and reports a failure in place");

    const status = await page.evaluate(async () => {
        const panel = $("<div>", {id: "scenarioPollPanel"}).appendTo("body");
        let runs = 0;
        let fail = false;
        const run = PalantirPolling.every("scenario status", () => {
            runs++;
            return fail ? Promise.reject(new Error("down")) : Promise.resolve(true);
        }, {every: 60000, status: "#scenarioPollPanel"});
        const poll = PalantirPolling.polls.find((entry) => entry.name === "scenario status");
        const text = () => panel.find(".palantir-poll-status__text").text();
        const state = () => panel.find(".palantir-poll-status").attr("data-state");
        PalantirPolling.beat();
        const waiting = {state: state(), text: text()};
        panel.find(".palantir-poll-status__toggle").trigger("click");
        poll.last -= 60000;
        PalantirPolling.beat();
        const paused = {state: state(), text: text(), runs};
        panel.find(".palantir-poll-status__toggle").trigger("click");
        await new Promise((resolve) => setTimeout(resolve, 0));
        const resumed = runs;
        const live = {state: state(), text: text()};
        fail = true;
        await run();
        const failed = {state: state(), text: text()};
        PalantirPolling.polls = PalantirPolling.polls.filter((entry) => entry.name !== "scenario status");
        panel.remove();
        return {waiting, live, paused, resumed, failed};
    });
    await cas.log(`Poll status: ${JSON.stringify(status)}`);
    assert(status.waiting.state === "waiting" && status.waiting.text.startsWith("Waiting for the first read"));
    assert(status.live.state === "live" && status.live.text.startsWith("Updated just now"));
    assert(status.paused.state === "paused" && status.paused.runs === 0 && status.resumed === 1);
    assert(status.failed.state === "failed" && status.failed.text.startsWith("Refresh failed"));
    await cas.logg("A panel that reads itself again shows when it last read, can be paused, and shows a failed read");
}

/**
 * Check that only the scripts every page uses come with the dashboard, and that each page's scripts, with the editor,
 * the diff library and the application wizard, are fetched when first needed, the bundles a bundle needs first, with
 * the editor in its minified build.
 *
 * @param page the puppeteer page
 */
async function verifyScriptsOnFirstUse(page) {
    await cas.separator();
    const state = await page.evaluate(async () => {
        const bundled = Object.values(PalantirDashboardConfiguration.all().scripts).flat()
            .map((url) => new URL(url, location.href).pathname);
        const deferred = $("script[defer]").toArray().map((script) => new URL(script.src, location.href).pathname)
            .filter((src) => /\/js\/palantir/.test(src));
        const throttlesBefore = PalantirScripts.loading.has("throttles") ? "loaded" : typeof initializeThrottlesOperations;
        const librariesBefore = {
            highlight: PalantirScripts.loading.has("highlight") ? "loaded" : typeof window.hljs,
            tomselect: PalantirScripts.loading.has("tomselect") ? "loaded" : typeof window.TomSelect,
            palette: PalantirScripts.loading.has("palette") ? "loaded" : typeof PalantirCommandPalette,
            guard: PalantirScripts.loading.has("applications") ? "loaded" : typeof PalantirServiceEditGuard,
            catalog: PalantirScripts.loading.has("system") ? "loaded" : typeof initializeCasFeatureCatalog,
            position: $("script[src*='jquery.ui.position']").length,
            trumbowyg: PalantirScripts.loading.has("fields") ? "loaded" : typeof $.trumbowyg,
            yaml: PalantirScripts.loading.has("configuration") ? "loaded" : typeof window.jsyaml,
            charts: PalantirScripts.loading.has("charts") ? "loaded" : typeof window.Chart,
            dexie: typeof window.Dexie,
            fingerprint: typeof window.FingerprintJS,
            animate: $("link[href*='animate']").length
        };
        await PalantirScripts.load("throttles", "applications", "system", "configuration");
        const stylesheets = $("link[rel='stylesheet']").toArray().map((link) => link.href);
        const trumbowygStyle = stylesheets.findIndex((href) => href.includes("trumbowyg"));
        return {
            deferred: deferred.length,
            bundledAndDeferred: deferred.filter((src) => bundled.includes(src)),
            ace: typeof ace,
            diff: typeof Diff,
            usersOrder: PalantirScripts.withNeeds(["users"]),
            applicationsOrder: PalantirScripts.withNeeds(["applications"]),
            throttlesBefore,
            throttlesAfter: typeof initializeThrottlesOperations,
            librariesBefore,
            librariesAfter: {trumbowyg: typeof $.trumbowyg, yaml: typeof window.jsyaml, charts: typeof window.Chart,
                highlight: typeof window.hljs, tomselect: typeof window.TomSelect, catalog: typeof initializeCasFeatureCatalog,
                themed: typeof window.Chart?.defaults?.color === "function"},
            trumbowygStyleFirst: trumbowygStyle >= 0 && trumbowygStyle < stylesheets.findIndex((href) => href.includes("/css/palantir")),
            wizard: typeof openRegisteredServiceWizardDialog,
            wizardParts: [typeof createInputField, typeof createRegisteredServiceAttributeReleasePolicy,
                typeof createRegisteredServiceAccessStrategy, typeof createRegisteredServiceExpirationPolicy,
                typeof populateWizardFromServiceDefinition, typeof PalantirWizardSuggestions, typeof showSamlMetadataManager],
            systemParts: [typeof calculateCvssScore, typeof normalizeHttpExchange, typeof formatMemoryBytes,
                typeof PalantirStartupTimeline, typeof PalantirModules, typeof PalantirMetrics, typeof initializeSystemCharts,
                typeof initializePrometheusCharts, typeof createPalantirChart],
            minified: $("script[src*='ace-builds']").toArray().every((script) => script.src.includes("/src-min-noconflict/"))
        };
    });
    await cas.log(`Scripts fetched on first use: ${JSON.stringify(state)}`);
    assert(state.deferred === 9 && state.bundledAndDeferred.length === 0, `Only the shared scripts come with the page: ${JSON.stringify(state)}`);
    assert(["highlight", "tomselect", "palette", "guard", "catalog"].every((name) => ["loaded", "undefined"].includes(state.librariesBefore[name]))
        && state.librariesBefore.position === 0, `Highlighting, Tom Select, the palette, the edit guard and the feature catalog load on first use: ${JSON.stringify(state.librariesBefore)}`);
    assert(state.librariesAfter.highlight === "object" && state.librariesAfter.tomselect === "function" && state.librariesAfter.catalog === "function",
        `They load with the pages that use them: ${JSON.stringify(state.librariesAfter)}`);
    assert(state.throttlesBefore !== "function" && state.throttlesAfter === "function");
    assert(["loaded", "undefined"].includes(state.librariesBefore.trumbowyg) && ["loaded", "undefined"].includes(state.librariesBefore.yaml),
        `Trumbowyg and js-yaml come with the pages that use them: ${JSON.stringify(state.librariesBefore)}`);
    assert(state.librariesBefore.dexie === "undefined" && state.librariesBefore.fingerprint === "undefined" && state.librariesBefore.animate === 0,
        `Palantir loads no browser storage, fingerprint or animation library: ${JSON.stringify(state.librariesBefore)}`);
    assert(["loaded", "undefined"].includes(state.librariesBefore.charts),
        `Chart.js comes with the pages that draw charts: ${JSON.stringify(state.librariesBefore)}`);
    assert(state.librariesAfter.charts === "function" && state.librariesAfter.themed,
        `Chart.js loads with the charts bundle and takes the theme's colors: ${JSON.stringify(state.librariesAfter)}`);
    assert(state.librariesAfter.trumbowyg === "object" && state.librariesAfter.yaml === "object" && state.trumbowygStyleFirst,
        `Trumbowyg and js-yaml load with their bundles, Trumbowyg's styles before Palantir's: ${JSON.stringify(state)}`);
    assert(JSON.stringify(state.usersOrder) === JSON.stringify(["ace", "tomselect", "fields", "access", "users"]), `Users needs ${state.usersOrder}`);
    assert(JSON.stringify(state.applicationsOrder) === JSON.stringify(["ace", "diff", "tomselect", "fields", "highlight", "protocols", "charts", "applications"]),
        `Applications needs ${state.applicationsOrder}`);
    assert(state.ace === "object" && state.diff === "object" && state.wizard === "function" && state.minified);
    assert(state.wizardParts.every((part) => part === "function") && state.systemParts.every((part) => part === "function"),
        `Every part of the wizard and the System page is loaded: ${JSON.stringify(state)}`);
    await cas.logg("Each page's scripts, the editor, the diff library and the wizard are fetched on first use");
}

/**
 * Home opens first and draws its cards; a card can be hidden and shown again, moved, and put in the spotlight, magnified,
 * and taken out of it with the layout as it was, and resetting the layout brings the cards back in their order.
 *
 * @param page the puppeteer page
 */
async function verifyHome(page) {
    await cas.separator();
    await page.waitForFunction(() => PalantirPages.active === Tabs.HOME.index
        && $("#homeGrid > [data-home-widget='status']").length === 1, {timeout: 30000});
    const home = await page.evaluate(() => ({
        widgets: $("#homeGrid > [data-home-widget]").map((index, element) => element.dataset.homeWidget).get(),
        status: $("#homeGrid .palantir-home__status-title").text(),
        version: PalantirHome.summary.sections.server.version
    }));
    await cas.logg(`Home opens first with ${home.widgets.join(", ")}; ${home.status}; CAS ${home.version}`);
    assert(home.widgets.includes("health"));
    assert(home.widgets.includes("resources"));
    assert(home.widgets.includes("endpoints"));
    await page.waitForFunction(() => Chart.getChart(document.getElementById("homeHealthChart")) !== undefined, {timeout: 10000});
    const slowest = await page.evaluate(() => $("#homeGrid [data-home-widget='endpoints'] tbody tr").length);
    await cas.logg(`Slowest endpoints listed on Home: ${slowest}`);

    await page.click("#homeGrid [data-home-for='resources'][data-home-action='hide']");
    await page.waitForFunction(() => $("#homeGrid > [data-home-widget='resources']").length === 0
        && JSON.parse(localStorage.getItem("PalantirHomeLayout")).hidden.includes("resources"), {timeout: 10000});
    await page.click("#homeCustomize");
    await page.waitForSelector("#homeCustomizeMenu [data-home-action='show'][data-home-for='resources']", {visible: true, timeout: 10000});
    await page.click("#homeCustomizeMenu [data-home-action='show'][data-home-for='resources']");
    await page.waitForFunction(() => $("#homeGrid > [data-home-widget='resources']").length === 1, {timeout: 10000});
    await cas.logg("A Home card can be hidden and shown again");

    await page.click("#homeGrid [data-home-for='resources'][data-home-action='earlier']");
    await page.waitForFunction(() => {
        const order = $("#homeGrid > [data-home-widget]").map((index, element) => element.dataset.homeWidget).get();
        const stored = JSON.parse(localStorage.getItem("PalantirHomeLayout")).order;
        return order.indexOf("resources") < order.indexOf("health") && stored.indexOf("resources") < stored.indexOf("health");
    }, {timeout: 10000});
    const before = await page.evaluate(() => ({
        order: $("#homeGrid > [data-home-widget]").map((index, element) => element.dataset.homeWidget).get(),
        layout: localStorage.getItem("PalantirHomeLayout"),
        title: $("#homeGrid > [data-home-widget='health'] h3")[0].getBoundingClientRect().height,
        ticks: PalantirHome.healthChart?.scales?.y?.options?.ticks?.font?.size ?? null
    }));
    await page.click("#homeGrid [data-home-for='health'][data-home-action='spotlight']");
    await page.waitForFunction(() => $("#homeGrid").hasClass("is-spotlight")
        && $("#homeGrid > [data-home-widget]:visible").length === 1
        && $("#homeGrid > [data-home-widget='health']").is(":visible"), {timeout: 10000});
    const spotlit = await page.evaluate(() => {
        const card = $("#homeGrid > [data-home-widget='health']");
        return {
            width: Math.round(card.outerWidth()),
            grid: Math.round($("#homeGrid").width()),
            pressed: card.find("[data-home-action='spotlight']").attr("aria-pressed"),
            layout: localStorage.getItem("PalantirHomeLayout"),
            title: card.find("h3")[0].getBoundingClientRect().height,
            ticks: PalantirHome.healthChart?.scales?.y?.options?.ticks?.font?.size ?? null,
            zoom: Number.parseFloat(getComputedStyle(document.documentElement).getPropertyValue("--palantir-spotlight-zoom"))
        };
    });
    await cas.log(`Home card in the spotlight: ${JSON.stringify(spotlit)}`);
    assert(spotlit.pressed === "true" && spotlit.width >= spotlit.grid - 2 && spotlit.layout === before.layout);
    assert(spotlit.zoom <= 1 || spotlit.title > before.title * 1.1, `The card in the spotlight is magnified: ${before.title} to ${spotlit.title}`);
    assert(spotlit.zoom <= 1 || spotlit.ticks === null || spotlit.ticks > (before.ticks ?? 12));
    await cas.screenshot(page);
    await page.keyboard.press("Escape");
    await page.waitForFunction(() => !$("#homeGrid").hasClass("is-spotlight"), {timeout: 10000});
    const restored = await page.evaluate(() => $("#homeGrid > [data-home-widget='health'] h3")[0].getBoundingClientRect().height);
    assert(Math.abs(restored - before.title) < 1, `The card is back to its size: ${restored} for ${before.title}`);
    await page.click("#homeGrid [data-home-for='health'][data-home-action='spotlight']");
    await page.waitForFunction(() => $("#homeGrid").hasClass("is-spotlight"), {timeout: 10000});
    await page.click("#homeGrid [data-home-for='health'][data-home-action='spotlight']");
    await page.waitForFunction((order) => !$("#homeGrid").hasClass("is-spotlight")
        && JSON.stringify($("#homeGrid > [data-home-widget]:visible").map((index, element) => element.dataset.homeWidget).get())
            === JSON.stringify(order), {timeout: 10000}, before.order);
    await cas.logg("A Home card can be put in the spotlight and taken out of it, with the layout as it was");

    await page.click("#homeCustomize");
    await page.click("#homeCustomizeMenu [data-home-action='reset']");
    await page.waitForFunction(() => localStorage.getItem("PalantirHomeLayout") === null
        && $("#homeGrid > [data-home-widget]").first().data("homeWidget") === "status", {timeout: 10000});

    assert(await page.$("#homeGrid .palantir-home__widget-head button:not(.palantir-home__title-link):not([data-home-action])") === null);
    await page.click("#homeGrid [data-home-widget='types'] h3 .palantir-home__title-link");
    await page.waitForFunction(() => PalantirPages.active === Tabs.APPLICATIONS.index, {timeout: 30000});
}

/**
 * Assert the applications tab loaded and drew the service registry, and that its toolbar works.
 *
 * The row count is reported rather than asserted: the registry this scenario starts from is not
 * fixed, and only a table that never became a DataTable is a fault. The editor and wizard entries
 * live inside the New menu rather than the toolbar, so the menu is opened to reach them.
 *
 * @param page the puppeteer page
 */
async function verifyRegisteredServices(page) {
    await cas.separator();
    await page.waitForFunction(() => $.fn.dataTable.isDataTable("#applicationsTable"), {timeout: 30000});
    const count = await page.evaluate(() => $("#applicationsTable").DataTable().data().count());
    await cas.logg(`Applications table drew ${count} registered services`);

    for (const button of ["newService", "importService", "exportAll", "reloadAll"]) {
        await cas.assertVisibility(page, `#${button}`);
    }

    const views = await page.evaluate(() => ({
        cards: $("#applicationsCards .palantir-application-card").length,
        rows: $("#applicationsTable").DataTable().rows({search: "applied", page: "current"}).count()
    }));
    await cas.logg(`Card view shows ${views.cards} cards for ${views.rows} rows on the table's page`);
    assert(views.cards === views.rows);

    await page.waitForFunction(() => /every minute|^No /.test($("#topApplicationsChartStatus").text()), {timeout: 30000});
    const top = await page.evaluate(() => ({
        status: $("#topApplicationsChartStatus").text(),
        names: PalantirApplicationCharts.topApplicationsChart.data.labels,
        shown: $("#topApplicationsChart").is(":visible"),
        last: $("#applications-tab > *").filter(":visible").last().find("#topApplicationsChart").length === 1
    }));
    await cas.logg(`Top applications: ${top.status} ${top.names.join(", ")}; shown: ${top.shown}`);
    assert(top.shown === top.names.length > 0, "The top applications chart is shown only when it has data");
    assert(!top.shown || top.last, "The top applications chart is the last thing on the applications page");
    const openable = await page.$("#topApplicationsList [data-top-application]:not(.is-gone)");
    if (top.shown && openable !== null) {
        await openable.click();
        await page.waitForFunction(() => $("#applicationDetail").is(":visible") && /^#applications\/\d+$/.test(location.hash), {timeout: 30000});
        await cas.logg(`A top application opens on its own page: ${await page.evaluate(() => $("#applicationDetailName").text())}`);
        await page.click("#applicationDetailBack");
        await page.waitForFunction(() => $("#applicationDetail").is(":hidden"), {timeout: 15000});
    }
    await verifyApplicationTypeFilter(page);

    if (count > 0) {
        await page.waitForFunction(() => $("#servicesChartTitle").closest(".palantir-chart-card").is(":visible"), {timeout: 10000});
        await page.evaluate(() => $("[data-palantir-magnify=servicesChart]").trigger("click"));
        await page.waitForFunction(() => {
            const canvas = document.querySelector(".palantir-magnifier canvas");
            return canvas !== null && Chart.getChart(canvas) !== undefined && canvas.getBoundingClientRect().width > 400;
        }, {timeout: 10000});
        await cas.logg("The applications chart opens magnified");
        await page.evaluate(() => $(".palantir-magnifier").dialog("close"));
    }

    await cas.click(page, "#newService");
    await page.waitForFunction(() => $("#newServicePlain").is(":visible")
        && $("#newServiceWizard").is(":visible"), {timeout: 15000});
    await cas.logg("New application menu offers both the editor and the wizard");
}

/**
 * Choose a type in the applications type filter and check that the table and the cards keep only applications of
 * that type, as many as the filter counts, then show all of them again. The filter is hidden while the registry
 * holds a single type, which is only reported.
 *
 * @param page the puppeteer page
 */
async function verifyApplicationTypeFilter(page) {
    const filter = await page.evaluate(() => ({
        visible: $("#applicationsTypeFilter").is(":visible"),
        types: $("#applicationsTypeFilter button[data-application-type]").map(function () {
            return {type: String($(this).data("application-type")), count: Number($(this).find(".palantir-type-filter__count").text())};
        }).get()
    }));
    if (!filter.visible) {
        await cas.logg(`Type filter is hidden for ${filter.types.length - 1} application type(s)`);
        return;
    }
    const chosen = filter.types.find((entry) => entry.type !== "all");
    await cas.click(page, `#applicationsTypeFilter button[data-application-type="${chosen.type}"]`);
    await page.waitForFunction((type) => $(`#applicationsTypeFilter button[data-application-type="${type}"]`).attr("aria-pressed") === "true",
        {timeout: 10000}, chosen.type);
    const shown = await page.evaluate(() => ({
        rows: $("#applicationsTable").DataTable().rows({search: "applied"}).count(),
        badges: $("#applicationsCards .palantir-application-card .palantir-protocol-badge").map(function () {
            return [...this.classList].find((name) => name.startsWith("is-"));
        }).get()
    }));
    await cas.logg(`Type ${chosen.type} shows ${shown.rows} applications and ${shown.badges.length} cards`);
    assert(shown.rows === chosen.count);
    assert(shown.badges.every((badge) => badge === `is-${chosen.type}`));
    await cas.click(page, "#applicationsTypeFilter button[data-application-type=\"all\"]");
    await page.waitForFunction((total) => $("#applicationsTable").DataTable().rows({search: "applied"}).count() === total,
        {timeout: 10000}, filter.types.find((entry) => entry.type === "all").count);
    await cas.logg("Type filter shows all applications again");
}

/**
 * Switch the theme from the navigation bar and back, and check that each choice is applied and remembered.
 *
 * @param page the puppeteer page
 */
async function verifyTheme(page) {
    await cas.separator();
    const readTheme = () => page.evaluate(() => {
        const chart = Object.values(Chart.instances ?? {}).find((instance) => instance.scales?.y?.getLabelItems?.().length > 0);
        const label = chart?.scales.y.getLabelItems()[0];
        return {
            theme: document.documentElement.getAttribute("data-theme"),
            stored: localStorage.getItem("PalantirTheme"),
            label: label ? String(label.options?.color ?? label.color) : null,
            text: getComputedStyle(document.documentElement).getPropertyValue("--palantir-text-muted").trim()
        };
    });
    const initial = await readTheme();
    await cas.click(page, "#palantirThemeToggle");
    const switched = await readTheme();
    await cas.logg(`Theme switched from ${initial.theme} to ${switched.theme}`);
    assert(switched.theme !== initial.theme);
    assert(switched.stored === switched.theme);
    await cas.log(`Chart labels follow the theme at once: ${initial.label} to ${switched.label}`);
    assert(switched.label === null || switched.label === switched.text, `Chart labels are ${switched.label}, not ${switched.text}`);
    await cas.click(page, "#palantirThemeToggle");
    const restored = await readTheme();
    assert(restored.theme === initial.theme);
    assert(restored.stored === initial.theme);
}

/**
 * Open a tab and assert that activating it built everything that tab owns.
 *
 * This is the check that matters for on-demand initialization: the panel has to become visible, its
 * jQuery UI tab set has to become a real widget, and every data table the tab's initializer creates
 * has to exist. A tab whose rail entry is hidden is not enabled in this deployment and is skipped.
 *
 * @param page the puppeteer page
 * @param tab an entry of TABS
 * @returns {Promise<boolean>} true when the tab was present and verified
 */
async function verifyTab(page, tab) {
    const visible = await page.evaluate((button) => $(button).is(":visible"), tab.button);
    if (!visible) {
        await cas.logy(`Tab ${tab.label} is not enabled in this deployment; skipping`);
        return false;
    }

    await page.evaluate((button) => $(button).trigger("click"), tab.button);
    await page.waitForFunction((index) => {
        const panel = document.querySelector(`#attribute-tab-${index}`);
        return panel !== null && !panel.classList.contains("d-none");
    }, {timeout: 30000}, tab.index);

    await page.waitForFunction((entry) => {
        const tabsReady = entry.tabs === null || $(`#${entry.tabs}`).data("ui-tabs") !== undefined;
        return tabsReady && entry.tables
            .map((table) => typeof table === "string" ? {id: table} : table)
            .filter((table) => !table.requires || CasActuatorEndpoints[table.requires]())
            .every((table) => $.fn.dataTable.isDataTable(`#${table.id}`));
    }, {timeout: 60000}, tab);

    await cas.logg(`Tab ${tab.label} initialized`);
    return true;
}

/**
 * Walk every tab on the rail, then return to Applications.
 *
 * @param page the puppeteer page
 */
async function verifyTabs(page) {
    await cas.separator();
    let verified = 0;
    for (const tab of TABS) {
        if (await verifyTab(page, tab)) {
            verified += 1;
        }
    }
    await cas.logg(`Verified ${verified} dashboard tabs`);
    assert(verified >= 2);
    await page.evaluate(() => $("#applicationsTabButton").trigger("click"));
    await cas.screenshot(page);
}

/**
 * Pages and applications have links: showing a page puts its key in the address, Back and Forward move between pages,
 * and opening a link shows the page, or reveals the application, it names. The page shown last is remembered by key.
 *
 * @param page the puppeteer page
 */
async function verifyLinks(page) {
    await cas.separator();
    const available = await page.evaluate(() => ["system", "applications"].every((key) => PalantirPages.available(Tabs.byKey(key))));
    if (!available) {
        await cas.logy("The System or Applications page is not offered; skipping the links");
        return;
    }
    await page.evaluate(() => PalantirPages.open(Tabs.SYSTEM));
    await page.waitForFunction(() => PalantirLinks.parse(location.hash).tab === Tabs.SYSTEM && PalantirPages.active === Tabs.SYSTEM.index, {timeout: 10000});
    await page.evaluate(() => PalantirPages.open(Tabs.APPLICATIONS));
    await page.waitForFunction(() => location.hash === "#applications" && PalantirPages.active === Tabs.APPLICATIONS.index, {timeout: 10000});
    const remembered = await page.evaluate(() => localStorage.getItem("PalantirSelectedTab"));
    assert(remembered === "applications", `The page shown last is remembered as ${remembered}`);
    await page.goBack();
    await page.waitForFunction(() => PalantirLinks.parse(location.hash).tab === Tabs.SYSTEM && PalantirPages.active === Tabs.SYSTEM.index, {timeout: 10000});
    await page.goForward();
    await page.waitForFunction(() => location.hash === "#applications" && PalantirPages.active === Tabs.APPLICATIONS.index, {timeout: 10000});
    await cas.logg("Showing pages puts their links in the address, and Back and Forward move between them");

    const id = await page.evaluate(() => [...registeredServicesById.keys()][0] ?? null);
    if (id === null) {
        await cas.logy("No application to link to; skipping the application link");
        return;
    }
    await cas.goto(page, `${DASHBOARD_URL}#applications/${id}`);
    await waitForDashboard(page);
    await page.waitForFunction((serviceId) => PalantirPages.active === Tabs.APPLICATIONS.index
        && location.hash === `#applications/${serviceId}`
        && $("#applicationsTable").DataTable().rows(".selected").data().toArray().some((row) => String(row.serviceId) === serviceId),
    {timeout: 30000}, id);
    const link = await page.evaluate((serviceId) => PalantirLinks.url(Tabs.APPLICATIONS, serviceId), id);
    assert(link.endsWith(`/palantir/dashboard#applications/${id}`), link);
    await cas.logg(`A link to an application opens Applications with it selected: ${link}`);

    await page.waitForFunction(() => $("#applicationDetail").is(":visible") && $("#applicationsCards").is(":hidden"), {timeout: 10000});
    const detail = await page.evaluate((serviceId) => ({
        name: $("#applicationDetailName").text(),
        expected: registeredServicesById.get(serviceId)?.name ?? `Application ${serviceId}`,
        pattern: $("#applicationDetailDefinition dd code").first().text(),
        expectedPattern: registeredServicesById.get(serviceId)?.serviceId ?? "",
        actions: $("#applicationDetailActions [data-application-detail-action]").toArray().map((button) => button.dataset.applicationDetailAction),
        access: $("#applicationDetailAccess li").length,
        sections: $("#applicationDetailAccess .palantir-application-detail__section > h4").map(function () {
            return this.firstChild?.textContent ?? "";
        }).get(),
        copy: $("#applicationDetailDefinition [data-application-detail-copy]").first().attr("data-application-detail-copy")
    }), id);
    await cas.log(`Application detail: ${JSON.stringify(detail)}`);
    assert(detail.name === detail.expected && detail.pattern === detail.expectedPattern);
    assert(detail.actions.includes("editWizard") && detail.actions.includes("copyLink") && detail.access > 0);
    assert(detail.sections[0] === "Status" && detail.copy === detail.expectedPattern, `The access card is in sections: ${JSON.stringify(detail)}`);
    const focusedApplication = () => page.evaluate(() => {
        const active = document.activeElement;
        const card = active?.closest(".palantir-application-card");
        const row = active?.closest("#applicationsTable tbody tr");
        return card ? card.dataset.serviceId : row ? String($("#applicationsTable").DataTable().row(row).data()?.serviceId) : null;
    });
    await page.click("#applicationDetailBack");
    await page.waitForFunction(() => $("#applicationDetail").is(":hidden") && location.hash === "#applications", {timeout: 10000});
    const returned = await focusedApplication();
    assert(returned === id, `Leaving an application's page puts the focus back on its card: ${returned}`);
    await page.goBack();
    await page.waitForFunction((serviceId) => location.hash === `#applications/${serviceId}` && $("#applicationDetail").is(":visible"),
        {timeout: 10000}, id);
    await page.goForward();
    await page.waitForFunction(() => $("#applicationDetail").is(":hidden") && location.hash === "#applications", {timeout: 10000});
    await cas.sleep(500);
    const forward = await focusedApplication();
    assert(forward === id, `Going Forward to the list puts the focus back on the application's card: ${forward}`);
    await page.goBack();
    await page.waitForFunction((serviceId) => location.hash === `#applications/${serviceId}` && $("#applicationDetail").is(":visible"),
        {timeout: 10000}, id);
    await page.evaluate(() => PalantirPages.open(Tabs.SYSTEM));
    await page.waitForFunction(() => PalantirPages.active === Tabs.SYSTEM.index, {timeout: 10000});
    await page.evaluate(() => PalantirPages.open(Tabs.APPLICATIONS));
    await page.waitForFunction(() => PalantirPages.active === Tabs.APPLICATIONS.index && $("#applicationDetail").is(":hidden")
        && location.hash === "#applications", {timeout: 10000});
    await cas.logg("An application opens on its own page; the breadcrumb, Back and the rail move between it and the list");
    const facts = await page.evaluate(() => {
        const policy = (name, fields = {}) => ({"@class": `org.apereo.cas.services.${name}RegisteredServiceSingleSignOnParticipationPolicy`, ...fields});
        const participation = (singleSignOnParticipationPolicy, ssoEnabled = true) => PalantirApplicationDetail.singleSignOn({
            accessStrategy: {"@class": "org.apereo.cas.services.DefaultRegisteredServiceAccessStrategy", ssoEnabled}, singleSignOnParticipationPolicy
        });
        const sso = (operator, ...strategies) => PalantirApplicationAccess.singleSignOn({
            "@class": "org.apereo.cas.services.ChainingRegisteredServiceAccessStrategy", operator,
            strategies: ["java.util.ArrayList", strategies.map((ssoEnabled) => ({
                "@class": "org.apereo.cas.services.DefaultRegisteredServiceAccessStrategy", ssoEnabled}))]
        });
        return {
            andDenied: sso("AND", true, false),
            orAllowed: sso("OR", true, false),
            mapped: PalantirApplicationDetail.attributeMappings({"@class": "java.util.TreeMap", cn: "commonName", mail: ["java.util.ArrayList", ["mail"]]}),
            changed: PalantirApplicationDetail.changed({name: "a"}, {name: "a", theme: "staff"}),
            none: participation(undefined).tag,
            never: participation(policy("Never")).tag,
            strategyOff: participation(policy("AuthenticationDate", {timeValue: 30, timeUnit: "MINUTES"}), false).tag,
            dated: participation(policy("AuthenticationDate", {timeValue: 30, timeUnit: "MINUTES"})),
            chained: participation(policy("Chaining", {policies: ["java.util.ArrayList", [policy("Default"), policy("Groovy")]]})).tag,
            rules: PalantirApplicationDetail.attributeRules({
                "@class": "org.apereo.cas.services.ChainingRegisteredServiceAccessStrategy", operator: "OR",
                strategies: ["java.util.ArrayList", [
                    {"@class": "org.apereo.cas.services.DefaultRegisteredServiceAccessStrategy",
                        requiredAttributes: {"@class": "java.util.HashMap", memberOf: ["java.util.HashSet", ["staff"]]}},
                    {"@class": "org.apereo.cas.services.ChainingRegisteredServiceAccessStrategy", strategies: ["java.util.ArrayList", [
                        {"@class": "org.apereo.cas.services.DefaultRegisteredServiceAccessStrategy", requireAllAttributes: false,
                            requiredAttributes: {"@class": "java.util.HashMap", cn: ["java.util.HashSet", ["casuser"]], mail: []},
                            rejectedAttributes: {"@class": "java.util.HashMap", locked: ["java.util.HashSet", ["true"]]}}]]}]]
            }).map((rule) => ({label: rule.label, required: rule.required.map((entry) => entry.name), rejected: rule.rejected.length, all: rule.all}))
        };
    });
    await cas.log(`Application page facts: ${JSON.stringify(facts)}`);
    assert(facts.andDenied === false && facts.orAllowed === true);
    assert(JSON.stringify(facts.mapped) === JSON.stringify([{name: "cn", as: ["commonName"]}, {name: "mail", as: []}]) && JSON.stringify(facts.changed) === JSON.stringify(["theme"]));
    assert(facts.none === "Single Sign-On Allowed" && facts.never === "Single Sign-On Off" && facts.strategyOff === "Single Sign-On Off");
    assert(facts.dated.tag === "Single Sign-On Conditional" && facts.dated.line.includes("less than 30 minutes old"));
    assert(facts.chained === "Single Sign-On Decided by Script", "A chain of participation policies counts its script");
    assert(JSON.stringify(facts.rules) === JSON.stringify([
        {label: "Strategy 1 · Default", required: ["memberOf"], rejected: 0, all: true},
        {label: "Strategy 2 · Chaining: All Must Allow › Strategy 1 · Default", required: ["cn", "mail"], rejected: 1, all: false}
    ]), `Chained access strategies show each member's attribute rules: ${JSON.stringify(facts.rules)}`);
    const raced = await page.evaluate(async (serviceId) => {
        const opening = openTopApplication(serviceId);
        PalantirPages.open(Tabs.SYSTEM);
        await opening;
        return {tab: PalantirPages.active, hash: location.hash, page: PalantirLinks.parse(location.hash).tab?.key};
    }, id);
    assert(raced.tab === 1 && raced.page === "system", `Moving on while an application is read keeps the newer page: ${JSON.stringify(raced)}`);
    await cas.goto(page, `${DASHBOARD_URL}#applications/${id}`);
    await waitForDashboard(page);
    await page.waitForFunction(() => $("#applicationDetail").is(":visible"), {timeout: 30000});
    const shown = await page.evaluate(async () => {
        await PalantirScripts.load("palette");
        return {
            checkHidden: $("#applicationDetailAccessCheck").prop("hidden"),
            checkOffered: Boolean(CasActuatorEndpoints.serviceAccess()),
            tabsHidden: PalantirCommandPalette.isHidden("#applications-tabs")
        };
    });
    assert(shown.checkHidden === !shown.checkOffered, `Check Access for a User shows when access can be checked: ${JSON.stringify(shown)}`);
    assert(shown.tabsHidden === false, "The command palette still offers the Applications page's tabs while an application page shows");

    const cancelled = await page.evaluate(() => {
        const banners = [];
        const banner = window.displayBanner;
        window.displayBanner = (message) => banners.push(String(message?.message ?? message));
        return Promise.all([navigateToApplication("987654321987"), PalantirLinks.follow("#applications")])
            .finally(() => {
                window.displayBanner = banner;
            })
            .then(() => ({banners, detail: $("#applicationDetail").is(":visible"), selected: $("#applicationsTable").DataTable().rows(".selected").count()
                + $("#applicationsCards .palantir-application-card.is-selected").length}));
    });
    assert(cancelled.banners.length === 0, `Going back to Applications stops the application still on its way: ${JSON.stringify(cancelled)}`);
    assert(cancelled.selected === 0 && !cancelled.detail, `Going back to Applications shows the list, with no application selected: ${JSON.stringify(cancelled)}`);
    await cas.logg("Following a link to Applications stops an application that was still being looked for");

    await verifyPanelLinks(page);

    await cas.goto(page, `${DASHBOARD_URL}#system`);
    await waitForDashboard(page);
    await page.waitForFunction(() => PalantirPages.active === Tabs.SYSTEM.index, {timeout: 30000});
    await page.evaluate(() => PalantirPages.open(Tabs.APPLICATIONS));
    await page.waitForFunction(() => PalantirPages.active === Tabs.APPLICATIONS.index, {timeout: 10000});
}

/**
 * A link can name a panel of a page, one name for each row of tabs on the way to it, and switching panels keeps the
 * page's link up to date, leaving out the first tab of a row, which the page shows anyway.
 *
 * @param page the puppeteer page
 */
async function verifyPanelLinks(page) {
    const parsed = await page.evaluate(() => ({
        application: PalantirLinks.parse("#applications/42").detail,
        metrics: PalantirLinks.parse("#system/metrics").panels.length,
        unknown: PalantirLinks.parse("#system/nothing-here")
    }));
    assert(parsed.application === "42" && parsed.metrics === 1 && parsed.unknown.panels.length === 0 && parsed.unknown.detail === null,
        `Links name panels or details: ${JSON.stringify(parsed)}`);

    await page.evaluate(() => {
        location.hash = "#system/metrics";
    });
    await page.waitForFunction(() => PalantirPages.active === Tabs.SYSTEM.index && $("#systemmetrics-tab").is(":visible")
        && location.hash === "#system/metrics", {timeout: 10000});
    await page.evaluate(() => PalantirPages.open(Tabs.APPLICATIONS));
    await page.waitForFunction(() => PalantirPages.active === Tabs.APPLICATIONS.index, {timeout: 10000});
    await page.evaluate(() => PalantirPages.open(Tabs.SYSTEM));
    await page.waitForFunction(() => $("#systemmetrics-tab").is(":visible") && location.hash === "#system/metrics", {timeout: 10000});
    await page.evaluate(() => {
        location.hash = "#system";
    });
    await page.waitForFunction(() => $("#systeminfo-tab").is(":visible") && location.hash === "#system", {timeout: 10000});
    const switched = await page.evaluate(() => {
        const length = history.length;
        $("#system-tabs").tabs("option", "active", $("#system-tabs > ul > li").index($("#prometheusmetricstab").closest("li")));
        const prometheus = location.hash;
        $("#system-tabs").tabs("option", "active", 0);
        return {prometheus, first: location.hash, added: history.length - length};
    });
    await cas.log(`Panel links: ${JSON.stringify(switched)}`);
    assert(switched.prometheus === "#system/prometheus" && switched.first === "#system" && switched.added === 0);
    await cas.logg("A link lands on a panel of a page, and switching panels keeps the link up to date");

    const oidc = await page.evaluate(() => PalantirPages.available(Tabs.PROTOCOLS));
    if (!oidc) {
        await cas.logy("The Protocols page is not offered; skipping the link to the discovery profile");
        return;
    }
    await cas.goto(page, `${DASHBOARD_URL}#protocols/oidc/discovery`);
    await waitForDashboard(page);
    await page.waitForFunction(() => PalantirPages.active === Tabs.PROTOCOLS.index, {timeout: 30000});
    const offered = await page.evaluate(() => $("#oidcprotocol").closest("li").is(":visible"));
    if (!offered) {
        await cas.logy("OpenID Connect is not offered; skipping the link to the discovery profile");
        return;
    }
    await page.waitForFunction(() => $("#oidcdiscovery-tab").is(":visible") && location.hash === "#protocols/oidc/discovery", {timeout: 30000});
    await cas.logg("A link to the OpenID Connect discovery profile opens it");
}

/**
 * Download the thread dump from the Tasks page: Palantir asks CAS for the thread dump as text, the way the JVM prints
 * one, and saves it.
 *
 * @param page the puppeteer page
 */
async function verifyThreadDumpDownload(page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.threadDump()))) {
        await cas.logy("The thread dump endpoint is not available; skipping");
        return;
    }
    await page.evaluate(() => PalantirLinks.follow("#tasks/thread-dump"));
    await page.waitForSelector("#downloadThreadDumpButton", {visible: true, timeout: 30000});
    const [response] = await Promise.all([
        page.waitForResponse((answer) => /\/threaddump$/i.test(answer.url()) && answer.request().headers().accept === "text/plain", {timeout: 30000}),
        page.click("#downloadThreadDumpButton")
    ]);
    const text = await response.text();
    assert(response.status() === 200 && /text\/plain/.test(response.headers()["content-type"] ?? ""), `Thread dump answered ${response.status()}`);
    assert(text.includes("java.lang.Thread.State"), "The thread dump is the text the JVM prints");
    await cas.logg(`The thread dump downloads as text, ${text.length} characters`);
}

/**
 * Read only what is new: the log file is read from its end with a range request, polled tables are drawn again only
 * when their rows changed, CAS events are read from the newest one shown, and highlighting skips the log panes. The
 * log file is this script, which does not change, so it is read once.
 *
 * @param page the puppeteer page
 */
async function verifyReadingOnlyWhatIsNew(page) {
    await cas.separator();
    const drawn = await page.evaluate(() => {
        const element = $("<table><thead><tr><th>A</th></tr></thead><tbody></tbody></table>").appendTo("body");
        const table = element.DataTable({columns: [{data: "a"}]});
        const results = [
            replacePalantirTableRows(table, [{a: "1"}, {a: "2"}]),
            replacePalantirTableRows(table, [{a: "1"}, {a: "2"}]),
            replacePalantirTableRows(table, [{a: "1"}, {a: "3"}])
        ];
        table.row(0).remove().draw();
        results.push(replacePalantirTableRows(table, [{a: "1"}, {a: "3"}]));
        table.destroy();
        element.remove();
        return results;
    });
    assert(JSON.stringify(drawn) === JSON.stringify([true, false, true, true]), `Tables are drawn only when their rows change: ${drawn}`);
    await cas.logg("A polled table is drawn again only when its rows changed, or when it was changed since");

    if (await page.evaluate(() => Boolean(CasActuatorEndpoints.events()))) {
        const events = await page.evaluate(async () => {
            await PalantirScripts.load("logging");
            const reader = new PalantirCasEvents();
            const first = reader.query();
            const shown = reader.merge([{id: 1, creationTime: "2026-12-08T10:00:00Z", properties: {timestamp: String(Date.parse("2026-12-08T10:00:00Z"))}}]);
            const again = reader.merge([{id: 1, creationTime: "2026-12-08T10:00:00Z", properties: {timestamp: String(Date.parse("2026-12-08T10:00:00Z"))}}]);
            return {first, shown: shown.length, again: again.length, next: reader.query()};
        });
        assert(events.first.since === undefined && events.shown === 1 && events.again === 1
            && events.next.since === "2026-12-08T09:59:00.000Z", `CAS events are read from the newest one shown: ${JSON.stringify(events)}`);
        await cas.logg(`CAS events are read from the newest one shown: ${JSON.stringify(events.next)}`);
    }

    if (await page.evaluate(() => Boolean(CasActuatorEndpoints.logFile()))) {
        const [response] = await Promise.all([
            page.waitForResponse((answer) => /\/logfile$/i.test(answer.url()) && /^bytes=-\d+$/.test(answer.request().headers().range ?? ""), {timeout: 30000}),
            page.evaluate(() => PalantirLinks.follow("#logging/log-events"))
        ]);
        assert(response.status() === 206, `The log file is read from its end: ${response.status()}`);
        await page.waitForFunction(() => $("#logFileStream").text().includes("verifyReadingOnlyWhatIsNew")
            && $("#logFileStream").hasClass("nohighlight") && $("#logFileStream span").length === 0, {timeout: 30000});
        await cas.logg(`The log file is read from its end (${response.headers()["content-range"]}) and shown as plain text`);
    }
}

/**
 * Panels that are read once say when they were read and offer Refresh; logger levels are labelled and colored by the
 * theme; the log panes stack on a narrow window; removing a table row keeps the keyboard on the table.
 *
 * @param page the puppeteer page
 */
async function verifyReadStatusAndAccessibility(page) {
    await cas.separator();
    if (await page.evaluate(() => Boolean(CasActuatorEndpoints.loggingConfig()))) {
        await page.evaluate(() => PalantirLinks.follow("#logging"));
        await page.waitForFunction(() => $("#logconfiguration-tab .palantir-poll-status[data-read] .palantir-poll-status__text").text().startsWith("Read ")
            && $("#loggersTable select[name=loggerLevelSelect]").length > 0, {timeout: 30000});
        const loggers = await page.evaluate(() => {
            const selects = $("#loggersTable select[name=loggerLevelSelect]").toArray();
            return {
                labelled: selects.every((select) => /^Level of /.test(select.getAttribute("aria-label") ?? "")),
                styled: selects.every((select) => !select.getAttribute("style") && select.classList.contains(`is-${select.value.toLowerCase()}`)),
                refresh: $("#logconfiguration-tab .palantir-poll-status[data-read] .palantir-poll-status__action").text()
            };
        });
        assert(loggers.labelled && loggers.styled && loggers.refresh === "Refresh", `Logger levels are labelled and themed: ${JSON.stringify(loggers)}`);
        await cas.logg("The loggers say when they were read, and each level is labelled and colored by the theme");

        const viewport = page.viewport();
        await page.setViewport({width: 760, height: 900});
        await page.evaluate(() => PalantirLinks.follow("#logging/log-events"));
        const stacked = await page.evaluate(() => getComputedStyle($(".palantir-log-panes")[0]).flexDirection);
        await page.setViewport(viewport);
        assert(stacked === "column", `The log panes stack on a narrow window: ${stacked}`);
        await cas.logg("The log panes stack on a narrow window");
    }

    const focused = await page.evaluate(() => {
        const element = $("<table><thead><tr><th>A</th></tr></thead><tbody></tbody></table>").appendTo("#dashboard");
        const table = element.DataTable({columns: [{data: "a"}], paging: false});
        table.rows.add([{a: "1"}, {a: "2"}, {a: "3"}]).draw();
        element.find("tbody tr").attr("tabindex", "0");
        const second = element.find("tbody tr")[1];
        second.focus();
        removePalantirRows(table.row(second));
        const now = document.activeElement?.textContent;
        table.destroy();
        element.remove();
        return now;
    });
    assert(focused === "3", `The row after a removed one takes the focus: ${focused}`);
    await cas.logg("Removing a row puts the focus on the row that took its place");
}

/**
 * Reset a logger to the level it inherits from the Loggers panel: Palantir sends no level for the logger, and the
 * root logger, which has no parent, offers no reset. Naming a new logger suggests the loggers CAS knows.
 *
 * @param page the puppeteer page
 */
async function verifyLoggerReset(page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.loggers()) && Boolean(CasActuatorEndpoints.loggingConfig()))) {
        await cas.logy("The loggers endpoints are not available; skipping");
        return;
    }
    await page.evaluate(() => PalantirLinks.follow("#logging"));
    const button = "#loggersTable [data-logger-reset]";
    await page.waitForSelector(button, {visible: true, timeout: 30000});
    const root = await page.evaluate(() => $("#loggersTable").DataTable().rows().data().toArray()
        .filter((row) => /data-logger='root'/i.test(String(row[1]))).map((row) => String(row[1]).includes("data-logger-reset")));
    assert(root.every((offered) => !offered), "The root logger offers no reset");
    await page.click("#loggersTable tbody tr:has([data-logger-reset]) td:first-child", {button: "right"});
    await page.waitForSelector(".context-menu-list .context-menu-item", {visible: true, timeout: 10000});
    const menu = await page.evaluate(() => $(".context-menu-list:visible .context-menu-item:not(.context-menu-separator)")
        .toArray().map((item) => item.textContent.trim()));
    assert(["Copy Logger Name", "Use the Inherited Level"].every((label) => menu.includes(label)), `Logger menu: ${menu.join(", ")}`);
    await page.keyboard.press("Escape");
    await page.waitForFunction(() => $(".context-menu-list:visible").length === 0, {timeout: 10000});
    const logger = await page.$eval(button, (element) => element.dataset.loggerReset);
    const [response] = await Promise.all([
        page.waitForResponse((answer) => answer.request().method() === "POST"
            && answer.url().endsWith(`/loggers/${encodeURIComponent(logger)}`), {timeout: 30000}),
        page.click(button)
    ]);
    assert(response.ok(), `Resetting ${logger} answered ${response.status()}`);
    assert(JSON.parse(response.request().postData()).configuredLevel === null);
    await cas.logg(`${logger} is reset to the level it inherits`);

    await page.$eval("#newLoggerButton", (element) => element.click());
    await page.waitForSelector(".swal2-input", {visible: true, timeout: 10000});
    await page.type(".swal2-input", "org.apereo.cas.web");
    await page.waitForSelector(".swal2-popup .ui-autocomplete .palantir-suggestion", {visible: true, timeout: 10000});
    const suggested = await page.$$eval(".swal2-popup .ui-autocomplete .palantir-suggestion code", (codes) => codes.map((code) => code.textContent));
    assert(suggested.length > 0 && suggested.every((name) => name.toLowerCase().includes("org.apereo.cas.web")), suggested.join(", "));
    await cas.logg(`A new logger's name suggests ${suggested.length} loggers CAS knows, such as ${suggested[0]}`);
    await page.evaluate(() => $(Swal.getInput()).autocomplete("close"));
    await page.waitForSelector(".swal2-popup .ui-autocomplete", {hidden: true, timeout: 10000});
    await page.click(".swal2-deny");
    await page.waitForFunction(() => !Swal.isVisible(), {timeout: 10000});

    const created = "org.apereo.cas.palantir.created";
    await page.$eval("#newLoggerButton", (element) => element.click());
    await page.waitForSelector(".swal2-input", {visible: true, timeout: 10000});
    await page.type(".swal2-input", created);
    await page.evaluate(() => $(Swal.getInput()).autocomplete("close"));
    await page.select("#newLoggerLevel", "TRACE");
    const [creation] = await Promise.all([
        page.waitForResponse((answer) => answer.request().method() === "POST"
            && answer.url().endsWith(`/loggers/${created}`), {timeout: 30000}),
        page.click(".swal2-confirm")
    ]);
    assert(creation.ok() && JSON.parse(creation.request().postData()).configuredLevel === "TRACE",
        `Creating ${created} answered ${creation.status()}`);
    const configured = await page.evaluate(async (name) => (await $.get(`${CasActuatorEndpoints.loggers()}/${name}`)).configuredLevel, created);
    assert(configured === "TRACE", `CAS sets the new logger's level at once: ${configured}`);
    await page.waitForFunction((name) => $("#loggersTable").DataTable().rows({search: "applied"}).data().toArray()
        .some((row) => String(row[0]).includes(name)), {timeout: 15000}, created);
    await cas.logg(`${created} is created in CAS at TRACE and listed`);
    await page.evaluate((name) => $.ajax({url: `${CasActuatorEndpoints.loggers()}/${name}`, type: "POST",
        contentType: "application/json", data: JSON.stringify({configuredLevel: null})}), created);
    await page.evaluate(() => $("#loggersTable").DataTable().search("").draw());
}

/**
 * The OpenID Connect discovery profile shows its issuer, endpoints, scopes, claims and the rest at a glance, and the
 * whole document as JSON.
 *
 * @param page the puppeteer page
 */
async function verifyOidcDiscovery(page) {
    await cas.separator();
    await page.evaluate(async () => {
        PalantirPages.open(Tabs.PROTOCOLS);
        await initializeDashboardTab(Tabs.PROTOCOLS);
        $("#protocols-tabs").tabs("option", "active", $("#protocols-tabs > ul > li").index($("#oidcprotocol").parent()));
        $("#oidc-inner-tabs").tabs("option", "active", $("#oidc-inner-tabs > ul > li").index($("#oidcdiscovery").parent()));
    });
    await page.waitForFunction(() => $("#oidcDiscoveryCards").is(":visible"), {timeout: 30000});
    const profile = await page.evaluate(async () => {
        const published = await $.get(`${PalantirDashboardConfiguration.casServerPrefix()}/oidc/.well-known/openid-configuration`);
        const ignored = ["scopes_supported", "claims_supported", "trust_frameworks_supported", "evidence_supported",
            "documents_supported", "documents_validation_methods_supported", "documents_verification_methods_supported",
            "electronic_records_supported", "claims_in_verified_claims_supported", "client_registration_types_supported"];
        return {
            missing: Object.entries(published)
                .filter(([key, value]) => (key.endsWith("_supported") && Array.isArray(value) && value.length > 0) || typeof value === "boolean")
                .map(([key]) => key)
                .filter((key) => !ignored.includes(key))
                .filter((key) => $(`#oidcDiscoveryFlows dt[title="${key}"], #oidcDiscoverySecurity dt[title="${key}"], #oidcDiscoveryFeatures li[title="${key}"]`).length === 0),
            issuer: $("#oidcDiscoveryEndpoints dt[title=issuer] + dd code").text(),
            endpoints: $("#oidcDiscoveryEndpoints dt").toArray().map((term) => term.title),
            token: $("#oidcDiscoveryEndpoints dt[title=token_endpoint] + dd code").text(),
            scopes: $("#oidcDiscoveryScopes li").toArray().map((item) => item.textContent),
            claims: $("#oidcDiscoveryClaims li").length,
            security: $("#oidcDiscoverySecurity dt").length,
            features: $("#oidcDiscoveryFeatures li").length
        };
    });
    await cas.log(`Discovery profile: ${JSON.stringify(profile)}`);
    assert(profile.issuer === "https://localhost:8443/cas/oidc");
    assert(profile.endpoints.includes("authorization_endpoint") && profile.endpoints.includes("jwks_uri")
        && profile.token.startsWith("https://localhost:8443/cas/oidc/"));
    assert(profile.scopes.includes("openid") && profile.claims > 0 && profile.security > 0 && profile.features > 0);
    assert(profile.missing.length === 0, `Every list and feature of the discovery profile is shown: ${profile.missing.join(", ")}`);
    const credentials = await page.evaluate(() => palantirBasicCredentials("my client", "s3cr:t é"));
    assert(credentials === `Basic ${Buffer.from("my+client:s3cr%3At+%C3%A9").toString("base64")}`,
        `The OIDC tester sends form-encoded client credentials: ${credentials}`);
    await page.click("#oidcOpConfigurationButton");
    await page.waitForFunction(() => $("#oidcOpConfigurationDialog").is(":visible")
        && ace.edit("oidcOpConfigurationDialogEditor").getValue().includes("\"issuer\""), {timeout: 10000});
    await cas.logg("The discovery profile shows its endpoints, scopes, claims and settings, and the whole document as JSON");
    await page.evaluate(() => $("#oidcOpConfigurationDialog").dialog("close"));
}

/**
 * The Federation Keys tab of OpenID Connect lists the keys CAS publishes for OpenID Federation with their state, and
 * rotating them, after confirming, lets the future key start signing while the current key stays published as the
 * previous key; retiring the previous keys moves them to the historical keys.
 *
 * @param page the puppeteer page
 */
async function verifyFederationKeys(page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.oidcFederationJwks()))) {
        await cas.logy("The OpenID Federation keys endpoint is not available; skipping");
        return;
    }
    const keys = () => page.evaluate(() => $("#oidcFederationPublishedKeysTable").DataTable().rows().data().toArray()
        .map((row) => ({kid: row.kid, state: row.state})));
    await page.evaluate(async () => {
        PalantirPages.open(Tabs.PROTOCOLS);
        await initializeDashboardTab(Tabs.PROTOCOLS);
        $("#protocols-tabs").tabs("option", "active", $("#protocols-tabs > ul > li").index($("#oidcprotocol").parent()));
        $("#oidc-inner-tabs").tabs("option", "active", $("#oidc-inner-tabs > ul > li").index($("#oidcfederationkeys").parent()));
    });
    await page.waitForFunction(() => $("#oidcfederationkeys-tab").is(":visible")
        && $("#oidcFederationPublishedKeysTable").DataTable().rows().count() > 0, {timeout: 30000});
    const before = await keys();
    await cas.log(`Published federation keys: ${JSON.stringify(before)}`);
    const future = before.find((key) => key.state === "FUTURE");
    const current = before.find((key) => key.state === "CURRENT");
    assert(current && future, `A current and a future federation key are published: ${JSON.stringify(before)}`);
    await cas.screenshot(page);

    await page.click("#rotateFederationKeysButton");
    await page.waitForFunction(() => Swal.isVisible() && Swal.getTitle()?.textContent === "Rotate the Federation Keys?", {timeout: 10000});
    await page.click(".swal2-confirm");
    await page.waitForFunction((kid) => $("#oidcFederationPublishedKeysTable").DataTable().rows().data().toArray()
        .some((row) => row.kid === kid && row.state === "CURRENT"), {timeout: 30000}, future.kid);
    const rotated = await keys();
    await cas.logg(`Rotated federation keys: ${JSON.stringify(rotated)}`);
    assert(rotated.some((key) => key.kid === current.kid && key.state === "PREVIOUS"));

    await page.click("#retireFederationKeysButton");
    await page.waitForFunction(() => Swal.isVisible() && Swal.getTitle()?.textContent === "Retire the Previous Federation Keys?", {timeout: 10000});
    await page.click(".swal2-confirm");
    await page.waitForFunction((kid) => $("#oidcFederationHistoricalKeysTable").DataTable().rows().data().toArray()
        .some((row) => row.kid === kid), {timeout: 30000}, current.kid);
    const published = await keys();
    assert(published.every((key) => key.state !== "PREVIOUS"), `No previous key is published: ${JSON.stringify(published)}`);
    await cas.logg(`Retired the previous federation key ${current.kid}, now a historical key`);
    await cas.screenshot(page);
}

/**
 * The Entity Configuration tab of OpenID Connect decodes the statement CAS publishes for OpenID Federation: its entity
 * id is the issuer, CAS speaks as an OpenID provider under the authority it names, and the key that signed it is the
 * current federation key.
 *
 * @param page the puppeteer page
 */
async function verifyFederationEntity(page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.oidcFederationJwks()))) {
        await cas.logy("The OpenID Federation keys endpoint is not available; skipping");
        return;
    }
    await page.evaluate(async () => {
        PalantirPages.open(Tabs.PROTOCOLS);
        await initializeDashboardTab(Tabs.PROTOCOLS);
        $("#protocols-tabs").tabs("option", "active", $("#protocols-tabs > ul > li").index($("#oidcprotocol").parent()));
        $("#oidc-inner-tabs").tabs("option", "active", $("#oidc-inner-tabs > ul > li").index($("#oidcfederationentity").parent()));
        await PalantirFederationEntity.read();
    });
    await page.waitForFunction(() => $("#oidcfederationentity-tab").is(":visible")
        && !$("#oidcFederationEntityCards").prop("hidden"), {timeout: 30000});
    const shown = await page.evaluate(async () => {
        const keys = await $.get(CasActuatorEndpoints.oidcFederationJwks());
        const current = Object.entries(keys.states).find(([, state]) => state === "CURRENT")?.[0];
        const facts = Object.fromEntries($("#oidcFederationEntityCards section").first().find("dt").toArray()
            .map((term) => [term.textContent.trim(), $(term).next("dd").text().replace(/\s+/g, " ").trim()]));
        return {facts, current, cards: $("#oidcFederationEntityCards section h4").toArray().map((heading) => heading.textContent.trim())};
    });
    await cas.log(`Entity configuration: ${JSON.stringify(shown)}`);
    assert(shown.facts["Entity ID"] === "https://localhost:8443/cas/oidc", `Entity ID: ${shown.facts["Entity ID"]}`);
    assert(shown.facts.Role === "OpenID Provider");
    assert(shown.facts["Signed With"].startsWith(shown.current) && shown.facts["Signed With"].includes("Current"),
        `Signed with the current key ${shown.current}: ${shown.facts["Signed With"]}`);
    assert(["Authority Hints", "Trust Marks", "Federation Entity", "OpenID Provider"].every((card) => shown.cards.includes(card)), `Cards: ${shown.cards}`);
    const marks = await page.evaluate(() => $("#oidcFederationEntityCards section").toArray()
        .filter((section) => $(section).find("h4").text().trim() === "Trust Marks")
        .flatMap((section) => $(section).find("dt").toArray()
            .map((term) => ({type: term.textContent.trim(), detail: $(term).next("dd").text().replace(/\s+/g, " ").trim()}))));
    await cas.log(`Trust marks: ${JSON.stringify(marks)}`);
    assert(marks.length === 1 && marks[0].type === TRUST_MARK_TYPE, `The configured trust mark is listed by its type: ${JSON.stringify(marks)}`);
    assert(marks[0].detail === "by https://trustanchor · does not expire", `The trust mark names its issuer and has no expiry: ${marks[0].detail}`);
    await cas.logg("The Trust Marks card lists the trust mark CAS publishes, with its issuer");

    await page.click("[data-federation-entity-action=json]");
    await page.waitForFunction(() => $("#oidcFederationEntityDialog").is(":visible")
        && ace.edit("oidcFederationEntityDialogEditor").getValue().includes("\"authority_hints\""), {timeout: 10000});
    await page.evaluate(() => $("#oidcFederationEntityDialog").dialog("close"));

    await page.click("[data-federation-entity-action=token]");
    await page.waitForFunction(() => $("#oidcFederationEntityDialog").is(":visible")
        && $("#oidcFederationEntityDialog").dialog("option", "title") === "Signed Entity Configuration", {timeout: 10000});
    const token = await page.evaluate(() => ({shown: ace.edit("oidcFederationEntityDialogEditor").getValue(), read: PalantirFederationEntity.token}));
    const claims = JSON.parse(Buffer.from(token.shown.split(".")[1] ?? "", "base64url").toString() || "{}");
    assert(token.shown === token.read && claims.iss === "https://localhost:8443/cas/oidc"
        && claims.trust_marks?.[0]?.trust_mark_type === TRUST_MARK_TYPE, "View Token shows the entity configuration as CAS signed it");
    await page.evaluate(() => $("#oidcFederationEntityDialog").dialog("close"));
    await cas.logg("View Token shows the entity configuration as CAS signs it");

    const copied = await page.evaluate(async () => {
        const clipboard = navigator.clipboard;
        const written = [];
        const original = clipboard.writeText;
        clipboard.writeText = async (value) => {
            written.push(value);
        };
        try {
            $("#oidcFederationEntityCards [data-federation-entity-copy][aria-label='Copy Entity ID']").first().trigger("click");
            await new Promise((resolve) => setTimeout(resolve, 500));
        } finally {
            clipboard.writeText = original;
        }
        return written;
    });
    await cas.log(`Copy Entity ID wrote: ${JSON.stringify(copied)}`);
    assert(copied.length === 1 && copied[0] === "https://localhost:8443/cas/oidc", `Copy Entity ID copies the entity id: ${copied}`);
    await cas.logg("The entity configuration is decoded, signed with the current federation key");
    await cas.screenshot(page);
}

/**
 * Revoking the current federation key from the row menu of the published keys, with a reason, publishes it as a revoked
 * historical key with the time and the reason, lets the future key sign, and publishes a new future key; a revoked key
 * offers no revocation again. Revoking reads the entity configuration again, as rotating and retiring do, so the Entity
 * Configuration tab names the new current key as the one that signed it without a reload; reloading confirms it.
 *
 * @param page the puppeteer page
 */
async function verifyFederationKeyRevocation(page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.oidcFederationJwks()))) {
        await cas.logy("The OpenID Federation keys endpoint is not available; skipping");
        return;
    }
    const keys = () => page.evaluate(() => $("#oidcFederationPublishedKeysTable").DataTable().rows().data().toArray()
        .map((row) => ({kid: row.kid, state: row.state})));
    const openInnerTab = (tab) => page.evaluate(async (id) => {
        PalantirPages.open(Tabs.PROTOCOLS);
        await initializeDashboardTab(Tabs.PROTOCOLS);
        $("#protocols-tabs").tabs("option", "active", $("#protocols-tabs > ul > li").index($("#oidcprotocol").parent()));
        $("#oidc-inner-tabs").tabs("option", "active", $("#oidc-inner-tabs > ul > li").index($(`#${id}`).parent()));
    }, tab);
    const signedWith = () => page.evaluate(() => $("#oidcFederationEntityCards section").first().find("dt").toArray()
        .filter((term) => term.textContent.trim() === "Signed With")
        .map((term) => $(term).next("dd").text().replace(/\s+/g, " ").trim())[0] ?? "");

    await openInnerTab("oidcfederationkeys");
    await page.waitForFunction(() => $("#oidcfederationkeys-tab").is(":visible")
        && $("#oidcFederationPublishedKeysTable").DataTable().rows().count() > 0, {timeout: 30000});
    const before = await keys();
    const current = before.find((key) => key.state === "CURRENT");
    const future = before.find((key) => key.state === "FUTURE");
    assert(current && future, `A current and a future federation key are published: ${JSON.stringify(before)}`);

    const row = await page.evaluateHandle((kid) => $("#oidcFederationPublishedKeysTable tbody tr").toArray()
        .find((element) => element.textContent.includes(kid)), current.kid);
    assert(row.asElement() !== null, `The published keys show ${current.kid}`);
    await row.asElement().click({button: "right"});
    await page.waitForSelector(".context-menu-list .context-menu-item", {visible: true, timeout: 10000});
    const menu = await page.evaluate(() => $(".context-menu-list:visible .context-menu-item:visible:not(.context-menu-separator)")
        .toArray().map((item) => item.textContent.trim()));
    assert(["Copy Key ID", "Revoke Key"].every((label) => menu.includes(label)), `Published key menu: ${menu.join(", ")}`);
    await page.locator(".context-menu-list ::-p-text(Revoke Key)").click();
    await page.waitForFunction(() => $(".context-menu-list:visible").length === 0, {timeout: 10000});
    await page.waitForFunction((kid) => Swal.isVisible() && Swal.getTitle()?.textContent === `Revoke Federation Key ${kid}?`
        && Swal.getInput() !== null, {timeout: 10000}, current.kid);
    const reasons = await page.evaluate(() => {
        const input = Swal.getInput();
        const offered = $(input).find("option").toArray().map((option) => option.value);
        input.value = "superseded";
        return offered;
    });
    assert(["compromised", "superseded", "unspecified"].every((reason) => reasons.includes(reason)), `Reasons: ${reasons}`);
    const [response] = await Promise.all([
        page.waitForResponse((answer) => answer.request().method() === "POST"
            && answer.url().includes(`/oidcFederationJwks/revoke/${encodeURIComponent(current.kid)}?reason=superseded`), {timeout: 30000}),
        page.click(".swal2-confirm")
    ]);
    assert(response.ok(), `Revoking ${current.kid} answered ${response.status()}`);
    await page.waitForFunction(() => !Swal.isVisible() && $(".swal2-container").length === 0, {timeout: 10000});

    await page.waitForFunction((kid) => $("#oidcFederationHistoricalKeysTable").DataTable().rows().data().toArray()
        .some((entry) => entry.kid === kid && entry.revokedAt > 0), {timeout: 30000}, current.kid);
    const revoked = await page.evaluate((kid) => {
        const table = $("#oidcFederationHistoricalKeysTable").DataTable();
        const entry = table.rows().data().toArray().find((data) => data.kid === kid);
        table.search(kid).draw();
        const cells = $("#oidcFederationHistoricalKeysTable tbody tr").first().find("td").toArray().map((cell) => cell.textContent.trim());
        table.search("").draw();
        return {revokedAt: entry.revokedAt, reason: entry.reason, cells};
    }, current.kid);
    await cas.log(`Revoked historical key: ${JSON.stringify(revoked)}`);
    assert(Math.abs(revoked.revokedAt - Date.now()) < 5 * 60 * 1000, `The key is revoked now: ${new Date(revoked.revokedAt).toISOString()}`);
    assert(revoked.reason === "superseded" && revoked.cells[4] === "superseded", `The reason is shown: ${JSON.stringify(revoked.cells)}`);
    assert(revoked.cells[3] !== "", `The revocation time is shown: ${JSON.stringify(revoked.cells)}`);

    await page.waitForFunction((kid) => $("#oidcFederationPublishedKeysTable").DataTable().rows().data().toArray()
        .some((entry) => entry.kid === kid && entry.state === "CURRENT"), {timeout: 30000}, future.kid);
    const after = await keys();
    await cas.log(`Published federation keys after revoking ${current.kid}: ${JSON.stringify(after)}`);
    assert(after.every((key) => key.kid !== current.kid), "The revoked key is no longer published");
    assert(after.some((key) => key.state === "FUTURE" && !before.some((known) => known.kid === key.kid)), "A new future key is published");

    const historical = await page.evaluateHandle((kid) => $("#oidcFederationHistoricalKeysTable tbody tr").toArray()
        .find((element) => element.textContent.includes(kid)), current.kid);
    if (historical.asElement() !== null) {
        await historical.asElement().click({button: "right"});
        await page.waitForSelector(".context-menu-list .context-menu-item", {visible: true, timeout: 10000});
        const offered = await page.evaluate(() => $(".context-menu-list:visible .context-menu-item:visible:not(.context-menu-separator)")
            .toArray().map((item) => item.textContent.trim()));
        assert(offered.includes("Copy Key ID") && !offered.includes("Revoke Key"), `Revoked key menu: ${offered.join(", ")}`);
        await page.keyboard.press("Escape");
        await page.waitForFunction(() => $(".context-menu-list:visible").length === 0, {timeout: 10000});
    }
    await cas.logg(`Revoked the federation key ${current.kid} as superseded; ${future.kid} signs now and a new future key is published`);
    await cas.screenshot(page);

    await openInnerTab("oidcfederationentity");
    await page.waitForFunction(() => $("#oidcfederationentity-tab").is(":visible")
        && !$("#oidcFederationEntityCards").prop("hidden"), {timeout: 30000});
    const updated = await page.waitForFunction((kid) => $("#oidcFederationEntityCards section").first().find("dt").toArray()
        .some((term) => term.textContent.trim() === "Signed With" && $(term).next("dd").text().trim().startsWith(kid)),
    {timeout: 30000}, future.kid).then(() => true, () => false);
    assert(updated, `After revoking ${current.kid}, the Entity Configuration tab shows it signed with: ${await signedWith()}`);
    await page.click("[data-federation-entity-action=reload]");
    await page.waitForFunction((kid) => $("#oidcFederationEntityCards section").first().find("dt").toArray()
        .some((term) => term.textContent.trim() === "Signed With" && $(term).next("dd").text().trim().startsWith(kid)),
    {timeout: 30000}, future.kid);
    const shown = await signedWith();
    assert(shown.startsWith(future.kid) && shown.includes("Current"), `Signed with the new current key ${future.kid}: ${shown}`);
    await cas.logg(`The entity configuration is signed with the new current key ${future.kid}`);
}

/**
 * Restarting CAS shows it going down and coming back, with Palantir's own polls waiting meanwhile, and then offers to
 * reload. The restart itself and the looks at CAS are stood in for, so CAS keeps running.
 *
 * @param page the puppeteer page
 */
async function verifyRestartProgress(page) {
    await cas.separator();
    if (!await page.evaluate(() => PalantirScripts.ready("system"))) {
        await cas.logy("The System page is not offered; skipping the restart");
        return;
    }
    const restart = await page.evaluate(async () => {
        const saved = {POLL: PalantirRestart.POLL, request: PalantirRestart.request, probe: PalantirRestart.probe, reload: PalantirRestart.reload};
        const run = async (looks) => {
            const messages = [];
            let suspended = null;
            let reloaded = false;
            PalantirRestart.POLL = 50;
            PalantirRestart.request = async () => null;
            PalantirRestart.probe = async () => {
                messages.push($(".palantir-progress__message").text());
                suspended = suspended ?? PalantirPolling.suspended;
                return looks.shift() ?? {state: "up", started: null};
            };
            PalantirRestart.reload = () => {
                reloaded = true;
            };
            const running = PalantirRestart.start();
            const deadline = Date.now() + 10000;
            await new Promise((resolve, reject) => {
                const wait = () => {
                    if (Swal.isVisible() && Swal.getTitle()?.textContent === "CAS Is Back") {
                        resolve();
                    } else if (Date.now() > deadline) {
                        reject(new Error(`CAS was not reported back: ${messages.join(" | ")}`));
                    } else {
                        setTimeout(wait, 50);
                    }
                };
                wait();
            });
            const back = {text: Swal.getHtmlContainer().textContent, suspended: PalantirPolling.suspended};
            Swal.getCancelButton().click();
            const finished = await running;
            return {messages: [...new Set(messages)], suspended, back, finished, reloaded, resumed: !PalantirPolling.suspended, left: looks.length};
        };
        try {
            const stopped = await run([{state: "up", started: "A"}, {state: "up", started: "A"}, {state: "down", started: null},
                {state: "down", started: null}, {state: "up", started: null}]);
            const quick = await run([{state: "up", started: "A"}, {state: "up", started: "A"}, {state: "up", started: "B"},
                {state: "up", started: "B"}]);
            return {stopped, quick};
        } finally {
            Object.assign(PalantirRestart, saved);
        }
    });
    await cas.log(`Restart: ${JSON.stringify(restart)}`);
    const {stopped, quick} = restart;
    assert(stopped.suspended === true && stopped.back.suspended === true && stopped.resumed, "Polls wait while CAS restarts");
    assert(stopped.messages.includes("Waiting for CAS to stop…") && stopped.messages.includes("CAS has stopped; waiting for it to start again…"));
    assert(stopped.back.text.includes("CAS restarted in") && stopped.finished === true && !stopped.reloaded);
    assert(quick.back.text.includes("CAS restarted in") && quick.left === 1 && quick.resumed,
        `A restart finished between two looks is recognized by the new start time: ${JSON.stringify(quick)}`);
    await cas.logg("Restarting CAS shows it stopping and starting again, then offers to reload");
}

/**
 * Assert the feature catalog draws a card per feature and that its search narrows the cards.
 *
 * Searching for one of the modules on screen must keep only cards that name it, and a query nothing
 * matches must leave no card and show the empty state.
 *
 * @param page the puppeteer page
 */
async function verifyFeatureCatalog(page) {
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.casFeatures()))) {
        await cas.logy("Feature catalog endpoint is not available; skipping");
        return;
    }
    await page.evaluate(() => {
        $("#systemTabButton").trigger("click");
        $("#casfeaturestab").trigger("click");
    });
    await page.waitForFunction(() => $("#casFeaturesCatalog .palantir-feature-card").length > 0, {timeout: 30000});
    const total = await page.evaluate(() => $("#casFeaturesCatalog .palantir-feature-card").length);
    const module = await page.evaluate(() => $("#casFeaturesCatalog .palantir-feature-card__modules li").first().text().trim());
    await cas.logg(`Feature catalog shows ${total} features`);

    if (module) {
        await cas.type(page, "#casFeaturesSearch", module);
        const matches = await page.evaluate((query) => $("#casFeaturesCatalog .palantir-feature-card").toArray()
            .map((card) => card.textContent.toLowerCase().includes(query.toLowerCase())), module);
        await cas.logg(`Searching for ${module} keeps ${matches.length} of ${total} features`);
        assert(matches.length > 0 && matches.length <= total && matches.every(Boolean));
    }

    await cas.type(page, "#casFeaturesSearch", "no-such-feature-or-module");
    assert(await page.evaluate(() => $("#casFeaturesCatalog .palantir-feature-card").length === 0
        && $("#casFeaturesEmpty").is(":visible")));
    await page.evaluate(() => $("#casFeaturesSearch").val("").trigger("input"));
    assert(await page.evaluate((count) => $("#casFeaturesCatalog .palantir-feature-card").length === count, total));
    await page.evaluate(() => $("#applicationsTabButton").trigger("click"));
}

/**
 * The authentication handlers show as cards, one per handler on the table's current page, with the table itself out
 * of sight; searching narrows the cards.
 *
 * @param page the puppeteer page
 */
async function verifyAuthenticationHandlerCards(page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.authenticationHandlers()))) {
        await cas.logy("The authentication handlers endpoint is not available; skipping");
        return;
    }
    await page.evaluate(async () => {
        $("#authenticationTabButton").trigger("click");
        await initializeDashboardTab(Tabs.AUTHENTICATION);
    });
    await page.waitForFunction(() => $("#authenticationHandlersCards .palantir-record-card").length > 0, {timeout: 30000});
    const shown = await page.evaluate(() => ({
        cards: $("#authenticationHandlersCards .palantir-record-card").length,
        rows: $("#authenticationHandlersTable").DataTable().rows({page: "current", search: "applied"}).count(),
        tableVisible: $("#authenticationHandlersTable").is(":visible"),
        first: $("#authenticationHandlersCards .palantir-record-card h4").first().text()
    }));
    await cas.log(`Authentication handlers as cards: ${JSON.stringify(shown)}`);
    assert(shown.cards === shown.rows && !shown.tableVisible);
    const narrowed = await page.evaluate((name) => {
        $("#authenticationHandlersTable").DataTable().search(name).draw();
        const count = $("#authenticationHandlersCards .palantir-record-card").length;
        $("#authenticationHandlersTable").DataTable().search("").draw();
        return count;
    }, shown.first);
    assert(narrowed >= 1 && narrowed <= shown.cards);
    await page.click("#authenticationHandlersCards .palantir-record-card [data-palantir-card-menu]");
    await page.waitForSelector(".context-menu-list .context-menu-item", {visible: true, timeout: 10000});
    const menu = await page.evaluate(() => $(".context-menu-list:visible .context-menu-item:not(.context-menu-separator)")
        .toArray().map((item) => item.textContent.trim()));
    assert(["Copy Handler Name", "Copy Handler Type"].every((label) => menu.includes(label)), `Card menu: ${menu.join(", ")}`);
    await page.keyboard.press("Escape");
    await page.waitForFunction(() => $(".context-menu-list:visible").length === 0, {timeout: 10000});
    await cas.logg("Authentication handlers show as cards that follow the table's search and offer the row's actions");
}

/**
 * Open the settings dialog, which builds the actuator table the first time it is shown.
 *
 * @param page the puppeteer page
 */
async function verifySettingsDialog(page) {
    await cas.separator();
    await page.evaluate(() => activateDashboardTab(100));
    await page.waitForFunction(() => $("#palantirSettingsDialog").hasClass("ui-dialog-content")
        && $.fn.dataTable.isDataTable("#palantirActuatorsTable")
        && $("#palantirActuatorsTable").DataTable().data().count() > 0, {timeout: 30000});
    const endpoints = await page.evaluate(() => $("#palantirActuatorsTable").DataTable().data().count());
    await cas.logg(`Settings dialog lists ${endpoints} actuator endpoints`);

    await page.evaluate(() => sessionStorage.setItem("PalantirResetProbe", "kept"));
    await cas.click(page, "#resetPalantirPreferences");
    await page.waitForFunction(() => $(".swal2-title").text() === "Reset All Preferences?", {timeout: 10000});
    await page.click(".swal2-cancel");
    await page.waitForFunction(() => !Swal.isVisible(), {timeout: 10000});
    const kept = await page.evaluate(() => sessionStorage.getItem("PalantirResetProbe"));
    await cas.logg(`Declining to reset the preferences keeps them: ${kept}`);
    assert(kept === "kept");
    await page.evaluate(() => sessionStorage.removeItem("PalantirResetProbe"));
    await page.evaluate(() => $("#palantirSettingsDialog").dialog("close"));
}

/**
 * Turn zen mode on with Shift+Z from the Applications page, check that it hides the header, navigation and footer while
 * the page shortcuts still work, then leave it again.
 *
 * @param page the puppeteer page
 */
async function verifyZenMode(page) {
    await page.evaluate(() => {
        document.activeElement?.blur();
        $(`nav.sidebar-navigation ul li[data-tab-index=${Tabs.APPLICATIONS.index}]`).trigger("click");
    });
    await page.waitForFunction(() => PalantirPages.active === Tabs.APPLICATIONS.index, {timeout: 10000});
    await page.evaluate(async () => {
        await initializeDashboardTab(Tabs.APPLICATIONS);
        await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
    });
    const focus = await page.evaluate(() => {
        const expected = PalantirPanelFocus.field(`#attribute-tab-${Tabs.APPLICATIONS.index}`)[0];
        return {expected: expected ? expected.id || expected.className : null, focused: expected ? document.activeElement === expected : null};
    });
    await cas.log(`Opening the Applications page gives focus to ${JSON.stringify(focus)}`);
    if (focus.expected !== null) {
        assert(focus.focused);
        await page.keyboard.press("Escape");
        await page.waitForFunction(() => document.activeElement === document.body || document.activeElement === null, {timeout: 10000});
        await cas.logg("Opening a page puts the cursor in its first field, and Escape leaves it so the shortcuts work again");
    }
    await page.keyboard.down("Shift");
    await page.keyboard.press("KeyZ");
    await page.keyboard.up("Shift");
    await page.waitForFunction(() => document.documentElement.hasAttribute("data-palantir-zen")
        && !$("#app-bar").is(":visible") && localStorage.getItem("PalantirZenMode") === "true", {timeout: 10000});
    await page.keyboard.press("s");
    await page.waitForFunction(() => PalantirPages.active === Tabs.SYSTEM.index, {timeout: 10000});
    await cas.logg("Zen mode hides the header, navigation and footer, and the page shortcuts still work");
    await page.click("#palantirZenExit");
    await page.waitForFunction(() => !document.documentElement.hasAttribute("data-palantir-zen")
        && $("#app-bar").is(":visible") && localStorage.getItem("PalantirZenMode") === null, {timeout: 10000});
}

/**
 * Open the keyboard shortcuts overlay with ? and close it with Escape.
 *
 * @param page the puppeteer page
 */
async function verifyShortcutsOverlay(page) {
    await cas.separator();
    await page.evaluate(() => document.activeElement?.blur());
    await page.keyboard.down("Shift");
    await page.keyboard.press("Slash");
    await page.keyboard.up("Shift");
    await page.waitForFunction(() => $("#palantirShortcutsDialog").dialog("instance") !== undefined
        && $("#palantirShortcutsDialog").dialog("isOpen"), {timeout: 10000});
    const groups = await page.evaluate(() => $("#palantirShortcutsDialog .palantir-shortcuts__group h4").toArray().map((heading) => heading.textContent));
    await cas.logg(`Keyboard shortcuts: ${groups.join(", ")}`);
    assert(groups.includes("Pages") && groups.includes("Anywhere"));
    await page.keyboard.press("Escape");
    await page.waitForFunction(() => !$("#palantirShortcutsDialog").dialog("isOpen"), {timeout: 10000});
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    await cas.gotoLogout(page);

    const failures = trackFailures(page);

    await cas.goto(page, DASHBOARD_URL);
    if (await cas.isVisible(page, "#username")) {
        const login = await cas.loginWith(page, "casadmin", "password");
        await cas.sleep(1000);
        await cas.log(`${login.status()} ${login.statusText()}`);
        assert(login.status() === 200);
    }
    await cas.screenshot(page);

    await page.evaluate(() => window.localStorage.clear());
    const response = await cas.goto(page, DASHBOARD_URL);
    await cas.log(`${response.status()} ${response.statusText()}`);
    assert(response.ok());

    await waitForDashboard(page);
    await verifyReadOnlyEndpoint(page);
    await verifyCasModules(page);
    await verifySystemMetrics(page);
    await verifySignIns(page);
    await verifyStartupTimeline(page);
    await verifyAuthenticationFlowDiagram(page);
    await verifyTenantImport(page);
    await verifyHeapDumpAnalysis(page);

    await cas.separator();
    await cas.log("Opening the dashboard again as on a first visit, for the steps shared with palantir-login");
    await page.evaluate(() => {
        window.localStorage.clear();
        window.sessionStorage.clear();
    });
    const again = await cas.goto(page, DASHBOARD_URL);
    assert(again.ok());
    await waitForDashboard(page);
    await verifySessionWritesCarryToken(page, failures);
    await verifyPollsDoNotPileUp(page);
    await verifyInlineProgress(page, failures);
    await verifyScriptsOnFirstUse(page);
    await verifyHome(page);
    await verifyRegisteredServices(page);
    await verifyTheme(page);
    await verifyTabs(page);
    await verifyLinks(page);
    await verifyThreadDumpDownload(page);
    await verifyReadingOnlyWhatIsNew(page);
    await verifyReadStatusAndAccessibility(page);
    await verifyLoggerReset(page);
    await verifyOidcDiscovery(page);
    await verifyFederationKeys(page);
    await verifyFederationEntity(page);
    await verifyFederationKeyRevocation(page);
    await verifyRestartProgress(page);
    await verifyFeatureCatalog(page);
    await verifyAuthenticationHandlerCards(page);
    await verifySettingsDialog(page);
    await verifyZenMode(page);
    await verifyShortcutsOverlay(page);

    if (failures.length > 0) {
        await cas.logr(`Browser reported ${failures.length} error(s):`);
        for (const failure of failures) {
            await cas.logr(`  ${failure}`);
        }
    }
    assert(failures.length === 0, `Browser errors: ${failures.join(" | ")}`);
    await cas.logg("Palantir system pages verified with no browser errors");
    await cas.closeBrowser(browser);
})();
