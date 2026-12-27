/* global $, CAS_FEATURES, CasActuatorEndpoints, PalantirScripts, PalantirThrottlingSummary, Swal, Tabs, lookUpPalantirUser */
const assert = require("assert");
const cas = require("../../cas.js");

const DASHBOARD_URL = "https://localhost:8443/cas/palantir/dashboard";

/**
 * Record every uncaught error, console error and failed response for the whole run.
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
 * A client address of its own for a step, in a documentation range, so that in-process retries and the other steps
 * never share throttled attempts with it.
 *
 * @returns {string} the address
 */
function freshAddress() {
    return `198.51.100.${1 + Math.floor(Math.random() * 254)}`;
}

/**
 * Fail to sign in as a user from a client address of its own, in another browser whose requests carry the address in
 * X-Forwarded-For, which CAS takes as the client address from a trusted proxy, until CAS refuses the attempt with 429.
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
 * Sign in as a user from a client address, in another browser, and answer the status of the sign-in.
 *
 * @param browser the puppeteer browser
 * @param address the client address
 * @returns {Promise<number>} the status CAS answered the sign-in with
 */
async function signInFrom(browser, address) {
    const context = await browser.createBrowserContext();
    try {
        const other = await cas.newPage(context);
        await other.setExtraHTTPHeaders({"X-Forwarded-For": address});
        await cas.gotoLogin(other);
        const response = await cas.loginWith(other, "casuser", "Mellon");
        return response?.status();
    } finally {
        await context.close();
    }
}

/**
 * Open the Throttles page.
 *
 * @param page the puppeteer page
 */
async function openThrottles(page) {
    await page.evaluate(() => $(`nav.sidebar-navigation ul li[data-tab-index=${Tabs.THROTTLES.index}]`).trigger("click"));
    await page.waitForFunction(() => $("#throttlesUsername").is(":visible"), {timeout: 30000});
}

/**
 * The numbers the throttling summary shows on its tiles, with the locked records under the records tile.
 *
 * @param page the puppeteer page
 * @returns {Promise<object>} the number of each tile, by its key, and the locked records
 */
async function summaryNumbers(page) {
    return page.evaluate(() => {
        const number = (text) => Number(String(text ?? "").replace(/\D/g, "") || 0);
        const numbers = Object.fromEntries($("#throttlesSummaryTiles [data-throttles-summary]").toArray()
            .map((tile) => [tile.dataset.throttlesSummary, number($(tile).find(".palantir-throttles-summary__number").text())]));
        const locked = $("#throttlesSummaryTiles [data-throttles-summary=records] .palantir-throttles-summary__parts span").toArray()
            .find((part) => part.textContent.trim().startsWith("Locked"));
        return {...numbers, locked: locked ? number($(locked).find("strong").text()) : null};
    });
}

/**
 * Look up the throttled attempts of one username, and then of one IP address, on the Throttles page, check the hint and
 * the button that shows all attempts again, then show them all. The page needs the throttles endpoint, which the
 * throttle module provides.
 *
 * @param page the puppeteer page
 */
