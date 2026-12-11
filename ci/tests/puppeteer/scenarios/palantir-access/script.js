/* global $, CAS_FEATURES, CasActuatorEndpoints, PalantirDashboardConfiguration, PalantirPages, PalantirScripts,
   Swal, Tabs, currentActiveTab, initializeDashboardTab, retrieveDashboardUrl */
const assert = require("assert");
const cas = require("../../cas.js");

const DASHBOARD_URL = "https://localhost:8443/cas/palantir/dashboard";

const DEFAULT_CONTENT_SECURITY_POLICY = "script-src 'self' 'unsafe-inline' 'unsafe-eval' https://www.googletagmanager.com "
    + "https://www.google.com; object-src 'none'; worker-src 'self' blob: 'unsafe-inline';";

const ADMIN_PAGES = [
    {tab: "HOME", button: "#homeTabButton"},
    {tab: "SYSTEM", button: "#systemTabButton"},
    {tab: "TICKETS", button: "#ticketsTabButton"},
    {tab: "TASKS", button: "#tasksTabButton"},
    {tab: "LOGGING", button: "#loggingTabButton"},
    {tab: "SSO_SESSIONS", button: "#ssoSessionsTabButton"},
    {tab: "CONFIGURATION", button: "#configurationTabButton"},
    {tab: "AUTHENTICATION", button: "#authenticationTabButton"},
    {tab: "USERS", button: "#usersTabButton"}
];

/**
 * Record every uncaught error, console error and failed response while the given stage runs.
 *
 * @param page the puppeteer page
 * @returns {{failures: string[], stop: Function}} the live array failures are appended to, and how to stop recording
 */
function trackFailures(page) {
    const failures = [];
    const onError = (error) => failures.push(`pageerror: ${error.message}`);
    const onConsole = (message) => {
        if (message.type() === "error") {
            const url = message.location()?.url;
            failures.push(url ? `console: ${message.text()} [${url}]` : `console: ${message.text()}`);
        }
    };
    const onResponse = (response) => {
        if (response.status() >= 400) {
            failures.push(`response: ${response.status()} ${response.request().method()} ${response.url()}`);
        }
    };
    page.on("pageerror", onError);
    page.on("console", onConsole);
    page.on("response", onResponse);
    return {
        failures,
        stop: () => {
            page.off("pageerror", onError);
            page.off("console", onConsole);
            page.off("response", onResponse);
        }
    };
}

/**
 * Record, for the whole run, every content security policy message the browser writes to the page's console (a refused
 * script, worker, eval or inline handler, or a policy it cannot parse) and every securitypolicyviolation event of the
 * page, logged from a listener added before any script of the page runs.
 *
 * @param page the puppeteer page
 * @returns {Promise<string[]>} the live array violations are appended to
 */
async function trackContentSecurityPolicyViolations(page) {
    const violations = [];
    await page.evaluateOnNewDocument(() => {
        document.addEventListener("securitypolicyviolation", (event) => {
            console.warn(`Content Security Policy violation: ${event.violatedDirective} blocked ${event.blockedURI} `
                + `at ${event.sourceFile}:${event.lineNumber}`);
        });
    });
    page.on("console", (message) => {
        if (/Content Security Policy/i.test(message.text())) {
            const url = message.location()?.url;
            violations.push(url ? `${message.text()} [${url}]` : message.text());
        }
    });
    return violations;
}

async function assertNoFailures(stage, tracker) {
    tracker.stop();
    if (tracker.failures.length > 0) {
        await cas.logr(`${stage}: the browser reported ${tracker.failures.length} error(s):`);
        for (const failure of tracker.failures) {
            await cas.logr(`  ${failure}`);
        }
    }
    assert(tracker.failures.length === 0, `${stage}: ${tracker.failures.join(" | ")}`);
}

async function signIn(page, username, password) {
    await cas.goto(page, DASHBOARD_URL);
    await cas.waitForElement(page, "#username");
    const login = await cas.loginWith(page, username, password);
    await cas.log(`Signed in as ${username}: ${login.status()} ${login.statusText()}`);
    assert(login.status() === 200);
    await waitForDashboard(page);
}

async function waitForDashboard(page) {
    await page.waitForFunction(() => {
        const dashboard = document.querySelector("#dashboard");
        return dashboard !== null
            && !dashboard.classList.contains("d-none")
            && typeof CAS_FEATURES !== "undefined"
            && typeof PalantirScripts === "function";
    }, {timeout: 60000});
}

