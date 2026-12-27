/* global $, CAS_FEATURES, CasActuatorEndpoints, PalantirDashboardConfiguration, PalantirScripts, PalantirThrottlingSummary, Tabs */
const assert = require("assert");
const cas = require("../../cas.js");

const DASHBOARD_URL = "https://localhost:8443/cas/palantir/dashboard";
const THROTTLING_HEALTH = "https://localhost:8443/cas/actuator/health/authenticationThrottling";

/**
 * Record every uncaught error, console error and failed response of the dashboard, and every request for the health of
 * authentication throttling, which the dashboard must not make when CAS has no such health check.
 *
 * @param page the puppeteer page
 * @returns {{failures: string[], healthRequests: string[]}} the live arrays
 */
function trackFailures(page) {
    const failures = [];
    const healthRequests = [];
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
    page.on("request", (request) => {
        if (request.url().includes("/actuator/health/authenticationThrottling")) {
            healthRequests.push(request.url());
        }
    });
    return {failures, healthRequests};
}

async function waitForDashboard(page) {
    await page.waitForFunction(() => {
        const dashboard = document.querySelector("#dashboard");
        return dashboard !== null
            && !dashboard.classList.contains("d-none")
            && typeof CAS_FEATURES !== "undefined"
            && typeof PalantirScripts === "function";
    }, {timeout: 60000});
    assert(await page.evaluate(() => CAS_FEATURES.length) > 0);
}

/**
 * Fail to sign in as a user from a client address of its own, in another browser context whose requests carry the
 * address in X-Forwarded-For, until CAS refuses the attempt with 429.
 *
 * @param browser the puppeteer browser
 * @param username the user that fails to sign in
 * @param address the client address the attempts come from
 * @returns {Promise<{failed: number, refused: boolean}>} how many attempts failed before one was refused
 */
async function failSignIns(browser, username, address) {
    const context = await browser.createBrowserContext();
    try {
        const other = await cas.newPage(context);
        await other.setExtraHTTPHeaders({"X-Forwarded-For": address});
        for (let attempt = 0; attempt < 5; attempt++) {
            await cas.gotoLogin(other);
            const response = await cas.loginWith(other, username, "WrongPassword");
            const status = response?.status();
            await cas.log(`Attempt ${attempt + 1} to sign in as ${username} from ${address}: ${status}`);
            if (status === 429) {
                return {failed: attempt, refused: true};
            }
        }
        return {failed: 5, refused: false};
    } finally {
        await context.close();
    }
}

/**
 * The health endpoint has no check for authentication throttling, and the dashboard does not list it among the health
 * checks it may read.
 *
 * @param page the puppeteer page
 */
async function verifyNoThrottlingHealth(page) {
    await cas.separator();
    await cas.doRequest(THROTTLING_HEALTH, "GET", {"Accept": "application/json"}, 404);
    const health = JSON.parse(await cas.doRequest("https://localhost:8443/cas/actuator/health", "GET", {"Accept": "application/json"}, 200));
    await cas.log(`Health checks: ${Object.keys(health.components ?? {})}`);
    assert(!("authenticationThrottling" in (health.components ?? {})), "No health check for authentication throttling");
    const contributors = await page.evaluate(() => PalantirDashboardConfiguration.all()?.healthContributors ?? []);
    await cas.log(`Health checks the dashboard knows of: ${contributors}`);
    assert(!contributors.includes("authenticationThrottling"), `Health checks: ${contributors}`);
    assert(await page.evaluate(() => Boolean(CasActuatorEndpoints.throttles())), "The throttles endpoint is available");
}

/**
 * Fail to sign in as a user of its own until CAS refuses it, then open the Throttles page: the throttled attempts of the
 * user are listed, the summary shows the tiles of the meters, with the records the store keeps read from its gauge, and
 * hides the health of the store and the throttling modes, which only the health check reports.
 *
 * @param browser the puppeteer browser
 * @param page the puppeteer page
 */