async function verifyThrottlesUsername(page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.throttles()))) {
        await cas.logy("Throttles endpoint is not available; skipping");
        return;
    }
    await page.evaluate(() => $(`nav.sidebar-navigation ul li[data-tab-index=${Tabs.THROTTLES.index}]`).trigger("click"));
    await page.waitForFunction(() => $("#throttlesUsername").is(":visible"), {timeout: 30000});
    await page.evaluate(() => $("#throttlesUsername").val("PalantirNobody"));
    const [response] = await Promise.all([
        page.waitForResponse((answer) => answer.url().includes("/throttles?username=PalantirNobody"), {timeout: 30000}),
        page.click("#filterThrottlesButton")
    ]);
    await page.waitForFunction(() => $("#throttlesUsernameHint").text().startsWith("0 throttled attempts for PalantirNobody")
        && $("#showAllThrottlesButton").is(":visible"), {timeout: 10000});
    await cas.logg(`Throttled attempts of one username: ${response.status()}, ${await page.evaluate(() => $("#throttlesUsernameHint").text())}`);
    assert(response.status() === 200);
    assert(response.headers()["x-total-count"] === "0", `CAS tells how many attempts match: ${response.headers()["x-total-count"]}`);
    await page.evaluate(() => $("#throttlesUsername").val(""));
    await page.evaluate(() => $("#throttlesAddress").val("203.0.113.250"));
    const [byAddress] = await Promise.all([
        page.waitForResponse((answer) => answer.url().includes("/throttles?address=203.0.113.250"), {timeout: 30000}),
        page.click("#filterThrottlesButton")
    ]);
    await page.waitForFunction(() => $("#throttlesUsernameHint").text().startsWith("0 throttled attempts from 203.0.113.250")
        && !$("#unlockThrottledAddressButton").is(":visible"), {timeout: 10000});
    await cas.logg(`Throttled attempts of one IP address: ${byAddress.status()}, ${await page.evaluate(() => $("#throttlesUsernameHint").text())}`);
    assert(byAddress.status() === 200);
    await page.click("#showAllThrottlesButton");
    await page.waitForFunction(() => $("#throttlesUsername").val() === "" && $("#throttlesAddress").val() === ""
        && !$("#showAllThrottlesButton").is(":visible"), {timeout: 10000});
    await page.waitForFunction(() => $(`#attribute-tab-${Tabs.THROTTLES.index} .palantir-poll-status[data-poll] .palantir-poll-status__text`).text()
        .startsWith("Updated "), {timeout: 10000});
    await cas.logg("The throttled attempts are read again on their own, and say when they were read");
    await page.waitForFunction(() => !$("#throttlesSummary").prop("hidden")
        && $("#throttlesSummaryTiles [data-throttles-summary=failures]").length === 1
        && $("#throttlesHealth").is(":visible"), {timeout: 30000});
    const summary = await page.evaluate(() => ({
        health: $("#throttlesHealth").text().trim(),
        tiles: $("#throttlesSummaryTiles [data-throttles-summary]").toArray().map((tile) => tile.dataset.throttlesSummary)
    }));
    await cas.logg(`Authentication throttling summary: ${JSON.stringify(summary)}`);
    assert(summary.health.startsWith("Store OK"), `The throttle store can be read: ${summary.health}`);
    assert(["failures", "refused", "locks"].every((tile) => summary.tiles.includes(tile)), `Summary tiles: ${summary.tiles}`);
    await cas.screenshot(page);
}

/**
 * Fail to sign in as casuser from an address of its own until CAS refuses it: the throttling summary then counts the
 * failures, the refused attempt and the lock, and the records tile shows a locked record. Unlocking the address from the
 * row menu of one of its attempts, after confirming, removes every attempt from the address, and casuser signs in from
 * it again at once.
 *
 * @param browser the puppeteer browser
 * @param page the puppeteer page
 */
