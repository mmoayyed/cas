const assert = require("assert");
const cas = require("../../cas.js");
const querystring = require("querystring");
const crypto = require("crypto");

async function verifySsoSessions() {
    const formData = {
        username: "casuser",
        password: "Mellon"
    };
    const postData = querystring.stringify(formData);
    for (let i = 0; i < 10; i++) {
        const tgt = await executeRequest("https://localhost:8443/cas/v1/tickets", "POST",
            201, "application/x-www-form-urlencoded", postData);
        assert(tgt !== undefined);
    }

    const baseUrl = "https://localhost:8443/cas/actuator/ssoSessions";
    await cas.doGet(`${baseUrl}/users/casuser`, (res) => {
        assert(res.status === 200);
        assert(Object.keys(res.data.activeSsoSessions).length > 1);
    }, (err) => {
        throw err;
    });
}

/**
 * The ticket counts of the statistics endpoint on one node: the total, the sessions and service tickets, and the count of
 * each ticket type by prefix. Hazelcast counts each ticket map with one call, and the map is shared by the cluster.
 */
async function ticketStatistics(port) {
    const statistics = JSON.parse(await cas.doRequest(`https://localhost:${port}/cas/actuator/statistics`, "GET",
        {"Accept": "application/json"}, 200));
    const byType = Object.fromEntries(statistics.ticketsByType.map((type) => [type.prefix, type.count]));
    const sumOf = (kind) => statistics.ticketsByType
        .filter((type) => type.kind === kind)
        .reduce((total, type) => total + type.count, 0);
    assert.equal(statistics.tickets, Object.values(byType).reduce((total, count) => total + count, 0), JSON.stringify(statistics));
    assert.equal(statistics.sessions, sumOf("session"), JSON.stringify(statistics));
    assert.equal(statistics.serviceTickets, sumOf("service"), JSON.stringify(statistics));
    return {tickets: statistics.tickets, sessions: statistics.sessions, serviceTickets: statistics.serviceTickets, byType};
}

/**
 * Both nodes count the same tickets: the ten ticket-granting tickets created over REST at least (a retried run adds more),
 * and no service tickets, since the one issued at login was validated and the browser session was logged out. Each node
 * keeps its counts for 15 seconds, so the comparison is retried until both have counted afresh.
 */
async function verifyTicketStatistics() {
    let first = undefined;
    let second = undefined;
    for (let attempt = 1; attempt <= 12; attempt++) {
        first = await ticketStatistics(8443);
        second = await ticketStatistics(8444);
        await cas.log(`Ticket counts on 8443: ${JSON.stringify(first)}; on 8444: ${JSON.stringify(second)}`);
        if ((first.byType["TGT"] ?? 0) >= 10 && first.serviceTickets === 0
            && JSON.stringify(first) === JSON.stringify(second)) {
            return;
        }
        await cas.sleep(5000);
    }
    assert((first.byType["TGT"] ?? 0) >= 10, `Ticket-granting tickets created over REST must be counted: ${JSON.stringify(first)}`);
    assert.equal(first.serviceTickets, 0, `No service ticket may be left: ${JSON.stringify(first)}`);
    assert.deepStrictEqual(second, first, "Both nodes must count the same tickets");
}

async function executeRequest(url, method, statusCode,
    contentType = "application/x-www-form-urlencoded", requestBody = undefined) {
    return cas.doRequest(url, method,
        {
            "Accept": "application/json",
            "Content-Length": requestBody === undefined ? 0 : Buffer.byteLength(requestBody),
            "Content-Type": contentType
        },
        statusCode, requestBody);
}

const MCP_ADMIN = `Basic ${btoa("mcpadmin:Mellon")}`;
const MCP_AUDITOR = `Basic ${btoa("mcpauditor:Mellon")}`;

/**
 * The JSON-RPC error code CasMcpSessionBindingFilter answers with when a request names a session that is not bound to its
 * user, or no longer bound at all.
 */
const BINDING_REFUSAL = -32001;

let mcpRequestId = 0;

function mcpEndpoint(port) {
    return `https://localhost:${port}/cas/mcp`;
}

function mcpHeaders(authorization, sessionId) {
    const headers = {
        "Content-Type": "application/json",
        "Accept": "application/json, text/event-stream"
    };
    if (authorization !== undefined) {
        headers["Authorization"] = authorization;
    }
    if (sessionId !== undefined) {
        headers["Mcp-Session-Id"] = sessionId;
    }
    return headers;
}

