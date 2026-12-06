const assert = require("assert");
const cas = require("../../cas.js");
const querystring = require("querystring");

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
})();