async function verifySummaryAndUnlockAddress(browser, page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.throttles()))) {
        await cas.logy("Throttles endpoint is not available; skipping");
        return;
    }
    const address = freshAddress();
    await page.evaluate(async (from) => $.ajax({url: `${CasActuatorEndpoints.throttles()}?address=${from}`, type: "DELETE"}), address);
    await openThrottles(page);
    await page.waitForFunction(() => $("#throttlesSummaryTiles [data-throttles-summary=failures]").length === 1, {timeout: 30000});
    const before = await summaryNumbers(page);
    await cas.log(`Throttling summary before failing to sign in from ${address}: ${JSON.stringify(before)}`);

    const signIns = await failSignIns(browser, "casuser", address);
    assert(signIns.refused && signIns.failed >= 1, `casuser is throttled from ${address}: ${JSON.stringify(signIns)}`);

    await page.evaluate((from) => {
        $("#throttlesUsername").val("");
        $("#throttlesAddress").val(from);
    }, address);
    await page.click("#filterThrottlesButton");
    await page.waitForFunction((from) => $("#throttlesTable").DataTable().rows().data().toArray()
        .some((row) => row.clientIpAddress === from && row.username === "casuser"), {timeout: 30000}, address);
    await page.waitForFunction((earlier, failed) => {
        PalantirThrottlingSummary.read();
        const number = (key) => Number($(`#throttlesSummaryTiles [data-throttles-summary=${key}] .palantir-throttles-summary__number`)
            .text().replace(/\D/g, "") || 0);
        return number("failures") >= (earlier.failures ?? 0) + failed && number("refused") > (earlier.refused ?? 0)
            && number("locks") > (earlier.locks ?? 0) && number("records") > 0;
    }, {timeout: 60000, polling: 2000}, before, signIns.failed);
    const after = await summaryNumbers(page);
    const parts = await page.evaluate(() => Object.fromEntries($("#throttlesSummaryTiles [data-throttles-summary]").toArray()
        .map((tile) => [tile.dataset.throttlesSummary, $(tile).find(".palantir-throttles-summary__parts").text().replace(/\s+/g, " ").trim()])));
    await cas.log(`Throttling summary after failing to sign in from ${address}: ${JSON.stringify(after)} ${JSON.stringify(parts)}`);
    assert(after.failures > 0 && after.refused > 0 && after.locks > 0, `The summary counts the failures: ${JSON.stringify(after)}`);
    assert(after.locked >= 1, `A record is locked: ${JSON.stringify(after)}`);
    assert(/(Failures|Locked) \d/.test(parts.refused), `Refused attempts are broken down by cause: ${parts.refused}`);
    await cas.logg("The throttling summary counts the failures, the refused attempt and the lock, and a locked record");
    await cas.screenshot(page);

    const row = await page.evaluateHandle((from) => $("#throttlesTable tbody tr").toArray()
        .find((element) => element.textContent.includes(from)), address);
    assert(row.asElement() !== null, `The throttled attempts from ${address} are listed`);
    await row.asElement().click({button: "right"});
    await page.waitForSelector(".context-menu-list .context-menu-item", {visible: true, timeout: 10000});
    const menu = await page.evaluate(() => $(".context-menu-list:visible .context-menu-item:visible:not(.context-menu-separator)")
        .toArray().map((item) => item.textContent.trim()));
    assert(["Remove Throttled Attempt", "Unlock This User", "Unlock This Address"].every((label) => menu.includes(label)),
        `Throttled attempt menu: ${menu.join(", ")}`);
    await page.locator(".context-menu-list ::-p-text(Unlock This Address)").click();
    await page.waitForFunction(() => $(".context-menu-list:visible").length === 0, {timeout: 10000});
    await page.waitForFunction((from) => Swal.isVisible() && Swal.getTitle()?.textContent === `Unlock ${from}?`, {timeout: 10000}, address);
    const [response] = await Promise.all([
        page.waitForResponse((answer) => answer.request().method() === "DELETE"
            && answer.url().includes(`/throttles?address=${address}`), {timeout: 30000}),
        page.click(".swal2-confirm")
    ]);
    const removed = (await response.json()).removed;
    await cas.log(`Unlocked ${address}: ${response.status()}, ${removed} removed`);
    assert(response.ok() && removed > 0, `Unlocking ${address} removes its attempts`);
    await page.waitForFunction(() => !Swal.isVisible() && $(".swal2-container").length === 0, {timeout: 10000});
    await page.waitForFunction((from) => $("#throttlesUsernameHint").text().startsWith(`0 throttled attempts from ${from}`)
        && $("#throttlesTable").DataTable().rows().count() === 0, {timeout: 10000}, address);
    const left = await page.evaluate(async (from) => (await $.get(`${CasActuatorEndpoints.throttles()}?address=${from}`)).length, address);
    assert(left === 0, `No throttled attempt from ${address} is left: ${left}`);
    const status = await signInFrom(browser, address);
    await cas.log(`casuser signs in from ${address} once it is unlocked: ${status}`);
    assert(status === 200, `casuser signs in from ${address} again: ${status}`);
    await page.click("#showAllThrottlesButton");
    await page.waitForFunction(() => !$("#showAllThrottlesButton").is(":visible"), {timeout: 10000});
    await cas.logg(`Unlocked ${address} from the row menu of its attempts; casuser signs in from it again`);

    const nameReads = [];
    const countNameReads = (request) => {
        if (request.method() === "GET" && new URL(request.url()).pathname.endsWith("/actuator/metrics")) {
            nameReads.push(request.url());
        }
    };
    page.on("request", countNameReads);
    let reads = 0;
    try {
        for (let attempt = 0; reads < 4 && attempt < 60; attempt++) {
            if (await page.evaluate(() => PalantirThrottlingSummary.read()) === null) {
                await cas.sleep(500);
            } else {
                reads++;
            }
        }
    } finally {
        page.off("request", countNameReads);
    }
    await cas.log(`The meter names were read ${nameReads.length} time(s) for ${reads} reads of the throttling summary`);
    assert(reads === 4, `The throttling summary was read: ${reads}`);
    assert(nameReads.length <= 2, `The summary keeps the meter names rather than reading them every time: ${nameReads.length}`);
}

