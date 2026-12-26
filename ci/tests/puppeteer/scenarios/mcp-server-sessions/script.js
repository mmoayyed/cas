const cas = require("../../cas.js");
const assert = require("assert");
const crypto = require("crypto");

const MCP_ENDPOINT = "https://localhost:8443/cas/mcp";
const SESSIONS_ENDPOINT = "https://localhost:8443/cas/actuator/mcpSessions";
const MCP_ADMIN = `Basic ${btoa("mcpadmin:Mellon")}`;

/**
 * The JSON-RPC error code CasMcpSessionBindingFilter answers with when a request names a session that is not bound to its
 * user, or no longer bound at all.
 */
const BINDING_REFUSAL = -32001;

let requestId = 0;

function mcpHeaders(sessionId) {
    const headers = {
        "Content-Type": "application/json",
        "Accept": "application/json, text/event-stream",
        "Authorization": MCP_ADMIN
    };
    if (sessionId !== undefined) {
        headers["Mcp-Session-Id"] = sessionId;
    }
    return headers;
}

function jsonRpc(method, params) {
    requestId++;
    return JSON.stringify({jsonrpc: "2.0", id: requestId, method: method, params: params});
}

function initializeRequest() {
    return jsonRpc("initialize", {
        protocolVersion: "2025-11-25",
        capabilities: {},
        clientInfo: {name: "cas-puppeteer", version: "1.0.0"}
    });
}

/**
 * The reference CAS lists and ends an MCP session by: "mcp:" and the first 16 hex digits of the SHA-256 of its id.
 */
function referenceOf(sessionId) {
    return `mcp:${crypto.createHash("sha256").update(sessionId).digest("hex").substring(0, 16)}`;
}

/**
 * Posts a JSON-RPC message (or sends another method) to the MCP endpoint and answers its status, body and session header,
 * whatever the status.
 */
async function mcpRequest(method, sessionId, body) {
    let status = undefined;
    let session = undefined;
    const response = await cas.doRequest(MCP_ENDPOINT, method, mcpHeaders(sessionId), 0, body,
        async (res) => {
            status = res.statusCode;
            session = res.headers["mcp-session-id"];
        });
    return {status: status, body: response, sessionId: session};
}

async function initialize() {
    const response = await mcpRequest("POST", undefined, initializeRequest());
    assert.equal(response.status, 200, response.body);
    assert(JSON.parse(response.body).result.capabilities.tools !== undefined, response.body);
    assert(response.sessionId !== undefined, "MCP session id must be returned");
    const initialized = await mcpRequest("POST", response.sessionId, JSON.stringify({jsonrpc: "2.0", method: "notifications/initialized"}));
    assert.equal(initialized.status, 202, initialized.body);
    await cas.log(`Started MCP session ${referenceOf(response.sessionId)}`);
    return response.sessionId;
}

async function listTools(sessionId) {
    const response = await mcpRequest("POST", sessionId, jsonRpc("tools/list", {}));
    assert.equal(response.status, 200, response.body);
    return response;
}

async function assertSessionRefused(sessionId) {
    const response = await mcpRequest("POST", sessionId, jsonRpc("tools/list", {}));
    assert.equal(response.status, 404, response.body);
    const error = JSON.parse(response.body).error;
    assert.equal(error.code, BINDING_REFUSAL, response.body);
    assert.equal(error.message, "Session not found", response.body);
}

/**
 * The sessions the mcpSessions endpoint lists. Session ids are bearer credentials: the listing names sessions by
 * reference only, so none of the ids given must appear in it.
 */
async function sessions(...sessionIds) {
    const body = await cas.doRequest(SESSIONS_ENDPOINT, "GET", {"Accept": "application/json"}, 200);
    await cas.log(`MCP sessions: ${body}`);
    for (const sessionId of sessionIds) {
        assert(!body.includes(sessionId), "Session ids must never be listed");
    }
    return JSON.parse(body);
}

async function isListed(sessionId) {
    return (await sessions(sessionId)).some((session) => session.reference === referenceOf(sessionId));
}

(async () => {
    await cas.separator();
    await cas.log("Ending the sessions an earlier attempt may have left, so that they no longer count against the cap");
    for (const session of await sessions()) {
        await cas.doRequest(`${SESSIONS_ENDPOINT}/${encodeURIComponent(session.reference)}`, "DELETE", {"Accept": "application/json"}, 0);
    }

    await cas.separator();
    await cas.log("A session is listed by its reference, with the user who started it, never by its id");
    const first = await initialize();
    await listTools(first);
    const listed = (await sessions(first)).find((session) => session.reference === referenceOf(first));
    assert(listed !== undefined, "The new session must be listed");
    assert.equal(listed.user, "mcpadmin");
    assert(listed.reference.startsWith("mcp:"));
    assert(listed.expires !== undefined && listed.expires !== null, "Sessions with an idle timeout list when they end");

    await cas.log("The client ends its session: it is no longer listed, and a request that names it is refused");
    const ended = await mcpRequest("DELETE", first);
    assert(ended.status >= 200 && ended.status < 300, `The client must be able to end its session: ${ended.status} ${ended.body}`);
    assert(!(await isListed(first)), "A session its client ended must not be listed");
    await assertSessionRefused(first);

    await cas.separator();
    await cas.log("A session left idle for longer than the idle timeout ends");
    const idle = await initialize();
    assert(await isListed(idle), "The new session must be listed");
    await cas.log("Waiting 12 seconds, past the 10-second idle timeout, without using the session...");
    await cas.sleep(12000);
    assert(!(await isListed(idle)), "A session idle for longer than the idle timeout must not be listed");
    await assertSessionRefused(idle);

    await cas.separator();
    await cas.log("A CAS node keeps no more sessions than allowed");
    const second = await initialize();
    const third = await initialize();
    const refused = await mcpRequest("POST", undefined, initializeRequest());
    assert.equal(refused.status, 503, refused.body);
    assert(refused.sessionId === undefined, "A refused session must not be named");
    const error = JSON.parse(refused.body).error;
    assert.equal(error.code, -32603, refused.body);
    assert.equal(error.message, "Max number of sessions reached", refused.body);
    await listTools(second);
    await listTools(third);

    await cas.log("An administrator ends a session through the sessions endpoint, which frees its place");
    const endedByAdministrator = JSON.parse(await cas.doRequest(`${SESSIONS_ENDPOINT}/${encodeURIComponent(referenceOf(second))}`,
        "DELETE", {"Accept": "application/json"}, 200));
    assert.equal(endedByAdministrator.reference, referenceOf(second));
    assert.equal(endedByAdministrator.user, "mcpadmin");
    assert(!JSON.stringify(endedByAdministrator).includes(second), "Session ids must never be returned");
    await cas.doRequest(`${SESSIONS_ENDPOINT}/${encodeURIComponent(referenceOf(second))}`, "DELETE", {"Accept": "application/json"}, 404);
    assert(!(await isListed(second)), "A session an administrator ended must not be listed");
    const fourth = await initialize();
    await listTools(fourth);
    await assertSessionRefused(second);
    await listTools(third);
    const remaining = (await sessions(second, third, fourth)).map((session) => session.reference).sort();
    assert.deepStrictEqual(remaining, [referenceOf(third), referenceOf(fourth)].sort());
})();