/**
 * Someone signed in without the administrator role sees the applications and nothing else: the rail and the page
 * leave out every administrator page, a page remembered from an earlier visit is not reopened, and asking for one
 * from the page changes nothing.
 *
 * @param page the puppeteer page
 */
async function verifyNonAdministrator(page) {
    await cas.separator();
    const tracker = trackFailures(page);
    await signIn(page, "casviewer", "Mellon");
    await page.evaluate(() => window.sessionStorage.setItem("PalantirSelectedTab", "system"));
    const response = await cas.goto(page, DASHBOARD_URL);
    assert(response.ok());
    const policy = response.headers()["content-security-policy"];
    await cas.log(`Content security policy of the dashboard: ${policy}`);
    assert(policy === DEFAULT_CONTENT_SECURITY_POLICY, `The dashboard carries the default content security policy: ${policy}`);
    await waitForDashboard(page);
    await page.waitForFunction(() => $.fn.dataTable.isDataTable("#applicationsTable"), {timeout: 60000});

    const view = await page.evaluate(async (pages) => {
        const opened = pages.map((entry) => ({
            tab: entry.tab,
            item: $(entry.button).length,
            available: PalantirPages.available(Tabs[entry.tab])
        }));
        const before = currentActiveTab;
        PalantirPages.open(Tabs.SYSTEM);
        await new Promise((resolve) => setTimeout(resolve, 500));
        return {
            opened,
            shown: currentActiveTab,
            applications: Tabs.APPLICATIONS.index,
            unchanged: currentActiveTab === before,
            applicationsShown: $("#applicationsTabButton").is(":visible"),
            systemPanel: $("#attribute-tab-1").length
        };
    }, ADMIN_PAGES);
    await cas.log(`Non-administrator view: ${JSON.stringify(view)}`);
    assert(view.opened.every((entry) => entry.item === 0 && !entry.available));
    assert(view.applicationsShown);
    assert(view.shown === view.applications);
    assert(view.unchanged);
    assert(view.systemPanel === 0);
    await cas.screenshot(page);
    await assertNoFailures("Non-administrator", tracker);
}

/**
 * When the session behind the dashboard ends, the next request the dashboard makes is sent to the login page, and the
 * dashboard notices at once, without waiting for its next session check: it says so and returns to the sign-in form.
 *
 * @param page the puppeteer page
 */
async function verifyExpiredSession(page) {
    await cas.separator();
    await cas.deleteCookies(page);
    const started = Date.now();
    await page.evaluate(async () => {
        try {
            await $.get(`${retrieveDashboardUrl()}/overview`);
        } catch (error) {
            console.debug("The overview was not read", error);
        }
    });
    await page.waitForFunction(() => Swal.isVisible() && $(Swal.getTitle()).text() === "Session Expired", {timeout: 10000});
    const elapsed = Date.now() - started;
    await cas.logg(`The dashboard reported the session as expired ${elapsed} ms after a request was sent to the login page`);
    assert(elapsed < 10000);
    await cas.screenshot(page);
    await page.waitForSelector("#username", {visible: true, timeout: 30000});
    await cas.logg("The dashboard returned to the sign-in form");
}

/**
 * Every endpoint is read-only: an administrator sees every page, every control that would change something is
 * disabled on each page opened, and a request that would change something is refused before it is sent. A request
 * that only reads although it is a POST, such as encrypting a value, is still answered; decrypting one is not.
 *
 * @param page the puppeteer page
 */
