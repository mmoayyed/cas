
/* global $, CAS_FEATURES, lookUpPalantirUser */
const cas = require("../../cas.js");
const assert = require("assert");

const DASHBOARD_URL = "https://localhost:8443/cas/palantir/dashboard";
const SCIM_ENDPOINT = "https://localhost:8443/cas/actuator/scim";

/**
 * The account profile shows the SCIM account provisioned at sign-in, read-only, once its section is opened.
 *
 * @param page the puppeteer page
 */
async function verifyScimAccountProfile(page) {
    await cas.goto(page, "https://localhost:8443/cas/account");
    await cas.click(page, "#linkScimAccount");
    await page.waitForSelector("#divScimAccount [data-scim-state='active']", {visible: true, timeout: 30000});
    const userName = await page.$eval("#divScimAccount [data-scim-field='userName'] dd", (element) => element.textContent.trim());
    await cas.log(`SCIM account in the account profile: ${userName}`);
    assert(userName === "casscimuser", userName);
}

/**
 * The SCIM endpoint finds the account provisioned at sign-in, and reaches and signs in to the SCIM server with the
 * global settings.
 */
async function verifyScimEndpoint() {
    const account = JSON.parse(await cas.doRequest(`${SCIM_ENDPOINT}/users/casscimuser`, "GET", {"Accept": "application/json"}, 200));
    await cas.log(`SCIM account of casscimuser: ${JSON.stringify(account)}`);
    assert(account.status === "active" && account.resource.userName === "casscimuser");

    const connection = JSON.parse(await cas.doRequest(`${SCIM_ENDPOINT}/connection`, "POST",
        {"Accept": "application/json", "Content-Type": "application/json"}, 200, "{}"));
    await cas.log(`SCIM connection: ${JSON.stringify(connection)}`);
    assert(connection.reachable === true && connection.authenticated === true);
}

/**
 * Palantir's Users page shows the SCIM account of casscimuser; Deactivate, after asking first, marks
 * the account inactive on the SCIM server, and Provision Now makes it active again.
 *
 * @param page the puppeteer page
 */
async function verifyScimFromPalantir(page) {
    await cas.goto(page, DASHBOARD_URL);
    if (await cas.isVisible(page, "#username")) {
        await cas.loginWith(page, "casadmin", "password");
        await cas.sleep(1000);
        await cas.goto(page, DASHBOARD_URL);
    }
    await page.waitForFunction(() => typeof CAS_FEATURES !== "undefined"
        && !document.querySelector("#dashboard")?.classList.contains("d-none"), {timeout: 60000});
    await page.evaluate(() => lookUpPalantirUser("casscimuser"));
    const card = "#userLookupResults [data-user-source='scim']";
    await page.waitForSelector(`${card} [data-user-scim-menu]`, {timeout: 30000});
    const text = await page.$eval(card, (element) => element.textContent.replace(/\s+/g, " "));
    await cas.log(`SCIM account card: ${text}`);
    assert(text.includes("Active") && text.includes("casscimuser"), text);

    await page.$eval(`${card} [data-user-scim-menu]`, (element) => element.click());
    await page.waitForSelector(".context-menu-list .context-menu-item", {visible: true, timeout: 10000});
    await page.evaluate(() => $(".context-menu-list:visible .context-menu-item")
        .filter((index, item) => item.textContent.trim() === "Deactivate…").attr("data-scenario-action", "true"));
    await page.click("[data-scenario-action]");
    await page.waitForSelector(".swal2-confirm", {visible: true, timeout: 10000});
    await page.click(".swal2-confirm");
    await page.waitForFunction((selector) => $(selector).find(".palantir-user-scim__state").text() === "Inactive",
        {timeout: 30000}, card);
    await cas.logg("Palantir deactivates the SCIM account of casscimuser");

    await page.$eval(`${card} [data-user-scim-provision]`, (element) => element.click());
    await page.waitForFunction((selector) => $(selector).find(".palantir-user-scim__state").text() === "Active",
        {timeout: 30000}, card);
    await cas.logg("Palantir provisions casscimuser again and the account is active");
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    await cas.gotoLogin(page);

    await cas.loginWith(page, "casscimuser", "Mellon");

    await cas.assertCookie(page);
    await verifyScimAccountProfile(page);

    const headers = { "Authorization": "Basic c2NpbS11c2VyOmNoYW5nZWl0" };
    let userId = undefined;
    await cas.doGet("http://localhost:9666/scim/v2/Users?attributes=userName",
        (res) => {
            assert(res.status === 200);
            const length = res.data.Resources.length;
            cas.log(`Found ${length} record`);
            assert(length === 1);
            assert(res.data.Resources[0].userName === "casscimuser");
            userId = res.data.Resources[0].id;
        },
        (error) => {
            throw error;
        }, headers);

    await cas.log(`Checking group membership of user ${userId}...`);
    await cas.doGet("http://localhost:9666/scim/v2/Groups",
        (res) => {
            assert(res.status === 200);
            const group = res.data.Resources.find((resource) => resource.displayName === "Engineering");
            assert(group !== undefined);
            cas.log(`Group members: ${JSON.stringify(group.members)}`);
            assert(group.members.length === 1);
            assert(group.members[0].value === userId);
        },
        (error) => {
            throw error;
        }, headers);

    await verifyScimEndpoint();
    await verifyScimFromPalantir(page);

    await cas.closeBrowser(browser);
})();
