const assert = require("assert");
const cas = require("../../cas.js");

const THROTTLES = "https://localhost:8443/cas/actuator/throttles";
const ADDRESS = "203.0.113.31";
const THRESHOLD = 3;
const OTP_CONFIG = {secret: "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP", digits: 6, period: 30};

/**
 * A one-time code form names no username, so failed codes count for the client address alone: once they reach the
 * threshold, code submissions from the address are refused, while password logins from it, which name a username, are
 * not held back, and another user's successful login from the address clears nothing. Nothing is counted under the
 * user who mistyped the codes. Both browser sessions share one client address, set with X-Forwarded-For.
 */
(async () => {
    await cas.doDelete(`${THROTTLES}?clear=true`);

    const browser = await cas.newBrowser(cas.browserOptions());
    const pageA = await openPage(await cas.newPage(browser));
    await signInWithPassword(pageA, "casuser", "mfa-gauth");
    await cas.assertVisibility(pageA, "#token");

    for (let i = 1; i <= THRESHOLD; i++) {
        await cas.log(`Wrong code: ${i}`);
        const response = await submitCode(pageA, "000000");
        assert.equal(response.status(), 401);
        await cas.assertVisibility(pageA, "#token");
    }
    await cas.log("The next code is throttled");
    let response = await submitCode(pageA, "000000");
    assert.equal(response.status(), 429);
    assert(Number(response.headers()["retry-after"]) >= 1);

    await cas.log("Another user signs in with a password from the same address");
    const context = await browser.createBrowserContext();
    const pageB = await openPage(await cas.newPage(context, true));
    response = await signInWithPassword(pageB, "jdoe");
    assert.equal(response.status(), 200);
    await cas.assertCookie(pageB);
    await cas.gotoLogout(pageB);
    await context.close();

    await cas.log("casuser's password step is not held back, but the right code is still refused");
    response = await signInWithPassword(pageA, "casuser", "mfa-gauth");
    assert.equal(response.status(), 200);
    await cas.assertVisibility(pageA, "#token");
    response = await submitCode(pageA, await cas.generateOtp(OTP_CONFIG));
    assert.equal(response.status(), 429);
    await cas.assertCookie(pageA, false);

    const records = await getJson(`${THROTTLES}?address=${ADDRESS}`);
    const addressRecord = records.find((record) => record.key === ADDRESS);
    assert(addressRecord !== undefined, `No record of the address alone: ${JSON.stringify(records)}`);
    assert.equal(addressRecord.failures, THRESHOLD);
    assert(addressRecord.username === null || addressRecord.username === undefined, JSON.stringify(addressRecord));
    assert(records.every((record) => !record.failures || record.key === ADDRESS),
        `Only the address alone may count failures: ${JSON.stringify(records)}`);
    const casuser = await getJson(`${THROTTLES}?username=casuser`);
    assert(casuser.every((record) => !record.failures), `Nothing may count under casuser: ${JSON.stringify(casuser)}`);

    await cas.log("Unlocking the address lets the code through");
    await cas.doRequest(`${THROTTLES}?address=${ADDRESS}`, "DELETE", {"Accept": "application/json"});
    await signInWithPassword(pageA, "casuser", "mfa-gauth");
    response = await submitCode(pageA, await cas.generateOtp(OTP_CONFIG, 1));
    assert.equal(response.status(), 200);
    await cas.assertCookie(pageA);
    await cas.gotoLogout(pageA);
    await cas.closeBrowser(browser);
})();

async function openPage(page) {
    await cas.gotoLogout(page);
    await page.setExtraHTTPHeaders({"X-Forwarded-For": ADDRESS});
    return page;
}

async function signInWithPassword(page, username, authnMethod = undefined) {
    await cas.gotoLoginWithAuthnMethod(page, undefined, authnMethod);
    return cas.loginWith(page, username, "Mellon");
}

async function submitCode(page, code) {
    await cas.type(page, "#token", code);
    const navigation = page.waitForNavigation();
    await cas.pressEnter(page);
    return navigation;
}

async function getJson(url) {
    return JSON.parse(await cas.doRequest(url, "GET", {"Accept": "application/json"}));
}
