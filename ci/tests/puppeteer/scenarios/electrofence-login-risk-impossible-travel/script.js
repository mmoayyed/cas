/* global $, CAS_FEATURES, PalantirScripts, lookUpPalantirUser */
const assert = require("assert");
const cas = require("../../cas.js");

const SERVICE = "https://localhost:9859/anything/adaptive";

async function loginFrom(page, latitude, longitude) {
    await page.setGeolocation({latitude: latitude, longitude: longitude, accuracy: 50});
    await cas.gotoLogin(page, SERVICE);
    await cas.sleep(2000);
    await cas.loginWith(page);
    await cas.sleep(2000);
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const context = browser.defaultBrowserContext();
    await context.overridePermissions("https://localhost:8443/cas/login", ["geolocation"]);
    const page = await cas.newPage(browser);

    await cas.log("Logging in from New York, with no earlier login to compare with...");
    await loginFrom(page, 40.71, -74.005);
    await cas.assertTicketParameter(page);
    await cas.gotoLogout(page);

    await cas.log("Logging in from London seconds later, which would take traveling far faster than an airliner...");
    await loginFrom(page, 51.507, -0.127);
    await cas.assertInnerTextContains(page, "#loginErrorsPanel p", "authentication attempt is determined to be risky");
    await cas.assertCookie(page, false);

    await cas.log("Logging in from Newark, close enough to New York to be location noise...");
    await loginFrom(page, 40.735, -74.172);
    await cas.assertTicketParameter(page);

    await cas.closeBrowser(browser);
    await verifyRiskyLoginsInPalantir();
})();

/**
 * Look the user up on Palantir's Users page, whose Risky Logins card must explain the refused attempt from London:
 * its score over the threshold, and impossible travel as the decisive calculator.
 */
async function verifyRiskyLoginsInPalantir() {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    const errors = [];
    page.on("pageerror", (error) => errors.push(error.message));
    await cas.goto(page, "https://localhost:8443/cas/palantir/dashboard");
    if (await cas.isVisible(page, "#username")) {
        await cas.loginWith(page, "casadmin", "password");
        await cas.sleep(1000);
    }
    await page.waitForFunction(() => typeof CAS_FEATURES !== "undefined" && CAS_FEATURES.length > 0
        && typeof PalantirScripts === "function", {timeout: 60000});
    await page.evaluate(() => lookUpPalantirUser("casuser"));
    const card = "#userLookupResults [data-user-source='riskyLogins'].is-loaded";
    await page.waitForSelector(card, {timeout: 30000});
    await page.evaluate((selector) => $(selector).prop("open", true), card);
    const text = await page.evaluate((selector) => $(selector).text().replace(/\s+/g, " ").trim(), card);
    await cas.log(`Risky Logins: ${text}`);
    assert(text.includes("1.00 over 0.60"), text);
    assert(text.includes("Impossible Travel"), text);
    assert(text.includes("Decisive"), text);
    await cas.screenshot(page);
    assert(errors.length === 0, `Browser errors: ${errors.join(" | ")}`);
    await cas.closeBrowser(browser);
}