async function verifyAllReadOnly(page) {
    await cas.separator();
    const tracker = trackFailures(page);
    const writes = [];
    const onRequest = (request) => {
        if (!["GET", "HEAD", "OPTIONS"].includes(request.method()) && request.url().includes("/actuator/")
            && !request.url().endsWith("/actuator/casConfig/encrypt")) {
            writes.push(`${request.method()} ${request.url()}`);
        }
    };
    page.on("request", onRequest);
    await signIn(page, "casadmin", "password");

    const access = await page.evaluate(() => ({
        anyReadOnly: CasActuatorEndpoints.anyReadOnly(),
        endpoints: PalantirDashboardConfiguration.actuatorEndpointAccess()
    }));
    await cas.log(`Endpoint access: ${JSON.stringify(access.endpoints)}`);
    assert(access.anyReadOnly);
    assert(Object.keys(access.endpoints).length > 0);
    assert(Object.values(access.endpoints).every((value) => value === "READ_ONLY"));

    let checked = 0;
    for (const entry of ADMIN_PAGES) {
        const shown = await page.evaluate(async (tab) => {
            if (!PalantirPages.available(Tabs[tab])) {
                return false;
            }
            PalantirPages.open(Tabs[tab]);
            await initializeDashboardTab(Tabs[tab]);
            return true;
        }, entry.tab);
        if (!shown) {
            await cas.logy(`Page ${entry.tab} is not offered in this deployment`);
            continue;
        }
        await cas.sleep(1000);
        const controls = await page.evaluate((tab) => {
            const offered = Object.keys(PalantirDashboardConfiguration.actuatorEndpointAccess()).map((name) => name.toLowerCase());
            return $(`#attribute-tab-${Tabs[tab].index} [data-palantir-write]`).toArray()
                .filter((element) => offered.includes(element.dataset.palantirWrite.toLowerCase()))
                .map((element) => ({
                    id: element.id || element.getAttribute("name") || element.className,
                    endpoint: element.dataset.palantirWrite,
                    disabled: element.disabled === true || element.getAttribute("aria-disabled") === "true",
                    marked: element.classList.contains("palantir-read-only")
                }));
        }, entry.tab);
        const writable = controls.filter((control) => !control.disabled || !control.marked);
        await cas.log(`Page ${entry.tab}: ${controls.length} write controls, ${writable.length} not disabled`);
        assert(writable.length === 0, `Write controls left enabled on ${entry.tab}: ${JSON.stringify(writable)}`);
        checked += controls.length;
    }
    assert(checked > 0, "No write control of an offered endpoint was found");

    const encrypted = await page.evaluate(async () => {
        const url = `${CasActuatorEndpoints.casConfig()}/encrypt`;
        try {
            return {answer: await $.ajax({url, type: "POST", contentType: "text/plain", data: "PalantirSecret", dataType: "text"}),
                read: CasActuatorEndpoints.readOperation(url)};
        } catch (xhr) {
            return {failed: `${xhr.status} ${xhr.statusText}`};
        }
    });
    await cas.log(`Encrypting a value through a read-only endpoint: ${JSON.stringify(encrypted)}`);
    assert(encrypted.read && typeof encrypted.answer === "string" && encrypted.answer.length > 0
        && encrypted.answer !== "PalantirSecret", "A POST that only reads is answered by a read-only endpoint");
    const decrypted = await page.evaluate(async () => {
        try {
            await $.ajax({url: `${CasActuatorEndpoints.casConfig()}/decrypt`, type: "POST", contentType: "text/plain", data: "anything"});
            return null;
        } catch (xhr) {
            return xhr.statusText;
        }
    });
    assert(decrypted === "palantir-read-only", `Decrypting stays a write: ${decrypted}`);
    const readControls = await page.evaluate(() => ["#encryptConfigButton", "#refreshHeapDumpAnalysisButton", "#analyzeHeapDumpFileButton"]
        .filter((selector) => $(selector).length > 0)
        .map((selector) => ({selector, disabled: $(selector).prop("disabled") === true || $(selector).hasClass("palantir-read-only")})));
    await cas.log(`Controls that only read: ${JSON.stringify(readControls)}`);
    assert(readControls.every((control) => !control.disabled));

    const refused = await page.evaluate(async () => {
        try {
            await $.ajax({url: `${CasActuatorEndpoints.registeredServices()}`, type: "DELETE"});
            return null;
        } catch (xhr) {
            return xhr.statusText;
        }
    });
    await cas.log(`A delete through a read-only endpoint: ${refused}`);
    assert(refused === "palantir-read-only");
    page.off("request", onRequest);
    await cas.log(`Changing requests sent: ${JSON.stringify(writes)}`);
    assert(writes.length === 0);
    await cas.screenshot(page);
    await assertNoFailures("All read-only", tracker);
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    const violations = await trackContentSecurityPolicyViolations(page);
    await verifyNonAdministrator(page);
    await verifyExpiredSession(page);
    await verifyAllReadOnly(page);
    await cas.log(`Content security policy violations: ${violations.length}`);
    for (const violation of violations) {
        await cas.logr(`  ${violation}`);
    }
    assert(violations.length === 0, `Palantir runs under the default content security policy: ${violations.join(" | ")}`);
    await cas.closeBrowser(browser);
})();
