const cas = require("../../cas.js");
const assert = require("assert");
const crypto = require("crypto");

const ACTUATOR = "https://localhost:8443/cas/actuator";
const OAUTH_REDIRECT_URI = "https://localhost:9859/anything/oauth";

/**
 * Redeems an authorization code of the OAuth client, which leaves a transient session ticket in the registry that records
 * the tokens issued from the code (with cas.authn.oauth.code.remove-related-access-tokens): "TST-" and the SHA-256 of the
 * code, in hex. It is not an HTTP session.
 *
 * @param page the page, with a single sign-on session
 * @returns the id of the transient session ticket
 */
async function redeemAuthorizationCode(page) {
    await cas.goto(page, "https://localhost:8443/cas/oauth2.0/authorize?client_id=client&response_type=code"
        + `&redirect_uri=${OAUTH_REDIRECT_URI}&state=tst`);
    await cas.sleep(2000);
    if (await cas.isVisible(page, "#username")) {
        await cas.loginWith(page);
        await cas.sleep(2000);
    }
    await cas.assertPageUrlStartsWith(page, OAUTH_REDIRECT_URI);
    const code = await cas.assertParameter(page, "code");
    const params = new URLSearchParams({client_id: "client", client_secret: "secret", grant_type: "authorization_code",
        redirect_uri: OAUTH_REDIRECT_URI, code: code});
    await cas.doPost(`https://localhost:8443/cas/oauth2.0/token?${params}`, "", {"Content-Type": "application/json"},
        (res) => assert(res.data.access_token !== undefined),
        (error) => {
            throw `Token request failed: ${error}`;
        });
    return `TST-${crypto.createHash("sha256").update(code).digest("hex")}`;
}

/**
 * The transient session ticket as the ticket registry endpoint reads it back, decoded.
 *
 * @param ticketId the ticket id
 * @returns the ticket, or undefined when the registry has none with that id
 */
async function findTransientSessionTicket(ticketId) {
    const body = await cas.doRequest(`${ACTUATOR}/ticketRegistry/query?type=TST&id=${ticketId}&decode=true`, "GET", {
        "Accept": "application/json",
        "Content-Type": "application/x-www-form-urlencoded"
    }, 200);
    await cas.log(`Ticket ${ticketId}: ${body}`);
    return JSON.parse(body).find((ticket) => ticket.id === ticketId);
}

/**
 * Spring Session kept on the ticket registry serves only transient session tickets marked as HTTP sessions: a ticket
 * that records something else is not found as a session, not deleted as one, and a session cookie that names it starts a
 * new session instead of taking it over.
 *
 * @param page the page, with a single sign-on session
 */
async function verifyOtherTransientSessionTicketsAreNotSessions(page) {
    const ticketId = await redeemAuthorizationCode(page);
    const ticket = await findTransientSessionTicket(ticketId);
    assert(ticket !== undefined, `Redeeming a code must leave ${ticketId} in the registry`);
    const properties = JSON.stringify(ticket.properties);
    assert(!JSON.stringify(ticket).includes("httpSession"), "The ticket must not be marked as an HTTP session");

    await cas.log("The sessions endpoint does not find the ticket, and does not delete it");
    await cas.doRequest(`${ACTUATOR}/sessions/${ticketId}`, "GET", {"Accept": "application/json"}, 404);
    await cas.doRequest(`${ACTUATOR}/sessions/${ticketId}`, "DELETE", {"Accept": "application/json"}, 204);
    const kept = await findTransientSessionTicket(ticketId);
    assert(kept !== undefined, "Deleting a session must not delete a ticket that is not one");
    assert.equal(JSON.stringify(kept.properties), properties);

    await cas.log("A session cookie that names the ticket starts a new session and leaves the ticket as it was");
    await cas.log("Without a single sign-on session, so that the login form starts a flow and with it a session");
    const forged = Buffer.from(ticketId, "utf8").toString("base64");
    await page.deleteCookie({name: "TGC", url: "https://localhost:8443/cas/"});
    await page.deleteCookie({name: "SESSION", url: "https://localhost:8443/cas/"});
    await page.setCookie({name: "SESSION", value: forged, url: "https://localhost:8443/cas/", path: "/cas/", secure: true, httpOnly: true});
    await cas.gotoLogin(page);
    await cas.sleep(1000);
    const sessionCookies = (await page.cookies("https://localhost:8443/cas/")).filter((cookie) => cookie.name === "SESSION");
    await cas.log(`Session cookies: ${sessionCookies.map((cookie) => cookie.value).join(", ")}`);
    const sessionCookie = sessionCookies.find((cookie) => cookie.value !== forged);
    assert(sessionCookie !== undefined, "A new session must be started rather than the ticket taken over");
    const sessionId = await cas.base64Decode(sessionCookie.value);
    await cas.log(`New session ${sessionId}`);
    assert.notEqual(sessionId, ticketId);
    const unchanged = await findTransientSessionTicket(ticketId);
    assert(unchanged !== undefined, "The ticket must be kept");
    assert.equal(JSON.stringify(unchanged.properties), properties, "The ticket must be left as it was");
    assert(!JSON.stringify(unchanged).includes("httpSession"), "The ticket must not become an HTTP session");
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    const service = "https://localhost:9859/anything/cas";
    await cas.gotoLogin(page, service);
    const consumedExecution = await cas.elementValue(page, "input[name=execution]");

    await cas.loginWith(page);
    await cas.logPage(page);
    await cas.assertTicketParameter(page);

    await cas.log("Replaying a flow execution that has already completed must not log the user in");
    await page.deleteCookie({name: "TGC", url: "https://localhost:8443/cas/"});
    await page.evaluate((execution, target) => {
        const form = document.createElement("form");
        form.method = "post";
        form.action = `https://localhost:8443/cas/login?service=${encodeURIComponent(target)}`;
        const fields = {username: "casuser", password: "Mellon", execution: execution, _eventId: "submit", geolocation: ""};
        Object.entries(fields).forEach(([name, value]) => {
            const input = document.createElement("input");
            input.type = "hidden";
            input.name = name;
            input.value = value;
            form.appendChild(input);
        });
        document.body.appendChild(form);
        form.submit();
    }, consumedExecution, service);
    await cas.sleep(3000);
    await cas.logPage(page);
    assert(page.url().startsWith("https://localhost:8443/cas/login"), `Replay must stay on the login page, but page is at ${page.url()}`);
    await cas.assertTicketParameter(page, false);
    await cas.assertVisibility(page, "#username");
    await cas.assertCookie(page, false);

    await cas.gotoLogin(page);
    const sessionCookie = await cas.containsCookie(page, "SESSION");
    await cas.log(`Found session cookie ${sessionCookie.name}`);
    const cookieValue = await cas.base64Decode(sessionCookie.value);
    await cas.log(`Session cookie value ${cookieValue}`);
    await cas.sleep(1000);
    await cas.doGet(`https://localhost:8443/cas/actuator/sessions/${cookieValue}`,
        (res) => {
            assert(res.data.id !== undefined);
            assert(res.data.creationTime !== undefined);
            assert(res.data.lastAccessedTime !== undefined);
            assert(res.data.attributeNames[0] === "webflowConversationContainer");
        }, (error) => {
            throw error;
        }, {"Content-Type": "application/json"});

    await cas.separator();
    await verifyOtherTransientSessionTicketsAreNotSessions(page);
    await cas.closeBrowser(browser);
})();
