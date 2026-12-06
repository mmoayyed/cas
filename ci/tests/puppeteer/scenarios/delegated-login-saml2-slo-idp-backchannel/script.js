
const cas = require("../../cas.js");
const path = require("path");
const assert = require("assert");
const crypto = require("crypto");

const ssoSessionsUrl = "https://localhost:8443/cas/actuator/ssoSessions";
const principal = "user1@example.com";
const onRedis = process.env.SCENARIO_VARIATION === "redis";

/**
 * The key the Redis ticket registry keeps a ticket-granting ticket under: CAS_TICKET:TGT: followed by the URL-safe
 * Base64 SHA-256 digest of the ticket id (RedisKeyGenerator.digest), whether tickets are encrypted or not.
 */
function redisTicketGrantingTicketKey(ticketGrantingTicket) {
    return `CAS_TICKET:TGT:${crypto.createHash("sha256").update(ticketGrantingTicket, "utf8").digest("base64url")}`;
}

/**
 * The keys of the ticket-granting tickets the Redis search index finds for the session index, with the query the
 * registry builds for delegated single logout: the attributes tag sessionindex=<value> and the TGT prefix tag, every
 * character other than a letter, a digit or an underscore escaped (RedisTicketRegistry.toTagQuery).
 */
async function searchRedisSessionsBySessionIndex(sessionIndex) {
    const tag = `sessionindex=${sessionIndex}`.replace(/[^\p{L}\p{N}_]/gu, (character) => `\\${character}`);
    const output = await cas.dockerExec("redis_server_master",
        ["redis-cli", "FT.SEARCH", "RedisTicketDocumentTagIndex", `@attributes:{${tag}} @prefix:{TGT}`, "NOCONTENT"]);
    return output.split("\n").map((line) => line.trim()).filter((line) => line.length > 0).slice(1);
}

/**
 * Checks that the principal's single sign-on session is still there, or gone: in the sessions the ssoSessions endpoint
 * lists for the principal and, on Redis, in the ticket-granting ticket key.
 */
async function verifySsoSession(ticketGrantingTicket, alive) {
    const sessions = await cas.doGet(`${ssoSessionsUrl}/users/${encodeURIComponent(principal)}`,
        (res) => res.data.activeSsoSessions, (error) => {
            throw error;
        }, {"Accept": "application/json"});
    if (alive) {
        assert.equal(sessions.length, 1, `Expected one SSO session for ${principal}, found ${JSON.stringify(sessions)}`);
        assert.equal(sessions[0].ticket_granting_ticket, ticketGrantingTicket);
    } else {
        assert.equal(sessions.length, 0, `Expected no SSO session for ${principal}, found ${JSON.stringify(sessions)}`);
    }
    if (onRedis) {
        const exists = await cas.dockerExec("redis_server_master", ["redis-cli", "EXISTS", redisTicketGrantingTicketKey(ticketGrantingTicket)]);
        assert.equal(exists, alive ? "1" : "0", `Ticket-granting ticket key must ${alive ? "" : "not "}exist in Redis`);
    }
}

/**
 * Sends a SAML2 LogoutRequest from the identity provider over the back channel. Each request gets its own id, so that
 * a request is never refused as a replay of an earlier one.
 */
async function sendBackChannelLogoutRequest(sessionIndex) {
    const logoutRequest = `
    <samlp:LogoutRequest xmlns:samlp="urn:oasis:names:tc:SAML:2.0:protocol" xmlns:saml="urn:oasis:names:tc:SAML:2.0:assertion"
        ID="_${crypto.randomBytes(20).toString("hex")}"
        Version="2.0" IssueInstant="2023-07-18T01:13:06Z" Destination="http://localhost:8443/cas/login?client_name=SAML2Client">
        <saml:Issuer>http://localhost:9443/simplesaml/saml2/idp/metadata.php</saml:Issuer>
    <saml:NameID SPNameQualifier="urn:mace:saml:pac4j.org" Format="urn:oasis:names:tc:SAML:2.0:nameid-format:transient">_f92cc1834efc0f73e9c09f482fce80037a6251e7</saml:NameID>
    <samlp:SessionIndex>${sessionIndex}</samlp:SessionIndex>
    </samlp:LogoutRequest>`;
    const logoutUrl = `https://localhost:8443/cas/login?client_name=SAML2Client&SAMLRequest=${logoutRequest}&RelayState=_e0d9e4dddf88cc6a4979d677aefdca4881954e8102`;
    await cas.doPost(logoutUrl, {}, {
        "Content-Type": "text/xml"
    }, (res) => {
        cas.log(res.status);
        assert(res.status === 200);
    }, (err) => {
        throw err;
    });
}