function jsonRpc(method, params) {
    mcpRequestId++;
    return JSON.stringify({jsonrpc: "2.0", id: mcpRequestId, method: method, params: params});
}

/**
 * The reference CAS lists and ends an MCP session by: "mcp:" and the first 16 hex digits of the SHA-256 of its id.
 */
function mcpSessionReference(sessionId) {
    return `mcp:${crypto.createHash("sha256").update(sessionId).digest("hex").substring(0, 16)}`;
}

/**
 * Posts a JSON-RPC message to the MCP endpoint of a node and answers its status and body, whatever the status.
 */
async function mcpRequest(port, authorization, sessionId, method, params) {
    let status = undefined;
    const body = await cas.doRequest(mcpEndpoint(port), "POST", mcpHeaders(authorization, sessionId), 0,
        jsonRpc(method, params), async (res) => {
            status = res.statusCode;
        });
    return {status: status, body: body};
}

async function mcpInitialize(port, authorization) {
    let sessionId = undefined;
    const body = await cas.doRequest(mcpEndpoint(port), "POST", mcpHeaders(authorization), 200,
        jsonRpc("initialize", {
            protocolVersion: "2025-11-25",
            capabilities: {},
            clientInfo: {name: "cas-puppeteer", version: "1.0.0"}
        }),
        async (res) => {
            sessionId = res.headers["mcp-session-id"];
        });
    assert(JSON.parse(body).result.capabilities.tools !== undefined, body);
    assert(sessionId !== undefined, "MCP session id must be returned");
    await cas.doRequest(mcpEndpoint(port), "POST", mcpHeaders(authorization, sessionId), 202,
        JSON.stringify({jsonrpc: "2.0", method: "notifications/initialized"}));
    return sessionId;
}

async function mcpSend(port, authorization, sessionId, method, params) {
    const response = await mcpRequest(port, authorization, sessionId, method, params);
    assert.equal(response.status, 200, response.body);
    const events = response.body.split(/\r?\n/)
        .filter((line) => line.startsWith("data:"))
        .map((line) => line.substring("data:".length).trim());
    assert(events.length > 0, `No server-sent event found in ${response.body}`);
    const message = JSON.parse(events[events.length - 1]);
    assert(message.error === undefined, `Unexpected error: ${JSON.stringify(message.error)}`);
    return message.result;
}

function assertRefusedByBinding(body) {
    const error = JSON.parse(body).error;
    assert.equal(error.code, BINDING_REFUSAL, body);
    assert.equal(error.message, "Session not found", body);
}

async function mcpSessions(port) {
    return JSON.parse(await cas.doRequest(`https://localhost:${port}/cas/actuator/mcpSessions`, "GET",
        {"Accept": "application/json"}, 200));
}

/**
 * Calls geolocateAddress, a read-only tool that calls a system outside of CAS and is therefore limited per caller and tool
 * (cas.mcp.tool-calls-per-minute=2 here). Without a geolocation service it answers with a reason, which is fine here.
 */
async function geolocate(port, sessionId) {
    const result = await mcpSend(port, MCP_ADMIN, sessionId, "tools/call",
        {name: "geolocateAddress", arguments: {address: "192.0.2.10"}});
    const text = result.content[0].text;
    await cas.log(`geolocateAddress on ${port}: ${text}`);
    return {refused: result.isError === true, text: text};
}

/**
 * Calls geolocateAddress, waiting first for calls left in the last minute by an earlier in-process attempt of this script
 * to stop counting.
 */
async function geolocateWhenAdmitted(port, sessionId) {
    for (let attempt = 1; attempt <= 3; attempt++) {
        const call = await geolocate(port, sessionId);
        if (!call.refused) {
            return call;
        }
        assert(call.text.includes("Too many calls of geolocateAddress"), call.text);
        const seconds = Number(/try again in (\d+) seconds/.exec(call.text)?.[1] ?? 60);
        await cas.log(`Calls of an earlier attempt still count; waiting ${seconds} seconds`);
        await cas.sleep((seconds + 1) * 1000);
    }
    throw new Error("geolocateAddress was never admitted");
}

/**
 * A request without credentials is never counted as a failed authentication: it is answered with 401, or with 429 while
 * the client address is throttled, by failures an earlier in-process attempt of this script left in the registry.
 */
