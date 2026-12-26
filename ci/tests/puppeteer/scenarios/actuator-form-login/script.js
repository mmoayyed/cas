
const assert = require("assert");
const cas = require("../../cas.js");

const THROTTLES = "https://localhost:8443/cas/actuator/throttles";
const INFO = "https://localhost:8443/cas/actuator/info";
const ADDRESS = "203.0.113.41";

(async () => {
    await cas.doDelete(`${THROTTLES}?clear=true`);
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    await cas.goto(page, INFO);

    await cas.assertVisibility(page, "#content form[name=fm1]");

    await cas.assertInnerText(page, "#content form[name=fm1] h3", "Enter Username & Password");
    await cas.assertVisibility(page, "#username");

    await cas.attributeValue(page, "#username", "autocapitalize", "none");
    await cas.attributeValue(page, "#username", "spellcheck", "false");
    await cas.attributeValue(page, "#username", "autocomplete", "username");
    await cas.assertVisibility(page, "#password");

    let response = await cas.loginWith(page, "unknown", "badpassword");
    await cas.sleep(1000);
    await cas.log(`${response.status()} ${response.statusText()}`);
    await cas.screenshot(page);
    assert(response.status() === 200);
    await cas.assertVisibility(page, "#errorPanel");
    await cas.assertInnerText(page, "#errorPanel", "Invalid credentials.");

    response = await cas.loginWith(page);
    await cas.log(`${response.status()} ${response.statusText()}`);
    await cas.screenshot(page);
    const content = await page.content();
    const json = await cas.substring(content, "<pre>", "</pre>");
    const payload = JSON.parse(json);
    await cas.log(payload);

    await cas.closeBrowser(browser);

    await verifyFailedLoginsAreThrottled();
})();

/**
 * Failed administrative logins are counted per client address: after two wrong passwords in the login form, the
 * right password is refused with 429 and Retry-After, and so are HTTP Basic credentials sent to an actuator endpoint.
 * The address's record, which shows the username the failures named without being that user's record, is listed and
 * removed through the throttles endpoint, after which the right password logs in.
 * The client address is set with X-Forwarded-For, so that the browser and the HTTP Basic requests share it.
 */
async function verifyFailedLoginsAreThrottled() {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    await page.setExtraHTTPHeaders({"X-Forwarded-For": ADDRESS});
    await cas.goto(page, INFO);
    for (let i = 1; i <= 2; i++) {
        await cas.log(`Wrong administrator password: ${i}`);
        const failure = await cas.loginWith(page, "casuser", "BadPassword1");
        assert.equal(failure.status(), 200);
        await cas.assertInnerText(page, "#errorPanel", "Invalid credentials.");
    }

    await cas.log("The right password is refused once the address is throttled");
    let response = await cas.loginWith(page);
    assert.equal(response.status(), 429);
    const retryAfter = Number(response.headers()["retry-after"]);
    assert(retryAfter >= 1 && retryAfter <= 30, `Unexpected Retry-After ${retryAfter}`);

    await cas.log("HTTP Basic credentials to an actuator endpoint are refused the same way");
    const basic = await basicLogin("Mellon");
    assert.equal(basic.status, 429);
    assert(Number(basic.retryAfter) >= 1);

    const records = JSON.parse(await cas.doRequest(`${THROTTLES}?address=${ADDRESS}`, "GET", {"Accept": "application/json"}));
    const record = records.find((entry) => entry.key === `admin;${ADDRESS}`);
    assert(record !== undefined, `No administrative login record: ${JSON.stringify(records)}`);
    assert.equal(record.failures, 2);
    assert.equal(record.clientIpAddress, ADDRESS);
    assert.equal(record.attemptedUsername, "casuser");
    assert(record.username === undefined || record.username === null, `Record has a username: ${JSON.stringify(record)}`);

    await cas.log("Unlocking the address");
    const removed = JSON.parse(await cas.doRequest(`${THROTTLES}?address=${ADDRESS}`, "DELETE", {"Accept": "application/json"}));
    assert.equal(removed.removed, 1);

    await cas.goto(page, INFO);
    response = await cas.loginWith(page);
    assert.equal(response.status(), 200);
    const payload = JSON.parse(await cas.substring(await page.content(), "<pre>", "</pre>"));
    await cas.log(payload);
    assert.equal((await basicLogin("Mellon")).status, 200);
    await cas.closeBrowser(browser);
}

async function basicLogin(password) {
    const result = {};
    await cas.doRequest(INFO, "GET", {
        "Accept": "application/json",
        "Authorization": `Basic ${Buffer.from(`casuser:${password}`).toString("base64")}`,
        "X-Forwarded-For": ADDRESS
    }, 0, undefined, (res) => {
        result.status = res.statusCode;
        result.retryAfter = res.headers["retry-after"];
    });
    return result;
}
