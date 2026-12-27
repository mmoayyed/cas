const assert = require("assert");
const cas = require("../../cas.js");

const ACTUATOR = "https://localhost:8443/cas/actuator";
const JSON_HEADERS = {"Accept": "application/json"};
const REFUSED = "You cannot log in at this time, since you have another active single sign-on session in progress";

/*
 * casuser and CASUSER are two accounts of the static users, whose ids differ only in case. The Redis ticket registry
 * keeps the sessions of both in the same sorted set, CAS_PRINCIPAL:<lower-cased user id> (tickets are not encrypted
 * here), so counting, querying and removing by user id match every spelling, while the sessions it hands out for a user
 * id are those of that exact id. The unique principal policy allows one session before a sign-in and counts the
 * sessions of every spelling.
 */
async function redis(...args) {
    return cas.dockerExec("redis_server_master", ["redis-cli", ...args]);
}

async function sessionsOf(username) {
    const body = await cas.doRequest(`${ACTUATOR}/ssoSessions/users/${username}`, "GET", JSON_HEADERS, 200);
    const sessions = JSON.parse(body).activeSsoSessions;
    await cas.log(`Sessions of ${username}: ${JSON.stringify(sessions.map((session) => [session.authenticated_principal, session.ticket_granting_ticket]))}`);
    assert(sessions.every((session) => session.authenticated_principal === username),
        `Only the sessions of ${username} exactly are listed`);
    return sessions.map((session) => session.ticket_granting_ticket).sort();
}

async function queryTicketGrantingTickets(username) {
    const body = await cas.doRequest(`${ACTUATOR}/ticketRegistry/query?type=TGT&principal=${username}&decode=true`, "GET", JSON_HEADERS, 200);
    return JSON.parse(body);
}

async function assertPrincipalIndex(expected) {
    assert.equal(await redis("ZCARD", "CAS_PRINCIPAL:casuser"), `${expected}`);
    assert.equal(await redis("ZCOUNT", "CAS_PRINCIPAL:casuser", `${Math.floor(Date.now() / 1000)}`, "+inf"), `${expected}`);
    assert.equal(await redis("EXISTS", "CAS_PRINCIPAL:CASUSER", "CAS_PRINCIPAL_TICKETS:CASUSER"), "0");
}

async function deleteSessionsOf(username) {
    const body = JSON.parse(await cas.doRequest(`${ACTUATOR}/ssoSessions/users/${username}`, "DELETE", JSON_HEADERS, 200));
    await cas.log(`Removed sessions of ${username}: ${JSON.stringify(body)}`);
    return body;
}

async function signIn(context, username) {
    const page = await cas.newPage(context);
    await cas.gotoLogin(page);
    await cas.loginWith(page, username, "Mellon");
    await cas.sleep(1000);
    return page;
}

(async () => {
    await deleteSessionsOf("casuser");
    await deleteSessionsOf("CASUSER");
    await assertPrincipalIndex(0);

    const browser = await cas.newBrowser(cas.browserOptions());
    const contexts = [];
    try {
        for (let i = 0; i < 4; i++) {
            contexts.push(await browser.createBrowserContext());
        }
        await cas.separator();
        await cas.log("casuser signs in, then CASUSER, each with a session of their own");
        const lower = await signIn(contexts[0], "casuser");
        await cas.assertCookie(lower);
        const upper = await signIn(contexts[1], "CASUSER");
        await cas.assertCookie(upper);

        const lowerSessions = await sessionsOf("casuser");
        const upperSessions = await sessionsOf("CASUSER");
        assert.equal(lowerSessions.length, 1);
        assert.equal(upperSessions.length, 1);
        assert.notEqual(lowerSessions[0], upperSessions[0]);
        assert.deepEqual(await sessionsOf("CasUser"), [], "A third spelling has no session of its own");
        await assertPrincipalIndex(2);

        await cas.log("Querying by user id matches every spelling");
        for (const username of ["casuser", "CASUSER", "CasUser"]) {
            const tickets = await queryTicketGrantingTickets(username);
            assert.deepEqual(tickets.map((ticket) => ticket.id).sort(), [...lowerSessions, ...upperSessions].sort(),
                `Tickets queried for ${username}`);
        }

        await cas.separator();
        await cas.log("Counting by user id matches every spelling: a second session of casuser is refused");
        const refused = await signIn(contexts[2], "casuser");
        await cas.assertInnerTextStartsWith(refused, "#loginErrorsPanel p", REFUSED);
        await cas.assertCookie(refused, false);
        assert.deepEqual(await sessionsOf("casuser"), lowerSessions);
        await assertPrincipalIndex(2);

        await cas.separator();
        await cas.log("Removing the sessions of CASUSER through the endpoint leaves those of casuser alone");
        const removed = await deleteSessionsOf("CASUSER");
        assert(upperSessions[0] in removed, `The session of CASUSER is removed: ${JSON.stringify(removed)}`);
        assert(!(lowerSessions[0] in removed), "The session of casuser is not removed");
        assert.deepEqual(await sessionsOf("CASUSER"), []);
        assert.deepEqual(await sessionsOf("casuser"), lowerSessions);
        await assertPrincipalIndex(1);
        await cas.gotoLogin(upper);
        await cas.assertVisibility(upper, "#username");
        await cas.gotoLogin(lower);
        await cas.assertInnerText(lower, "#content div h2", "Log In Successful");

        await cas.log("With one session counted again, casuser signs in from another browser");
        const another = await signIn(contexts[3], "casuser");
        await cas.assertCookie(another);
        assert.equal((await sessionsOf("casuser")).length, 2);
        await assertPrincipalIndex(2);

        await cas.separator();
        await cas.log("Removing the sessions of casuser removes every session and the principal index");
        await deleteSessionsOf("casuser");
        assert.deepEqual(await sessionsOf("casuser"), []);
        assert.equal((await queryTicketGrantingTickets("casuser")).length, 0);
        await assertPrincipalIndex(0);
        assert.equal(await redis("EXISTS", "CAS_PRINCIPAL:casuser", "CAS_PRINCIPAL_TICKETS:casuser"), "0");
    } finally {
        for (const context of contexts) {
            await context.close();
        }
        await cas.closeBrowser(browser);
    }
})();