/**
 * Fail to sign in as a user several times from another browser, then unlock that user from the Throttles page, which
 * lists how many times the user failed and where the last failure was made: the page asks first, naming the user,
 * removes every throttled attempt of the user in one request, and shows none left. Unlocking the user again, as when
 * the attempts expired after they were shown, says that there was nothing to unlock. Each run fails as a user of its own.
 *
 * @param browser the puppeteer browser
 * @param page the puppeteer page
 */
async function verifyUnlockUser(browser, page) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.throttles()))) {
        await cas.logy("Throttles endpoint is not available; skipping");
        return;
    }
    const username = `palantirlocked${Date.now() % 1000000}`;
    const signIns = await failSignIns(browser, username, freshAddress());
    assert(signIns.refused, `${username} is throttled: ${JSON.stringify(signIns)}`);
    const before = await page.evaluate(async (user) => (await $.get(`${CasActuatorEndpoints.throttles()}?username=${user}`)).length, username);
    await cas.log(`Throttled attempts of ${username}: ${before}`);
    assert(before > 0, `${username} has throttled attempts to remove`);

    await openThrottles(page);
    await page.evaluate((user) => {
        $("#throttlesUsername").val(user);
        $("#throttlesAddress").val("");
    }, username);
    await page.click("#filterThrottlesButton");
    await page.waitForSelector("#unlockThrottledUserButton:not([hidden])", {timeout: 10000});
    const listed = await page.evaluate(() => {
        const headers = $("#throttlesTable thead th").toArray().map((cell) => cell.textContent.trim());
        const cells = $("#throttlesTable tbody tr").first().find("td").toArray().map((cell) => cell.textContent.trim());
        return Object.fromEntries(headers.map((header, index) => [header, cells[index]]));
    });
    await cas.log(`Throttled attempt of ${username}: ${JSON.stringify(listed)}`);
    assert(Number(listed.Failures) >= 1, "The table counts the failed attempts");
    assert(listed.Endpoint.endsWith("/login") && listed.Node !== "", "The table names the endpoint and node of the last failure");
    assert(!("Tenant" in listed), "The tenant column is hidden without tenants");
    await page.click("#unlockThrottledUserButton");
    await page.waitForFunction((user) => Swal.isVisible() && Swal.getTitle()?.textContent === `Unlock ${user}?`, {timeout: 10000}, username);
    const [response] = await Promise.all([
        page.waitForResponse((answer) => answer.request().method() === "DELETE"
            && answer.url().includes(`/throttles?username=${username}`), {timeout: 30000}),
        page.click(".swal2-confirm")
    ]);
    const removed = (await response.json()).removed;
    await cas.log(`Unlocked ${username}: ${response.status()}, ${removed} removed`);
    assert(response.ok() && removed === before);
    await page.waitForFunction((user) => $("#throttlesUsernameHint").text().startsWith(`0 throttled attempts for ${user}`)
        && $("#unlockThrottledUserButton").prop("hidden"), {timeout: 10000}, username);
    await cas.logg(`Unlocked ${username} from the Throttles page`);

    await page.waitForFunction(() => !Swal.isVisible() && $(".swal2-container").length === 0, {timeout: 10000});
    await page.evaluate(() => $("#unlockThrottledUserButton").prop("hidden", false));
    await page.click("#unlockThrottledUserButton");
    await page.waitForFunction((user) => Swal.isVisible() && Swal.getTitle()?.textContent === `Unlock ${user}?`, {timeout: 10000}, username);
    const [again] = await Promise.all([
        page.waitForResponse((answer) => answer.request().method() === "DELETE"
            && answer.url().includes(`/throttles?username=${username}`), {timeout: 30000}),
        page.click(".swal2-confirm")
    ]);
    assert(again.ok() && (await again.json()).removed === 0, "Nothing is left to remove");
    await page.waitForFunction(() => Swal.isVisible() && Swal.getTitle()?.textContent === "Nothing to Unlock", {timeout: 10000});
    const nothing = await page.evaluate(() => Swal.getHtmlContainer()?.textContent ?? "");
    assert(nothing === `${username} has no throttled attempts, so nothing was removed.`, nothing);
    await page.click(".swal2-confirm");
    await page.waitForFunction(() => !Swal.isVisible() && $(".swal2-container").length === 0, {timeout: 10000});
    await page.click("#showAllThrottlesButton");
    await cas.logg(`Unlocking ${username} again says there was nothing to unlock`);
}