(async () => {
    await cas.logg("Removing all SSO Sessions");
    await cas.doDelete(`${ssoSessionsUrl}`);

    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);

    await cas.goto(page, "https://localhost:8444");
    await cas.sleep(1000);

    await cas.log("Accessing protected CAS application");
    await cas.goto(page, "https://localhost:8444/protected");
    await cas.logPage(page);

    await cas.sleep(2000);
    await cas.screenshot(page);

    await cas.assertVisibility(page, "#loginProviders");
    await cas.assertVisibility(page, "li #SAML2Client");

    await cas.log("Choosing SAML2 identity provider for login...");
    await cas.click(page, "li #SAML2Client");
    await cas.waitForNavigation(page);

    await cas.loginWith(page, "user1", "password");
    await cas.sleep(2000);

    await cas.log("Checking CAS application access...");
    await cas.logPage(page);
    await cas.screenshot(page);
    await cas.assertPageUrlStartsWith(page, "https://localhost:8444/protected");
    await cas.assertInnerTextContains(page, "div.starter-template h2 span", "user1@example.com");

    await cas.log("Checking CAS SSO session...");
    await cas.gotoLogin(page);
    await cas.screenshot(page);
    await cas.assertCookie(page);
    await cas.assertPageTitle(page, "CAS - Central Authentication Service Log In Successful");
    await cas.assertInnerText(page, "#content div h2", "Log In Successful");

    await cas.log(`Navigating to ${ssoSessionsUrl}`);
    await page.goto(ssoSessionsUrl);
    const content = await cas.textContent(page, "body");
    const payload = JSON.parse(content);
    await cas.log(payload);
    const sessionIndex = payload.activeSsoSessions[0].principal_attributes.sessionindex;
    await cas.log(`Session index captured is ${sessionIndex}`);
    const ticketGrantingTicket = payload.activeSsoSessions[0].ticket_granting_ticket;
    await cas.log(`Ticket-granting ticket of the session is ${ticketGrantingTicket}`);
    await verifySsoSession(ticketGrantingTicket, true);
    if (onRedis) {
        await cas.log("Checking that the Redis search index finds the session by its session index");
        const keys = await searchRedisSessionsBySessionIndex(`${sessionIndex}`);
        assert.deepEqual(keys, [redisTicketGrantingTicketKey(ticketGrantingTicket)]);
    }

    await cas.log("Sending back-channel logout request with an unknown session index; the session must remain");
    await cas.sleep(3000);
    await sendBackChannelLogoutRequest(`_${crypto.randomBytes(20).toString("hex")}`);
    await cas.sleep(1000);
    await verifySsoSession(ticketGrantingTicket, true);

    await cas.log("Sending back-channel logout request via POST");
    await sendBackChannelLogoutRequest(sessionIndex);

    await cas.sleep(2000);
    await cas.log("The back-channel logout request must have ended the SSO session");
    await verifySsoSession(ticketGrantingTicket, false);
    if (onRedis) {
        assert.deepEqual(await searchRedisSessionsBySessionIndex(`${sessionIndex}`), []);
    }

    await cas.log("Invoking SAML2 identity provider SLO...");
    await cas.goto(page, "http://localhost:9443/simplesaml/saml2/idp/SingleLogoutService.php?ReturnTo=https://apereo.github.io");
    await cas.sleep(4000);
    await cas.log("SAML2 logout response sent; should now be returning to target URL...");
    await cas.goto(page, "http://localhost:9443/simplesaml/saml2/idp/SingleLogoutService.php?ReturnTo=https://apereo.github.io");
    await cas.logPage(page);
    await cas.assertPageUrlStartsWith(page, "https://apereo.github.io");

    await cas.log("Going to CAS login page to check for session termination");
    await cas.gotoLogin(page);
    await cas.sleep(2000);
    await cas.screenshot(page);

    await cas.log("Accessing protected CAS application");
    await cas.goto(page, "https://localhost:8444/protected");
    await cas.sleep(3000);
    await cas.screenshot(page);
    await cas.logPage(page);
    await cas.assertPageUrlStartsWith(page, "https://localhost:8443/cas/login");
    await cas.assertCookie(page, false);
    await cas.removeDirectoryOrFile(path.join(__dirname, "/saml-md"));
    
    await cas.closeBrowser(browser);
})();