async function verifyThrottlesPage(browser, page) {
    await cas.separator();
    const username = `nohealth${Date.now() % 1000000}`;
    const address = `198.51.100.${1 + Math.floor(Math.random() * 254)}`;
    const signIns = await failSignIns(browser, username, address);
    assert(signIns.refused && signIns.failed >= 1, `${username} is throttled from ${address}: ${JSON.stringify(signIns)}`);

    await page.evaluate(() => $(`nav.sidebar-navigation ul li[data-tab-index=${Tabs.THROTTLES.index}]`).trigger("click"));
    await page.waitForFunction(() => $("#throttlesUsername").is(":visible"), {timeout: 30000});
    await page.evaluate((user) => {
        $("#throttlesUsername").val(user);
        $("#throttlesAddress").val("");
    }, username);
    const [response] = await Promise.all([
        page.waitForResponse((answer) => answer.url().includes(`/throttles?username=${username}`), {timeout: 30000}),
        page.click("#filterThrottlesButton")
    ]);
    assert.equal(response.status(), 200);
    await page.waitForFunction((user, from) => $("#throttlesTable").DataTable().rows().data().toArray()
        .some((row) => row.username === user && row.clientIpAddress === from), {timeout: 30000}, username, address);
    const rows = await page.evaluate(() => $("#throttlesTable").DataTable().rows().count());
    const hint = await page.evaluate(() => $("#throttlesUsernameHint").text());
    await cas.logg(`Throttled attempts of ${username}: ${rows} row(s), ${hint}`);
    assert(rows >= 1);
    assert(hint.includes(`for ${username}`), hint);
    assert(await page.evaluate(() => !$("#unlockThrottledUserButton").prop("hidden")), "The user can be unlocked");

    const read = await page.evaluate(async () => {
        let result = null;
        for (let attempt = 0; attempt < 20 && result === null; attempt++) {
            result = await PalantirThrottlingSummary.read();
            if (result === null) {
                await new Promise((resolve) => setTimeout(resolve, 500));
            }
        }
        return result;
    });
    assert.equal(read, true, "The summary is read without a failure");
    await page.waitForFunction(() => !$("#throttlesSummary").prop("hidden")
        && $("#throttlesSummaryTiles [data-throttles-summary=records]").length === 1
        && $("#throttlesSummaryTiles [data-throttles-summary=failures]").length === 1, {timeout: 30000});
    const summary = await page.evaluate(() => {
        const number = (key) => Number($(`#throttlesSummaryTiles [data-throttles-summary=${key}] .palantir-throttles-summary__number`)
            .text().replace(/\D/g, "") || 0);
        return {
            healthHidden: $("#throttlesHealth").prop("hidden") === true && !$("#throttlesHealth").is(":visible"),
            modes: $("#throttlesModes").text().trim(),
            tiles: $("#throttlesSummaryTiles [data-throttles-summary]").toArray().map((tile) => tile.dataset.throttlesSummary),
            records: number("records"),
            failures: number("failures"),
            refused: number("refused"),
            locks: number("locks"),
            recordParts: $("#throttlesSummaryTiles [data-throttles-summary=records] .palantir-throttles-summary__parts").text()
                .replace(/\s+/g, " ").trim()
        };
    });
    await cas.logg(`Authentication throttling summary without its health check: ${JSON.stringify(summary)}`);
    assert(summary.healthHidden, "The health of the throttle store is not shown");
    assert.equal(summary.modes, "", "The throttling modes are not shown");
    assert.deepEqual(summary.tiles, ["records", "failures", "refused", "locks"]);
    assert(summary.records >= 1, `The records the store keeps are read from the gauge: ${summary.records}`);
    assert(/^Locked [1-9]/.test(summary.recordParts), `Locked records are read from the gauge: ${summary.recordParts}`);
    assert(summary.failures >= signIns.failed && summary.refused >= 1 && summary.locks >= 1, JSON.stringify(summary));
    await cas.screenshot(page);

    await cas.doRequest(`https://localhost:8443/cas/actuator/throttles?username=${username}`, "DELETE", {"Accept": "application/json"}, 200);
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    await cas.gotoLogout(page);

    const {failures, healthRequests} = trackFailures(page);

    await cas.goto(page, DASHBOARD_URL);
    if (await cas.isVisible(page, "#username")) {
        const login = await cas.loginWith(page, "casadmin", "password");
        await cas.sleep(1000);
        assert.equal(login.status(), 200);
    }
    await page.evaluate(() => window.localStorage.clear());
    const response = await cas.goto(page, DASHBOARD_URL);
    assert(response.ok());
    await waitForDashboard(page);

    await verifyNoThrottlingHealth(page);
    await verifyThrottlesPage(browser, page);

    if (failures.length > 0) {
        await cas.logr(`Browser reported ${failures.length} error(s):`);
        for (const failure of failures) {
            await cas.logr(`  ${failure}`);
        }
    }
    assert.equal(failures.length, 0, `Browser errors: ${failures.join(" | ")}`);
    assert.equal(healthRequests.length, 0, `The dashboard asked for the throttling health: ${healthRequests.join(" | ")}`);
    await cas.logg("The Throttles page lists throttled attempts and hides the store health without its health check");
    await cas.closeBrowser(browser);
})();
