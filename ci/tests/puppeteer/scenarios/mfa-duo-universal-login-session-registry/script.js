const cas = require("../../cas.js");
const assert = require("assert");

/**
 * Record the Duo Security callbacks the browser makes to CAS: the Universal Prompt sends the browser back to the CAS
 * login endpoint with duo_code and state, where state is the id of the transient session ticket that holds the Duo
 * Security session, since the session is kept in the ticket registry.
 */
function trackDuoCallbacks(page) {
    const callbacks = [];
    page.on("request", (request) => {
        const url = new URL(request.url());
        if (url.origin === "https://localhost:8443" && url.pathname === "/cas/login"
            && url.searchParams.has("duo_code") && url.searchParams.has("state")) {
            callbacks.push(request.url());
        }
    });
    return callbacks;
}

/**
 * Replay a Duo Security callback that was already used, from a browser without a session: the state ticket was consumed
 * by the first callback, so DuoSecurityUniversalPromptValidateLoginAction finds no Duo Security session for it and
 * refuses the callback before Duo Security is asked about the code, which ends on the multifactor unavailable page
 * without a session or a service ticket.
 */
async function verifyDuoCallbackReplay(browser, callback) {
    const state = new URL(callback).searchParams.get("state");
    await cas.log(`Replaying the Duo Security callback with state ${state}`);
    assert(state.startsWith("TST-"), `The state names a transient session ticket: ${state}`);
    const tickets = JSON.parse(await cas.doRequest(
        `https://localhost:8443/cas/actuator/ticketRegistry/query?type=TST&id=${state}&decode=true`,
        "GET", {"Accept": "application/json"}, 200));
    assert.equal(tickets.length, 0, "The state ticket is consumed by the first callback");

    const context = await browser.createBrowserContext();
    try {
        const page = await cas.newPage(context);
        const response = await cas.goto(page, callback);
        await cas.sleep(2000);
        await cas.log(`Replayed callback answered ${response.status()} at ${await page.url()}`);
        await cas.assertInnerText(page, "#content h2", "MFA Provider Unavailable");
        await cas.assertCookie(page, false);
        await cas.assertMissingParameter(page, "ticket");
    } finally {
        await context.close();
    }
}

(async () => {
    let failed = false;
    const browser = await cas.newBrowser(cas.browserOptions());
    const context = await browser.createBrowserContext();
    const duoUser = "duocode1";

    try {
        const page = await cas.newPage(context);
        const callbacks = trackDuoCallbacks(page);
        await cas.updateDuoSecurityUserStatus(duoUser);

        const service = "https://localhost:9859/anything/attributes";
        await cas.gotoLoginWithAuthnMethod(page, service, "mfa-duo");
        await cas.sleep(3000);
        await cas.logPage(page);
        await cas.loginWith(page, duoUser, "Mellon");
        await cas.sleep(4000);
        const bypassCodes = await cas.fetchDuoSecurityBypassCodes(duoUser);

        await cas.loginDuoSecurityBypassCode(page, duoUser, bypassCodes);

        await cas.sleep(4000);
        await cas.screenshot(page);

        const ticket = await cas.assertTicketParameter(page);
        const json = await cas.validateTicket(service, ticket);
        const authenticationSuccess = json.serviceResponse.authenticationSuccess;
        assert(authenticationSuccess.user === duoUser);
        assert(authenticationSuccess.attributes.duoAuthCtxTxId[0] !== undefined);
        assert(authenticationSuccess.attributes.duoAuthCtxAccessDeviceIp[0] !== undefined);
        assert(authenticationSuccess.attributes.authnContextClass[0] === "mfa-duo");
        assert(authenticationSuccess.attributes.duoAuthCtxFactor[0] === "bypass_code");
        assert(authenticationSuccess.attributes.duoAuthCtxReason[0] === "valid_passcode");
        assert(authenticationSuccess.attributes.duoAuthResultStatus[0] === "allow");
        assert(authenticationSuccess.attributes.duoAuthResult[0] === "allow");
        assert(authenticationSuccess.attributes.duoAud[0] !== undefined);
        assert(authenticationSuccess.attributes.duoIat[0] !== undefined);
        assert(authenticationSuccess.attributes.duoPreferredUsername[0] === duoUser);
        assert(authenticationSuccess.attributes.userAgent[0] !== undefined);
        assert(authenticationSuccess.attributes.duoSub[0] === duoUser);
        assert(authenticationSuccess.attributes.username[0] === duoUser);
        assert(authenticationSuccess.attributes["first-name"][0] === "Apereo");
        assert(authenticationSuccess.attributes["last-name"][0] === "CAS");
        assert(authenticationSuccess.attributes["email"][0] === "casuser@example.org");

        assert.equal(callbacks.length, 1, `Duo Security calls CAS back once: ${callbacks}`);
        await verifyDuoCallbackReplay(browser, callbacks[0]);

        await cas.gotoLogin(page);
        await cas.assertInnerText(page, "#content div h2", "Log In Successful");
        await cas.assertCookie(page);
        await cas.gotoLogout(page);

        await cas.log("Testing an application that requires a POST response type...");
        await cas.gotoLogin(page, "https://localhost:9859/anything/postservice");
        await cas.loginWith(page, duoUser, "Mellon");
        await cas.sleep(7000);
        await cas.loginDuoSecurityBypassCode(page, duoUser, bypassCodes);
        await cas.sleep(6000);
        await cas.screenshot(page);
        await cas.logPage(page);
        let content = await cas.textContent(page, "body");
        let payload = JSON.parse(content);
        assert(payload.form.ticket !== undefined);
        assert(payload.method === "POST");
        await cas.gotoLogout(page);

        await cas.log("Testing an application that requires a POST response type as a parameter..");
        await cas.gotoLogin(page, "https://localhost:9859/anything/postmethod", 8443, false, "POST");
        await cas.loginWith(page, duoUser, "Mellon");
        await cas.sleep(5000);
        await cas.loginDuoSecurityBypassCode(page, duoUser, bypassCodes);
        await cas.sleep(5000);
        await cas.screenshot(page);
        await cas.logPage(page);
        content = await cas.textContent(page, "body");
        payload = JSON.parse(content);
        assert(payload.form.ticket !== undefined);
        assert(payload.method === "POST");
        await cas.gotoLogout(page);
    } catch (e) {
        failed = true;
        throw e;
    } finally {
        await context.close();
        await cas.closeBrowser(browser);
        if (!failed) {
            await process.exit(0);
        }
    }
})();