/**
 * The Users page shows the QR Code Devices card for casuser even with no device, authorizes a device typed on it
 * through the QR devices endpoint when Enter is pressed in the field, lists it, and removes it after asking first; the endpoint no longer lists it. The
 * Users page reads every source of the user, and a source with nothing for casuser answers 404, which is not counted
 * as a browser error.
 *
 * @param page the puppeteer page
 * @param failures the failures recorded so far
 */
async function verifyQrDevices(page, failures) {
    await cas.separator();
    const before = failures.length;
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.qrDevices()))) {
        await cas.logy("The QR devices endpoint is not available; skipping");
        return;
    }
    const device = "palantir-qr-device";
    await page.evaluate(() => lookUpPalantirUser("casuser"));
    await page.waitForSelector("#userLookupResults [data-user-source='qrDevices'] #userQrDeviceId", {timeout: 30000});
    await page.evaluate(() => $("#userLookupResults [data-user-source='qrDevices']").prop("open", true));
    await page.type("#userQrDeviceId", device);
    await page.focus("#userQrDeviceId");
    await page.keyboard.press("Enter");
    const button = `#userLookupResults [data-user-source='qrDevices'] [data-user-action='remove-qr-device'][data-key='${device}']`;
    await page.waitForSelector(button, {timeout: 30000});
    const title = await page.evaluate(() => $("#userLookupResults [data-user-source='qrDevices'] summary").text().replace(/\s+/g, " ").trim());
    await cas.logg(`QR code devices of casuser: ${title}`);
    await page.$eval(button, (element) => element.click());
    await page.waitForFunction(() => Swal.isVisible() && Swal.getTitle()?.textContent === "Remove This QR Code Device?", {timeout: 10000});
    await page.click(".swal2-confirm");
    await page.waitForFunction((selector) => $(selector).length === 0, {timeout: 30000}, button);
    const devices = JSON.parse(await cas.doRequest("https://localhost:8443/cas/actuator/qrDevices/casuser", "GET", {}, 200));
    assert(!devices.includes(device), `The QR code device is removed: ${devices}`);
    await cas.logg(`Removed the QR code device ${device} of casuser from the Users page`);
    await cas.screenshot(page);
    const unexpected = failures.splice(before).filter((failure) => !/^response: 404 GET .*\/actuator\//.test(failure)
        && !/status of 404/.test(failure));
    failures.push(...unexpected);
}

/**
 * The CAS Simple provider on the multifactor page issues a token of the provider for casuser and a registered
 * application, and shows it once with its user, service and lifetime; a wrong password issues no token, which CAS
 * answers with 400, the one failed response this step expects. The first token is asked for with the dialog's
 * button, the second with Enter in the service field. A password with a colon (colonuser's is pass:word) is sent
 * as it is: CAS splits the Credential header at the first colon only, so the token is issued, while the same user
 * with the password cut at its colon issues none.
 *
 * @param page the puppeteer page
 * @param failures the failures recorded so far
 */
