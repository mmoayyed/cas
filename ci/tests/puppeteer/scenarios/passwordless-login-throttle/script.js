const assert = require("assert");
const cas = require("../../cas.js");

const THROTTLES = "https://localhost:8443/cas/actuator/throttles";
const ADDRESS = "203.0.113.41";
const THRESHOLD = 3;
const PHONE = "1234567890";
const TOKEN_FAILURE = "The provided token could not be verified. It may have been invalidated, removed or expired.";

/**
 * The passwordless token form is a later step of a sign-in: the throttle keys it by the account the user named first
 * and the flow selected (PasswordlessLoginFlowStepUsernameResolver), whatever username parameter a token submission
 * sends. Wrong tokens therefore count under <address>;casuser and account;casuser, and nothing under the usernames sent
 * along; at the threshold, casuser is refused from the address, at the token form and when naming casuser again, while
 * another user still gets a token from it. The form answers a wrong token with its error, whether with 200 or 401;
 * each one must be counted. Tokens go out by SMS to the script's mock SMS server, so no mail server is
 * needed. The browser sets its client address with X-Forwarded-For.
 */
(async () => {
    await cas.doDelete(`${THROTTLES}?clear=true`);
    const sms = await cas.mockSmsServer();
    const browser = await cas.newBrowser(cas.browserOptions());
    try {
        const page = await cas.newPage(browser);
        await cas.gotoLogout(page);
        await page.setExtraHTTPHeaders({"X-Forwarded-For": ADDRESS});

        let response = await nameAccount(page, "casuser");
        assert.equal(response.status(), 200);
        await cas.assertInnerText(page, "#login h3", "Provide Token");
        await tokenFromSms(sms, PHONE);

        const sentUsernames = [];
        for (let i = 1; i <= THRESHOLD; i++) {
            const username = randomUsername();
            sentUsernames.push(username);
            await cas.log(`Wrong token ${i}, sent with username parameter ${username}`);
            response = await submitToken(page, "000000", username);
            await cas.log(`Wrong token ${i} answered ${response.status()}`);
            assert(response.status() === 200 || response.status() === 401, `Wrong token ${i} answered ${response.status()}`);
            await cas.assertInnerText(page, "#login h3", "Provide Token");
            await cas.assertInnerText(page, "#login .alert-danger p", TOKEN_FAILURE);
            await cas.assertCookie(page, false);
            const counted = (await getJson(`${THROTTLES}?address=${ADDRESS}`)).find((record) => record.key === `${ADDRESS};casuser`);
            assert.equal(counted?.failures, i, `Wrong token ${i} counts for casuser from the address: ${JSON.stringify(counted)}`);
        }
        await cas.log("The next token is throttled for casuser, whatever username it is sent with");
        const lastUsername = randomUsername();
        sentUsernames.push(lastUsername);
        response = await submitToken(page, "000000", lastUsername);
        assert.equal(response.status(), 429);
        assert(Number(response.headers()["retry-after"]) >= 1);

        await verifyRecords(sentUsernames);

        await cas.log("casuser is refused from the address when naming the account again");
        response = await nameAccount(page, "casuser");
        assert.equal(response.status(), 429);
        await cas.assertCookie(page, false);

        await cas.log("Another user still gets a token from the same address");
        const context = await browser.createBrowserContext();
        const other = await cas.newPage(context, true);
        await other.setExtraHTTPHeaders({"X-Forwarded-For": ADDRESS});
        response = await nameAccount(other, "jdoe");
        assert.equal(response.status(), 200);
        await cas.assertInnerText(other, "#login h3", "Provide Token");
        await tokenFromSms(sms, "1234567891");
        await context.close();

        await cas.log("Unlocking the address lets casuser sign in with a new token");
        await cas.doRequest(`${THROTTLES}?address=${ADDRESS}`, "DELETE", {"Accept": "application/json"});
        sms.clear();
        response = await nameAccount(page, "casuser");
        assert.equal(response.status(), 200);
        const token = await tokenFromSms(sms, PHONE);
        response = await submitToken(page, token, randomUsername());
        assert.equal(response.status(), 200);
        await cas.assertCookie(page);
        await cas.assertInnerTextStartsWith(page, "#content div p", "You, casuser, have successfully logged in");
        const left = (await getJson(`${THROTTLES}?username=casuser`)).filter((record) => record.failures);
        assert.equal(left.length, 0, `casuser's success clears its failures: ${JSON.stringify(left)}`);
        await cas.gotoLogout(page);
    } finally {
        await cas.closeBrowser(browser);
        await sms.close();
    }
})();

/**
 * The wrong tokens count under <address>;casuser and account;casuser, three times each, and under nothing else: not
 * under the client address alone and not under any username the submissions sent.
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
    const accountRecord = casuser.find((record) => record.key === "account;casuser");
    assert(accountRecord !== undefined, `No record of casuser from every address: ${JSON.stringify(casuser)}`);
    assert.equal(accountRecord.failures, THRESHOLD);

    for (const username of sentUsernames) {
        const sent = await getJson(`${THROTTLES}?username=${username}`);
        assert.equal(sent.length, 0, `Nothing counts under ${username}: ${JSON.stringify(sent)}`);
    }
}

async function tokenFromSms(sms, phone) {
    const message = await sms.waitForMessage(phone, (msg) => msg.text.startsWith("Passwordless:"));
    sms.clear();
    return message.text.substring("Passwordless:".length).split("\n")[0];
}

function randomUsername() {
    return `guess${Math.floor(Math.random() * 1000000000)}`;
}

/**
 * Name the passwordless account on the form that asks for the user's identifier.
 */
async function nameAccount(page, username) {
    await cas.gotoLogin(page);
    await cas.type(page, "#username", username);
    const navigation = page.waitForNavigation();
    await cas.pressEnter(page);
    return navigation;
}

/**
 * Submit a token on the passwordless token form, with a username parameter added to the form.
 */
async function submitToken(page, token, username) {
    await page.evaluate((value) => {
        const input = document.createElement("input");
        input.type = "hidden";
        input.name = "username";
        input.value = value;
        document.querySelector("#fm1").appendChild(input);
    }, username);
    await cas.type(page, "#token", token);
    const [navigation] = await Promise.all([
        page.waitForNavigation(),
        page.$eval("#fm1", (form) => form.submit())
    ]);
    return navigation;
}

async function getJson(url) {
    return JSON.parse(await cas.doRequest(url, "GET", {"Accept": "application/json"}));
}
