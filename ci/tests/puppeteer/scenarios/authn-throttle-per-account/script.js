const assert = require("assert");
const cas = require("../../cas.js");

const THROTTLES = "https://localhost:8443/cas/actuator/throttles";
const FAILING_ADDRESSES = ["203.0.113.11", "203.0.113.12", "203.0.113.13"];
const FRESH_ADDRESS = "203.0.113.14";

/**
 * Failures of one user from several client addresses count together: each address fails casuser once, below the
 * threshold of two failures per address, but the three failures reach the account threshold, so casuser is refused from
 * a fourth address even with the right password, while another user signs in from that address. The client address is
 * chosen per request with X-Forwarded-For, which the embedded Tomcat resolves for requests from the runner. Unlocking
 * casuser through the throttles endpoint lets casuser sign in again.
 */
(async () => {
    await cas.doDelete(`${THROTTLES}?clear=true`);
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    await cas.gotoLogout(page);

    for (const address of FAILING_ADDRESSES) {
        await useAddress(page, address);
        await cas.log(`Failing casuser once from ${address}`);
        await cas.gotoLogin(page);
        await cas.loginWith(page, "casuser", "BadPassword1");
        await cas.assertInnerTextStartsWith(page, "#content div.banner p", "Authentication attempt has failed");
    }

    await useAddress(page, FRESH_ADDRESS);
    await cas.log(`casuser is refused from ${FRESH_ADDRESS}, which never failed, even with the right password`);
    await cas.gotoLogin(page);
    let response = await cas.loginWith(page);
    await cas.assertInnerTextContains(page, "#content p", "You've been throttled.");
    assert.equal(response.status(), 429);
    const retryAfter = Number(response.headers()["retry-after"]);
    assert(retryAfter > 40 && retryAfter <= 60, `Retry-After must last until the account range closes, but is ${retryAfter}`);
    await cas.assertCookie(page, false);

    await cas.log(`Another user signs in from ${FRESH_ADDRESS}`);
    await cas.gotoLogin(page);
    response = await cas.loginWith(page, "jdoe", "Mellon");
    assert.equal(response.status(), 200);
    await cas.assertCookie(page);
    await cas.gotoLogout(page);

    const records = await getJson(`${THROTTLES}?username=casuser`);
    const account = records.find((record) => record.key === "account;casuser");
    assert(account !== undefined, `No account record: ${JSON.stringify(records)}`);
    assert.equal(account.failures, 3);
    for (const address of FAILING_ADDRESSES) {
        const record = records.find((entry) => entry.key === `${address};casuser`);
        assert(record !== undefined && record.failures === 1 && record.clientIpAddress === address,
            `No record of ${address}: ${JSON.stringify(records)}`);
    }
    assert(records.every((record) => record.key !== `${FRESH_ADDRESS};casuser`), "The refused attempt must not count as a failure");
    const fromAddress = await getJson(`${THROTTLES}?address=${FAILING_ADDRESSES[0]}`);
    assert(fromAddress.length >= 1 && fromAddress.every((record) => record.clientIpAddress === FAILING_ADDRESSES[0]),
        JSON.stringify(fromAddress));
    assert.equal((await getJson(`${THROTTLES}?username=jdoe`)).length, 0);

    await cas.log("Unlocking casuser");
    const removed = JSON.parse(await cas.doRequest(`${THROTTLES}?username=casuser`, "DELETE", {"Accept": "application/json"}));
    assert(removed.removed >= FAILING_ADDRESSES.length + 1, JSON.stringify(removed));
    assert.equal((await getJson(`${THROTTLES}?username=casuser`)).length, 0);

    await cas.gotoLogin(page);
    response = await cas.loginWith(page);
    assert.equal(response.status(), 200);
    await cas.assertCookie(page);
    await cas.gotoLogout(page);
    await cas.closeBrowser(browser);
})();

async function useAddress(page, address) {
    await page.setExtraHTTPHeaders({"X-Forwarded-For": address});
    await cas.deleteCookies(page);
}

async function getJson(url) {
    return JSON.parse(await cas.doRequest(url, "GET", {"Accept": "application/json"}));
}