async function verifySimpleMfaToken(page, failures) {
    await cas.separator();
    if (!await page.evaluate(() => Boolean(CasActuatorEndpoints.mfaSimple()))) {
        await cas.logy("The simple multifactor endpoint is not available; skipping");
        return;
    }
    await page.evaluate(() => {
        $(`nav.sidebar-navigation ul li[data-tab-index=${Tabs.MFA.index}]`).trigger("click");
        $("#mfaProvidersTab").trigger("click");
    });
    await page.waitForSelector("[data-mfa-provider-id='mfa-simple']", {timeout: 60000});
    await page.$eval("[data-mfa-provider-id='mfa-simple']", (provider) => provider.click());
    const button = "#mfaProviderDetail [data-mfa-provider-action='simple-token']";
    await page.waitForSelector(button, {timeout: 10000});
    const attempts = [
        ["casuser", "Mellon", "Simple MFA Token Issued"],
        ["casuser", "wrong", "No Token Issued"],
        ["colonuser", "pass:word", "Simple MFA Token Issued"]
    ];
    for (const [username, password, expected] of attempts) {
        await page.click(button);
        await page.waitForFunction(() => Swal.isVisible() && $("#mfaSimpleUsername").length === 1, {timeout: 10000});
        await page.type("#mfaSimpleUsername", username);
        await page.type("#mfaSimplePassword", password);
        await page.type("#mfaSimpleService", "https://portal.example.org/one");
        const before = failures.length;
        if (password === "Mellon") {
            await page.click(".swal2-confirm");
        } else {
            await page.focus("#mfaSimpleService");
            await page.keyboard.press("Enter");
        }
        await page.waitForFunction((title) => Swal.isVisible() && Swal.getTitle()?.textContent === title, {timeout: 30000}, expected);
        if (password === "wrong") {
            const refused = failures.splice(before).filter((failure) => !/^response: 400 GET .*\/actuator\/mfaSimple\?/.test(failure)
                && !/status of 400/.test(failure));
            failures.push(...refused);
        }
        const shown = await page.evaluate(() => $(".palantir-mfa-simple__token dd").toArray().map((entry) => entry.textContent.trim()));
        await cas.logg(`${expected}: ${JSON.stringify(shown)}`);
        if (password !== "wrong") {
            assert(/^CASMFA-/.test(shown[0]) && shown[1] === username && shown[2] === "https://portal.example.org/one", `Token shown: ${shown}`);
        }
        await cas.screenshot(page);
        await page.evaluate(() => Swal.close());
        await page.waitForFunction(() => !Swal.isVisible(), {timeout: 10000});
    }
    await verifySimpleMfaTokenCredential("colonuser:pass:word", 200);
    await verifySimpleMfaTokenCredential("colonuser:pass", 400);
}

/**
 * Ask the simple multifactor endpoint for a token with the given Credential header, the base64 encoding of the username
 * and the password joined by a colon, as Palantir sends it.
 *
 * @param credential the username and password
 * @param status the status CAS must answer with
 */
async function verifySimpleMfaTokenCredential(credential, status) {
    const service = encodeURIComponent("https://portal.example.org/one");
    const body = await cas.doRequest(`https://localhost:8443/cas/actuator/mfaSimple?service=${service}`, "GET", {
        "Accept": "application/json",
        "Credential": Buffer.from(credential).toString("base64")
    }, status);
    await cas.log(`Simple MFA token for ${credential.split(":")[0]}: ${status}`);
    if (status === 200) {
        const token = JSON.parse(body);
        assert(/^CASMFA-/.test(token.id) && token.principal === "colonuser", `Token: ${body}`);
    }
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
    await page.evaluate(() => window.localStorage.clear());
    const response = await cas.goto(page, DASHBOARD_URL);
    await cas.log(`${response.status()} ${response.statusText()}`);
    assert(response.ok());

    await waitForDashboard(page);
    await verifyThrottlesUsername(page);
    await verifySummaryAndUnlockAddress(browser, page);
    await verifyUnlockUser(browser, page);
    await verifyQrDevices(page, failures);
    await verifySimpleMfaToken(page, failures);

    if (failures.length > 0) {
        await cas.logr(`Browser reported ${failures.length} error(s):`);
        for (const failure of failures) {
            await cas.logr(`  ${failure}`);
        }
    }
    assert(failures.length === 0, `Browser errors: ${failures.join(" | ")}`);
    await cas.logg("Palantir throttles, QR code devices and Simple MFA tokens verified with no browser errors");
    await cas.closeBrowser(browser);
})();
