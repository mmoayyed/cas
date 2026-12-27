const assert = require("assert");
const cas = require("../../cas.js");

const THROTTLES = "https://localhost:8443/cas/actuator/throttles";
const ADDRESS = "203.0.113.31";
const OTHER_ADDRESS = "198.51.100.31";
const THRESHOLD = 3;
const OTP_CONFIG = {secret: "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP", digits: 6, period: 30};

/**
 * A one-time code form is a later step of a sign-in: the throttle keys it by the account the login flow established,
 * the username typed with the password (InProgressLoginFlowAuthentication), whatever username parameter the request
 * sends. Failed codes therefore count under the client address and casuser (<address>;casuser) and under casuser from
 * every address (account;casuser), and nothing under the client address alone or under the usernames sent along. Once
 * they reach the threshold, casuser is refused from that address, the right code included, while another user signs in
 * from it and casuser signs in from another address. Every browser session sets its client address with X-Forwarded-For.
 */
(async () => {
    await cas.doDelete(`${THROTTLES}?clear=true`);

    const browser = await cas.newBrowser(cas.browserOptions());
    const pageA = await openPage(await cas.newPage(browser), ADDRESS);
    await signInWithPassword(pageA, "casuser", "mfa-gauth");
    await cas.assertVisibility(pageA, "#token");

    const sentUsernames = [];
    for (let i = 1; i <= THRESHOLD; i++) {
        const username = i === 1 ? undefined : randomUsername();
        await cas.log(`Wrong code ${i}, sent with username parameter ${username}`);
        if (username !== undefined) {
            sentUsernames.push(username);
        }
        const response = await submitCode(pageA, "000000", username);
        assert.equal(response.status(), 401);
        await cas.assertVisibility(pageA, "#token");
    }
    await cas.log("The next code is throttled for casuser, whatever username it is sent with");
    const lastUsername = randomUsername();
    sentUsernames.push(lastUsername);
    let response = await submitCode(pageA, "000000", lastUsername);
    assert.equal(response.status(), 429);
    assert(Number(response.headers()["retry-after"]) >= 1);

    await verifyRecords(sentUsernames);

    await cas.log("casuser is refused from the address, at the password step");
    response = await signInWithPassword(pageA, "casuser", "mfa-gauth");
    assert.equal(response.status(), 429);
    await cas.assertCookie(pageA, false);

    await cas.log("Another user signs in with a password from the same address");
    let context = await browser.createBrowserContext();
    const pageB = await openPage(await cas.newPage(context, true), ADDRESS);
    response = await signInWithPassword(pageB, "jdoe");
    assert.equal(response.status(), 200);
    await cas.assertCookie(pageB);
    await cas.gotoLogout(pageB);
    await context.close();

    await cas.log("casuser signs in from another address, where the failures of the first one do not count");
    context = await browser.createBrowserContext();
    const pageC = await openPage(await cas.newPage(context, true), OTHER_ADDRESS);
    response = await signInWithPassword(pageC, "casuser", "mfa-gauth");
    assert.equal(response.status(), 200);
    await cas.assertVisibility(pageC, "#token");
    response = await submitCode(pageC, await cas.generateOtp(OTP_CONFIG), randomUsername());
    assert.equal(response.status(), 200);
    await cas.assertCookie(pageC);
    await cas.gotoLogout(pageC);
    await context.close();

    await cas.log("Unlocking the address lets casuser and the right code through");
    await cas.doRequest(`${THROTTLES}?address=${ADDRESS}`, "DELETE", {"Accept": "application/json"});
    response = await signInWithPassword(pageA, "casuser", "mfa-gauth");
    assert.equal(response.status(), 200);
    response = await submitCode(pageA, await cas.generateOtp(OTP_CONFIG, 1));
    assert.equal(response.status(), 200);
    await cas.assertCookie(pageA);
    await cas.gotoLogout(pageA);
    const left = (await getJson(`${THROTTLES}?username=casuser`)).filter((record) => record.failures);
    assert.equal(left.length, 0, `casuser's success clears its failures: ${JSON.stringify(left)}`);
    await cas.closeBrowser(browser);
})();

/**
 * The failed codes count under <address>;casuser and account;casuser, three times each, and under nothing else: not
 * under the client address alone, not as failures of usernames other than the one that failed (unconfirmed;<address>),
 * and not under any username the requests sent.
 */
async function verifyRecords(sentUsernames) {
    const records = await getJson(`${THROTTLES}?address=${ADDRESS}`);
    await cas.log(`Records of ${ADDRESS}: ${JSON.stringify(records)}`);
    const userRecord = records.find((record) => record.key === `${ADDRESS};casuser`);
    assert(userRecord !== undefined, `No record of the address and casuser: ${JSON.stringify(records)}`);
    assert.equal(userRecord.failures, THRESHOLD);
    assert.equal(userRecord.username, "casuser");
    assert(records.every((record) => !record.failures || record.key === `${ADDRESS};casuser`),
        `Only the address and casuser may count failures from the address: ${JSON.stringify(records)}`);

    const casuser = await getJson(`${THROTTLES}?username=casuser`);
    await cas.log(`Records of casuser: ${JSON.stringify(casuser)}`);
    const accountRecord = casuser.find((record) => record.key === "account;casuser");
    assert(accountRecord !== undefined, `No record of casuser from every address: ${JSON.stringify(casuser)}`);
    assert.equal(accountRecord.failures, THRESHOLD);

    for (const username of sentUsernames) {
        const sent = await getJson(`${THROTTLES}?username=${username}`);
        assert.equal(sent.length, 0, `Nothing counts under ${username}: ${JSON.stringify(sent)}`);
    }
}

function randomUsername() {
    return `guess${Math.floor(Math.random() * 1000000000)}`;
}

async function openPage(page, address) {
    await cas.gotoLogout(page);
    await page.setExtraHTTPHeaders({"X-Forwarded-For": address});
    return page;
}

async function signInWithPassword(page, username, authnMethod = undefined) {
    await cas.gotoLoginWithAuthnMethod(page, undefined, authnMethod);
    return cas.loginWith(page, username, "Mellon");
}

/**
 * Submit a one-time code, with a username parameter added to the form when one is given.
 */
async function submitCode(page, code, username = undefined) {
    if (username !== undefined) {
        await page.evaluate((value) => {
            const form = document.querySelector("#token").form;
            const input = document.createElement("input");
            input.type = "hidden";
            input.name = "username";
            input.value = value;
            form.appendChild(input);
        }, username);
    }
    await cas.type(page, "#token", code);
    const navigation = page.waitForNavigation();
    await cas.pressEnter(page);
    return navigation;
}

async function getJson(url) {
    return JSON.parse(await cas.doRequest(url, "GET", {"Accept": "application/json"}));
}
