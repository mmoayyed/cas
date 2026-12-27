const assert = require("assert");
const querystring = require("querystring");
const cas = require("../../cas.js");

const ACTUATOR = "https://localhost:8443/cas/actuator";
const TICKETS = "https://localhost:8443/cas/v1/tickets";
const SERVICE = "https://localhost:9859/anything/jpa-no-cleaner";
const JSON_HEADERS = {"Accept": "application/json"};

/*
 * Ticket-granting tickets live 15 seconds and service tickets 5 seconds. The ticket registry cleaner is off, while its
 * schedule would run it every 2 seconds from the first second if the schedule were honoured anyway, so any expired row
 * that is gone without being looked up was removed by a cleaner that should not have run.
 */
const TGT_LIFETIME = 15000;
const ST_LIFETIME = 5000;

async function request(url, method, statusCode, body = undefined) {
    const headers = {...JSON_HEADERS, "Content-Type": "application/x-www-form-urlencoded"};
    if (body !== undefined) {
        headers["Content-Length"] = Buffer.byteLength(body);
    }
    return cas.doRequest(url, method, headers, statusCode, body);
}

async function createTicketGrantingTicket() {
    const tgt = await request(TICKETS, "POST", 201, querystring.stringify({username: "casuser", password: "Mellon"}));
    assert(tgt.startsWith("TGT-"), `Not a ticket-granting ticket: ${tgt}`);
    return tgt;
}

async function createServiceTicket(tgt) {
    const st = await request(`${TICKETS}/${tgt}`, "POST", 200, querystring.stringify({service: SERVICE}));
    assert(st.startsWith("ST-"), `Not a service ticket: ${st}`);
    return st;
}

/**
 * The single sign-on sessions the endpoint lists, which leaves out expired ones, and the number of ticket-granting
 * ticket rows the JPA registry counts, expired or not.
 */
async function ssoSessions() {
    const body = JSON.parse(await cas.doRequest(`${ACTUATOR}/ssoSessions?type=ALL`, "GET", JSON_HEADERS, 200));
    const active = body.activeSsoSessions.map((session) => session.ticket_granting_ticket);
    await cas.log(`Active sessions: ${active}, ticket-granting ticket rows: ${body.totalSsoSessions}`);
    return {active: active, rows: body.totalSsoSessions};
}

async function queryTicket(type, id) {
    return JSON.parse(await cas.doRequest(`${ACTUATOR}/ticketRegistry/query?type=${type}&id=${id}&decode=true`, "GET", JSON_HEADERS, 200));
}

/**
 * Run the cleaner on demand: it answers how many tickets the registry held before it ran, and how many it removed.
 */
async function clean() {
    const result = JSON.parse(await cas.doRequest(`${ACTUATOR}/ticketRegistry/clean`, "DELETE", JSON_HEADERS, 200));
    await cas.log(`Cleaner on demand: ${JSON.stringify(result)}`);
    return result;
}

(async () => {
    await cas.log("Removing the sessions and expired tickets of an earlier attempt");
    await cas.doRequest(`${ACTUATOR}/ssoSessions?type=ALL&from=0&count=100000`, "DELETE", JSON_HEADERS, 200);
    await clean();
    const baseline = await clean();
    assert.equal(baseline.removed, 0);
    let sessions = await ssoSessions();
    assert.equal(sessions.active.length, 0);
    assert.equal(sessions.rows, 0);

    await cas.separator();
    const expiringTgt = await createTicketGrantingTicket();
    const untouchedTgt = await createTicketGrantingTicket();
    const created = Date.now();
    await cas.log(`Sessions ${expiringTgt} and ${untouchedTgt}`);

    /*
     * A session keeps one service ticket per service: issuing another one for the same service removes the earlier
     * one, so the ticket that is left to expire is issued after the one that is validated.
     */
    const validSt = await createServiceTicket(expiringTgt);
    let json = await cas.validateTicket(SERVICE, validSt);
    assert.equal(json.serviceResponse.authenticationSuccess.user, "casuser");
    const expiringSt = await createServiceTicket(expiringTgt);
    await cas.log(`Service ticket ${validSt} was validated, ${expiringSt} is left to expire`);
    sessions = await ssoSessions();
    assert.deepEqual([...sessions.active].sort(), [expiringTgt, untouchedTgt].sort());
    assert.equal(sessions.rows, 2);
    assert.equal((await queryTicket("ST", expiringSt)).length, 1);

    await cas.log("Waiting for the service ticket to expire while its session lives");
    await cas.sleep(ST_LIFETIME + 2000);
    assert.equal((await queryTicket("ST", expiringSt)).length, 0, "An expired service ticket is not returned by a query");
    json = await cas.validateTicket(SERVICE, expiringSt);
    assert.equal(json.serviceResponse.authenticationFailure.code, "INVALID_TICKET");
    assert(json.serviceResponse.authenticationFailure.description.includes(expiringSt));
    assert.equal((await ssoSessions()).active.length, 2);

    await cas.log("Waiting for both sessions to expire");
    await cas.sleep(Math.max(0, created + TGT_LIFETIME + 3000 - Date.now()));
    sessions = await ssoSessions();
    assert.equal(sessions.active.length, 0, "Expired sessions are not listed");
    assert.equal(sessions.rows, 2, "Without the cleaner, the rows of the expired sessions remain");
    assert.equal((await queryTicket("TGT", expiringTgt)).length, 0, "An expired ticket-granting ticket is not returned by a query");

    await cas.log("An expired session cannot be used, and looking it up removes it");
    let body = await request(`${TICKETS}/${expiringTgt}`, "POST", 404, querystring.stringify({service: SERVICE}));
    assert(body.includes("could not be found or is considered invalid"));
    body = await request(`${TICKETS}/${expiringTgt}`, "GET", 404);
    assert(body.includes("Ticket could not be found"));
    await cas.sleep(3000);
    sessions = await ssoSessions();
    assert.equal(sessions.active.length, 0);
    assert.equal(sessions.rows, 1, "Only the row of the session nobody looked up remains");

    await cas.separator();
    await cas.log("The cleaner run on demand removes the expired session nobody looked up");
    const cleaned = await clean();
    assert.equal(cleaned.total, baseline.total + 1);
    assert.equal(cleaned.removed, 1);
    sessions = await ssoSessions();
    assert.equal(sessions.rows, 0);
    await request(`${TICKETS}/${untouchedTgt}`, "GET", 404);
})();