async function waitUntilMcpIsNotThrottled(port) {
    for (let attempt = 1; attempt <= 15; attempt++) {
        const response = await mcpRequest(port, undefined, undefined, "initialize", {});
        if (response.status === 401) {
            return;
        }
        assert.equal(response.status, 429, response.body);
        await cas.log(`MCP requests to ${port} are still throttled; waiting...`);
        await cas.sleep(2000);
    }
    throw new Error(`MCP requests to ${port} are still throttled`);
}

/**
 * MCP state shared by both nodes through Hazelcast: session bindings (transient session tickets TST-mcpsession-*) and
 * the calls of a caller to a tool (TST-mcpcalls-*) in the encrypted ticket registry, and the failed authentications of a
 * client address as throttle records in the Hazelcast throttle store. Transport sessions stay in the memory of the node
 * that started them, so a cluster still needs sticky routing; what is shared is who a session belongs to, whether it was
 * ended, and the counts.
 */
async function verifyMcpAcrossNodes() {
    await cas.separator();
    await waitUntilMcpIsNotThrottled(8443);
    await waitUntilMcpIsNotThrottled(8444);

    await cas.log("An MCP session started on 8443 is listed, by its reference, on 8444");
    const sessionId = await mcpInitialize(8443, MCP_ADMIN);
    const reference = mcpSessionReference(sessionId);
    assert((await mcpSend(8443, MCP_ADMIN, sessionId, "tools/list", {})).tools.length > 0);
    const sessions = await mcpSessions(8444);
    await cas.log(`MCP sessions listed on 8444: ${JSON.stringify(sessions)}`);
    const listed = sessions.find((session) => session.reference === reference);
    assert(listed !== undefined, `Session ${reference} must be listed on 8444: ${JSON.stringify(sessions)}`);
    assert.equal(listed.user, "mcpadmin");
    assert(!JSON.stringify(sessions).includes(sessionId), "Session ids must never be listed");

    await cas.log("On 8444, another user who names the session is refused by its binding");
    const stranger = await mcpRequest(8444, MCP_AUDITOR, sessionId, "tools/list", {});
    assert.equal(stranger.status, 404, stranger.body);
    assertRefusedByBinding(stranger.body);

    /*
     * The binding filter lets the owner through, as the binding is read from the registry; the Streamable HTTP transport of
     * 8444 does not hold the session and answers 404 itself, with a JSON-RPC error of its own ("Session not found: <id>").
     */
    await cas.log("On 8444, its own user passes the binding, but the transport session lives on 8443 only");
    const owner = await mcpRequest(8444, MCP_ADMIN, sessionId, "tools/list", {});
    await cas.log(`Owner on 8444: ${owner.status} ${owner.body}`);
    assert.equal(owner.status, 404, owner.body);
    const ownerError = owner.body.length > 0 ? JSON.parse(owner.body).error : undefined;
    assert(ownerError?.code !== BINDING_REFUSAL,
        `The binding shared through the registry must let the owner through on 8444: ${owner.body}`);
    assert((await mcpSend(8443, MCP_ADMIN, sessionId, "tools/list", {})).tools.length > 0);

    await cas.separator();
    await cas.log("Tool calls of one caller are limited across both nodes");
    const otherSessionId = await mcpInitialize(8444, MCP_ADMIN);
    await geolocateWhenAdmitted(8443, sessionId);
    await geolocateWhenAdmitted(8443, sessionId);
    const limited = await geolocate(8444, otherSessionId);
    assert(limited.refused, `The third call within a minute must be refused on 8444, which counted none: ${limited.text}`);
    assert(limited.text.includes("Too many calls of geolocateAddress"), limited.text);

    await cas.separator();
    await cas.log("The session started on 8443 is ended on 8444, and 8443 then refuses it");
    const ended = JSON.parse(await cas.doRequest(`https://localhost:8444/cas/actuator/mcpSessions/${encodeURIComponent(reference)}`,
        "DELETE", {"Accept": "application/json"}, 200));
    assert.equal(ended.reference, reference);
    assert.equal(ended.user, "mcpadmin");
    await cas.doRequest(`https://localhost:8444/cas/actuator/mcpSessions/${encodeURIComponent(reference)}`,
        "DELETE", {"Accept": "application/json"}, 404);
    assert((await mcpSessions(8443)).every((session) => session.reference !== reference));
    const refused = await mcpRequest(8443, MCP_ADMIN, sessionId, "tools/list", {});
    assert.equal(refused.status, 404, refused.body);
    assertRefusedByBinding(refused.body);
    assert((await mcpSessions(8443)).some((session) => session.reference === mcpSessionReference(otherSessionId)));

    await cas.separator();
    await cas.log("Waiting for failed MCP authentications of earlier attempts to leave the 10-second throttling range...");
    await cas.sleep(11000);
    await cas.log("Failed authentications are counted across both nodes: two on 8443 and one on 8444 reach the threshold of 3");
    const guessing = `Basic ${btoa("mcpadmin:bad-password")}`;
    assert.equal((await mcpRequest(8443, guessing, undefined, "initialize", {})).status, 401);
    assert.equal((await mcpRequest(8443, guessing, undefined, "initialize", {})).status, 401);
    assert.equal((await mcpRequest(8444, guessing, undefined, "initialize", {})).status, 401);
    for (const port of [8443, 8444]) {
        let retryAfter = undefined;
        await cas.doRequest(mcpEndpoint(port), "POST", mcpHeaders(MCP_ADMIN), 429, jsonRpc("initialize", {}),
            async (res) => {
                retryAfter = res.headers["retry-after"];
            });
        await cas.log(`Node ${port} asks to retry after ${retryAfter} seconds`);
        assert(Number(retryAfter) > 0 && Number(retryAfter) <= 10, `Unexpected Retry-After: ${retryAfter}`);
    }
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    const response = await cas.gotoLogin(page, "https://localhost:9859/anything/cas");
    assert(response.ok(), `Login page returned HTTP ${response.status()}`);
    await cas.loginWith(page);
    await cas.sleep(1000);
    const ticket = await cas.assertTicketParameter(page);

    await cas.log("The service ticket from node 8443 validates once on node 8444, and is gone from both afterwards");
    const validation = await cas.validateTicket("https://localhost:9859/anything/cas", ticket, "JSON", 8444);
    assert.equal(validation.serviceResponse.authenticationSuccess?.user, "casuser", JSON.stringify(validation));
    const replay = await cas.validateTicket("https://localhost:9859/anything/cas", ticket, "JSON", 8444);
    assert.equal(replay.serviceResponse.authenticationFailure?.code, "INVALID_TICKET", JSON.stringify(replay));
    const replayOnFirstNode = await cas.validateTicket("https://localhost:9859/anything/cas", ticket, "JSON", 8443);
    assert.equal(replayOnFirstNode.serviceResponse.authenticationFailure?.code, "INVALID_TICKET", JSON.stringify(replayOnFirstNode));

    await cas.gotoLogin(page);
    await cas.assertCookie(page);

    await cas.goto(page, "https://localhost:8443/cas/actuator/health");
    await cas.sleep(1000);
    await cas.doGet("https://localhost:8443/cas/actuator/health",
        (res) => {
            assert(res.data.components.hazelcast !== undefined);
            assert(res.data.components.memory !== undefined);
            assert(res.data.components.ping !== undefined);

            assert(res.data.components.hazelcast.status !== undefined);
            assert(res.data.components.hazelcast.details !== undefined);

            const details = res.data.components.hazelcast.details;
            assert(details.name === "HazelcastHealthIndicator");
            assert(details.proxyGrantingTicketsCache !== undefined);
            assert(details.ticketGrantingTicketsCache !== undefined);
            assert(details.proxyTicketsCache !== undefined);
            assert(details.serviceTicketsCache !== undefined);
            assert(details.transientSessionTicketsCache !== undefined);
        }, (error) => {
            throw error;
        }, { "Content-Type": "application/json" });

    await cas.goto(page, "https://localhost:8444/cas/login");
    await cas.sleep();
    await cas.assertCookie(page);
    await cas.sleep();
    await cas.assertPageTitle(page, "CAS - Central Authentication Service Log In Successful");
    await cas.assertInnerText(page, "#content div h2", "Log In Successful");
    await cas.gotoLogout(page);
    await cas.closeBrowser(browser);

    await verifySsoSessions();

    await cas.doGet("https://localhost:8443/cas/actuator/clusterTopology/topology",
        (res) => {
            assert(res.data.length === 2);
        }, (error) => {
            throw error;
        }, { "Content-Type": "application/json" });
    await cas.doGet("https://localhost:8444/cas/actuator/clusterTopology/topology",
        (res) => {
            assert(res.data.length === 2);
        }, (error) => {
            throw error;
        }, { "Content-Type": "application/json" });

    await verifyTicketStatistics();
    await verifyMcpAcrossNodes();
})();
