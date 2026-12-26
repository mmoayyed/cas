/* global $, CAS_FEATURES, Swal, lookUpPalantirUser */
const cas = require("../../cas.js");
const assert = require("assert");
const express = require("express");

const DASHBOARD_URL = "https://localhost:8443/cas/palantir/dashboard";
const AUP_ENDPOINT = "https://localhost:8443/cas/actuator/acceptableUsagePolicy/casuser";

/**
 * Ask the acceptable usage policy endpoint about casuser.
 *
 * @returns {Promise<object>} what the endpoint answers
 */
async function acceptableUsagePolicyOf() {
    const body = await cas.doRequest(AUP_ENDPOINT, "GET", {"Accept": "application/json"}, 200);
    await cas.log(`Acceptable usage policy of casuser: ${body}`);
    return JSON.parse(body);
}

/**
 * Palantir's Users page shows that casuser accepted the policy and the policy terms the REST API answers, and its
 * Reset button, after asking first, has CAS forget the acceptance, which reaches the REST API as a DELETE.
 *
 * @param page the puppeteer page
 */
async function verifyResetFromPalantir(page) {
    await cas.goto(page, DASHBOARD_URL);
    if (await cas.isVisible(page, "#username")) {
        await cas.loginWith(page, "casadmin", "password");
        await cas.sleep(1000);
        await cas.goto(page, DASHBOARD_URL);
    }
    await page.waitForFunction(() => typeof CAS_FEATURES !== "undefined"
        && !document.querySelector("#dashboard")?.classList.contains("d-none"), {timeout: 60000});
    await page.evaluate(() => lookUpPalantirUser("casuser"));
    const card = "#userLookupResults [data-user-source='acceptableUsagePolicy']";
    const button = `${card} [data-user-action='reset-aup']`;
    await page.waitForSelector(button, {timeout: 30000});
    const text = await page.$eval(card, (element) => element.textContent.replace(/\s+/g, " "));
    await cas.log(`Acceptable usage policy card: ${text}`);
    assert(text.includes("Accepted") && !text.includes("Not Accepted") && text.includes("screen.aup.policyterms.some.key"), text);
    await page.$eval(button, (element) => element.click());
    await page.waitForFunction(() => Swal.isVisible()
        && Swal.getTitle()?.textContent === "Reset the Acceptable Usage Policy for casuser?", {timeout: 10000});
    await page.click(".swal2-confirm");
    await page.waitForFunction((selector) => $(selector).text().includes("Not Accepted"), {timeout: 30000}, card);
    await cas.logg("Palantir resets the acceptance of casuser from the Users page");
}

(async () => {
    let aupAccepted = false;
    let resetFor = null;

    const app = express();
    app.post("/aup", (req, res) => {
        cas.log("Accepting AUP...");
        aupAccepted = true;
        res.status(200).send("Accepted");
    });
    app.delete("/aup", (req, res) => {
        cas.log(`Resetting AUP for ${req.query.username}...`);
        resetFor = req.query.username;
        aupAccepted = false;
        res.status(200).send("Reset");
    });
    app.get("/aup/status", (req, res) => {
        cas.log(`AUP status: ${aupAccepted}`);
        if (aupAccepted) {
            res.status(202).send("Accepted");
        } else {
            res.status(403).send("Denied");
        }
    });
    app.get("/aup/policy", (req, res) => {
        cas.log("Received AUP policy terms request");
        const data = {
            "@class": "org.apereo.cas.aup.AcceptableUsagePolicyTerms",
            "code": "screen.aup.policyterms.some.key",
            "defaultText": "Default policy text"
        };
        res.json(data);
    });
    
    const server = app.listen(5544, async () => {
        const browser = await cas.newBrowser(cas.browserOptions());
        const page = await cas.newPage(browser);
        const service = "http://localhost:9889/anything/app1";
        await cas.gotoLogin(page, service);
        await cas.loginWith(page);
        await cas.assertTextContent(page, "#main-content #login #fm1 h3", "Acceptable Usage Policy");
        await cas.assertVisibility(page, "button[name=submit]");
        await cas.assertVisibility(page, "button[name=cancel]");
        await cas.assertAccessibility(page, "Acceptable usage policy");
        await cas.sleep(1000);
        await cas.click(page, "#aupSubmit");
        await cas.waitForNavigation(page);
        const ticket = await cas.assertTicketParameter(page);
        const json = await cas.validateTicket(service, ticket);
        const authenticationSuccess = json.serviceResponse.authenticationSuccess;
        assert(authenticationSuccess.user === "casuser");

        await cas.log("Logging in again, now with SSO");
        await cas.gotoLogin(page, service);
        await cas.sleep(1000);
        await cas.assertTicketParameter(page);
        await cas.gotoLogout(page);

        await cas.log("Logging in again, now without SSO");
        await cas.gotoLogin(page, service);
        await cas.loginWith(page);
        await cas.sleep(1000);
        await cas.assertTicketParameter(page);

        await cas.log("The acceptable usage policy endpoint reports the acceptance, and Palantir resets it");
        const accepted = await acceptableUsagePolicyOf();
        assert(accepted.status === "accepted" && accepted.kept === true && accepted.byAttribute === false && accepted.enabled === true);
        assert(accepted.terms.code === "screen.aup.policyterms.some.key");
        await verifyResetFromPalantir(page);
        assert(resetFor === "casuser", `The REST API is asked to forget the acceptance of casuser: ${resetFor}`);
        assert((await acceptableUsagePolicyOf()).status === "denied");

        await cas.log("Logging in again after the reset asks for the policy again");
        await cas.gotoLogout(page);
        await cas.gotoLogin(page, service);
        await cas.loginWith(page);
        await cas.assertTextContent(page, "#main-content #login #fm1 h3", "Acceptable Usage Policy");

        server.close(() => {
            cas.log("Exiting server...");
            cas.closeBrowser(browser);
        });
    });
})();
