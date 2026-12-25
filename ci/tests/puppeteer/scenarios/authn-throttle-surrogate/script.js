const assert = require("assert");
const cas = require("../../cas.js");
const querystring = require("querystring");

const THROTTLES = "https://localhost:8443/cas/actuator/throttles";
const ADDRESS = "203.0.113.21";

/**
 * A surrogate login, surrogate+primary, checks the password of the primary account, so its failures count against
 * casuser whatever the surrogate part is, in the login flow and at the REST endpoints alike: two failed surrogate
 * logins for different surrogates throttle casuser's own login with the right password, and a third surrogate does not
 * escape the count. The client address is fixed with X-Forwarded-For, so that the browser and the REST calls share it.
 */
(async () => {
    await cas.doDelete(`${THROTTLES}?clear=true`);
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    await cas.gotoLogout(page);
    await page.setExtraHTTPHeaders({"X-Forwarded-For": ADDRESS});

    await cas.log("Failing a surrogate login of user1 for casuser in the login flow");
    await cas.gotoLogin(page);
    await cas.loginWith(page, "user1+casuser", "BadPassword1");
    await cas.assertInnerTextStartsWith(page, "#content div.banner p", "Authentication attempt has failed");

    await cas.log("Failing a surrogate login of user2 for casuser at the REST endpoint");
    assert.equal((await restLogin("user2+casuser", "BadPassword1")).status, 401);

    await cas.log("casuser is throttled, even with the right password");
    await cas.gotoLogin(page);
    const response = await cas.loginWith(page);
    await cas.assertInnerTextContains(page, "#content p", "You've been throttled.");
    assert.equal(response.status(), 429);
    assert(Number(response.headers()["retry-after"]) >= 1);
    await cas.assertCookie(page, false);

    await cas.log("Another surrogate does not start a fresh count");
    const rest = await restLogin("user3+casuser", "BadPassword1");
    assert.equal(rest.status, 429);
    assert(Number(rest.retryAfter) >= 1);

    const records = JSON.parse(await cas.doRequest(`${THROTTLES}?username=casuser`, "GET", {"Accept": "application/json"}));
    const record = records.find((entry) => entry.key === `${ADDRESS};casuser`);
    assert(record !== undefined, `No record of casuser from ${ADDRESS}: ${JSON.stringify(records)}`);
    assert.equal(record.failures, 2);
    assert.equal(record.username, "casuser");
    const all = JSON.parse(await cas.doRequest(THROTTLES, "GET", {"Accept": "application/json"}));
    assert(all.every((entry) => !entry.key.includes("+") && !`${entry.username}`.includes("+")),
        `No record may be kept under a surrogate username: ${JSON.stringify(all)}`);

    await cas.log("Unlocking casuser");
    await cas.doRequest(`${THROTTLES}?username=casuser`, "DELETE", {"Accept": "application/json"});
    await cas.gotoLogin(page);
    await cas.loginWith(page);
    await cas.assertCookie(page);
    await cas.gotoLogout(page);
    await cas.closeBrowser(browser);
})();

async function restLogin(username, password) {
    const postData = querystring.stringify({username: username, password: password});
    const result = {};
    await cas.doRequest("https://localhost:8443/cas/v1/tickets", "POST",
        {
            "Accept": "application/json",
            "Content-Length": Buffer.byteLength(postData),
            "Content-Type": "application/x-www-form-urlencoded",
            "X-Forwarded-For": ADDRESS
        }, 0, postData, (res) => {
            result.status = res.statusCode;
            result.retryAfter = res.headers["retry-after"];
        });
    return result;
}
