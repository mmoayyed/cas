const cas = require("../../cas.js");
const assert = require("assert");
const crypto = require("crypto");

const SERVICE = "https://localhost:9859/anything/cas";

async function removeAllSessions() {
    await cas.logg("Removing all SSO Sessions");
    await cas.doDelete("https://localhost:8443/cas/actuator/ssoSessions?type=ALL&from=0&count=100000");
}

async function verifyTicketGrantingTicketCount(count = 0) {
    await cas.doGet("https://localhost:8443/cas/actuator/ticketRegistry/query?type=TGT", async (res) => {
        assert(res.status === 200);
        assert(res.data.length === count);
    }, async (err) => {
        throw err;
    }, {
        "Accept": "application/json",
        "Content-Type": "application/x-www-form-urlencoded"
    });
}

async function testCasApplication() {
    await removeAllSessions();
    const service = "https://localhost:9859/anything/cas";
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    await cas.gotoLogin(page);
    await cas.loginWith(page);
    await cas.assertCookie(page);
    await cas.sleep(5500);

    await cas.log("The SSO session should be gone now.");
    await cas.gotoLogin(page);
    await cas.assertCookie(page, false);

    await cas.log("Creating new SSO session and keeping it alive...");
    await cas.loginWith(page);
    await cas.assertCookie(page);

    await cas.log("Asking for service tickets to ensure SSO session remains updated...");
    for (let i = 0; i < 2; i++) {
        await cas.sleep(1000);
        await cas.gotoLogin(page, service);
        await cas.assertTicketParameter(page);
    }
    await cas.sleep(6000);
    await cas.log("The SSO session should be gone now");
    await cas.gotoLogin(page);
    await cas.assertCookie(page, false);
    await cas.closeBrowser(browser);
    await verifyTicketGrantingTicketCount();
    await removeAllSessions();
}

async function testOidcApplication() {
    
    await removeAllSessions();
    const redirectUri = "https://localhost:9859/anything/oidc";
    const clientId = "client";
    const scope = `${encodeURIComponent("openid profile")}`;
    const url = "https://localhost:8443/cas/oidc/oidcAuthorize?response_type=code"
        + `&client_id=${clientId}&scope=${scope}&`
        + `redirect_uri=${redirectUri}&nonce=3d3a7457f9ad3`;

    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);

    const tokens = [];
    for (let i = 0; i < 5; i++) {
        await cas.log(`Sending OpenID Connect authentication request; attempt #${i}`);
        await cas.goto(page, url);
        await cas.sleep(1000);

        if (i === 0) {
            await cas.loginWith(page);
            await cas.sleep(1000);
        }
        if (await cas.isVisible(page, "#allow")) {
            await cas.click(page, "#allow");
            await cas.waitForNavigation(page);
        }
        await cas.sleep(1000);
        const code = await cas.assertParameter(page, "code");

        await cas.log(`Current code is ${code}`);
        const accessTokenUrl = "https://localhost:8443/cas/oidc/token?grant_type=authorization_code"
            + `&scope=${scope}&client_id=${clientId}&client_secret=secret&redirect_uri=${redirectUri}&code=${code}`;
        const payload = await cas.doPost(accessTokenUrl, "", {
            "Content-Type": "application/json"
        }, (res) => res.data, (error) => {
            throw `Operation failed to obtain access token: ${error}`;
        });
        assert(payload.access_token !== undefined);
        assert(payload.id_token !== undefined);
        assert(payload.refresh_token !== undefined);
        tokens.push(payload);
        await cas.sleep(1000);
    }

    await cas.separator();
    await cas.log("Using refresh tokens to obtain new access tokens...");
    
    const value = `${clientId}:secret`;
    const buff = Buffer.alloc(value.length, value);
    const authzHeader = `Basic ${buff.toString("base64")}`;
    await cas.log(`Authorization header: ${authzHeader}`);
    for (const tokenObject of tokens) {
        const refreshToken = tokenObject["refresh_token"];
        await cas.log(`Using refresh token ${refreshToken}`);
        const accessTokenParams = `grant_type=refresh_token&refresh_token=${refreshToken}`;
        const accessTokenUrl = `https://localhost:8443/cas/oidc/token?${accessTokenParams}`;
        await cas.log(`Calling endpoint: ${accessTokenUrl}`);

        await cas.doPost(accessTokenUrl, "", {
            "Content-Type": "application/json",
            "Authorization": authzHeader
        }, (res) => {
            const result = res.data;
            assert(result.access_token !== undefined);
            assert(result.id_token !== undefined);
            assert(result.refresh_token === undefined);
        }, (error) => {
            throw error;
        });
        await cas.sleep(3000);
    }
    await cas.gotoLogin(page);
    await cas.assertCookie(page);
    
    await cas.sleep(4000);
    await cas.log("The SSO session should be gone now");
    await cas.gotoLogin(page);
    await cas.assertCookie(page, false);
    await cas.closeBrowser(browser);
    await verifyTicketGrantingTicketCount();
    await removeAllSessions();
}

/**
 * The key the Redis ticket registry keeps a ticket-granting ticket under: CAS_TICKET:TGT: followed by the URL-safe
 * Base64 SHA-256 digest of the ticket id (RedisKeyGenerator.digest).
 */
function redisTicketGrantingTicketKey(ticketGrantingTicket) {
    return `CAS_TICKET:TGT:${crypto.createHash("sha256").update(ticketGrantingTicket, "utf8").digest("base64url")}`;
}

async function redisCli(...args) {
    return cas.dockerExec("redis_server_master", ["redis-cli", ...args]);
}

/**
 * Milliseconds until Redis drops the ticket-granting ticket: -2 once the key is gone, -1 for a key without expiration.
 */
async function redisTimeToLive(ticketGrantingTicket) {
    return parseInt(await redisCli("PTTL", redisTicketGrantingTicketKey(ticketGrantingTicket)), 10);
}

async function existsInRedis(ticketGrantingTicket) {
    return (await redisCli("EXISTS", redisTicketGrantingTicketKey(ticketGrantingTicket))) === "1";
}

/**
 * The sessions of the principal that Redis still counts as live: the members of CAS_PRINCIPAL:<principal>, scored by the
 * expiration of their ticket-granting ticket in epoch seconds, from now on, as countSessionsFor counts them.
 */
async function liveSessionsInRedis(principal = "casuser") {
    const now = Math.floor(Date.now() / 1000);
    return parseInt(await redisCli("ZCOUNT", `CAS_PRINCIPAL:${principal}`, `${now}`, "+inf"), 10);
}

async function ssoSessionsFor(principal = "casuser") {
    return cas.doGet(`https://localhost:8443/cas/actuator/ssoSessions/users/${principal}`,
        (res) => res.data.activeSsoSessions, (error) => {
            throw error;
        }, {"Accept": "application/json"});
}

/**
 * A remember-me session lives by the remember-me policy (hard timeout of 60 seconds), not by the regular five-second
 * idle timeout, in CAS and in Redis, while a regular session opened next to it ends after five idle seconds.
 */
async function testRememberMeSession() {
    await removeAllSessions();
    const regularTimeout = 5000;
    const rememberMeTimeout = 60000;
    const browser = await cas.newBrowser(cas.browserOptions());
    try {
        const rememberedPage = await cas.newPage(await browser.createBrowserContext());
        await cas.gotoLogin(rememberedPage);
        await cas.click(rememberedPage, "#rememberMeButton");
        await cas.loginWith(rememberedPage);
        await cas.assertCookie(rememberedPage);

        const regularPage = await cas.newPage(await browser.createBrowserContext());
        await cas.gotoLogin(regularPage);
        await cas.loginWith(regularPage);
        await cas.assertCookie(regularPage);

        const sessions = await ssoSessionsFor();
        assert.equal(sessions.length, 2, `Expected two SSO sessions, found ${JSON.stringify(sessions)}`);
        const remembered = sessions.find((session) => session.remember_me === true)?.ticket_granting_ticket;
        const regular = sessions.find((session) => session.remember_me === false)?.ticket_granting_ticket;
        assert(remembered !== undefined && regular !== undefined);

        let ttl = await redisTimeToLive(remembered);
        await cas.log(`Remember-me session ${remembered} expires from Redis in ${ttl} ms`);
        assert(ttl > regularTimeout && ttl <= rememberMeTimeout, `Unexpected Redis expiration of the remember-me session: ${ttl} ms`);
        const regularTtlAfterLogin = await redisTimeToLive(regular);
        await cas.log(`Regular session ${regular} expires from Redis in ${regularTtlAfterLogin} ms`);

        await cas.log("Waiting past the regular timeout...");
        await cas.sleep(regularTimeout + 1500);
        const regularKeyAfterTimeout = await existsInRedis(regular);
        const liveSessionsAfterTimeout = await liveSessionsInRedis();

        await cas.log("The remember-me session must still be there");
        await cas.gotoLogin(rememberedPage);
        await cas.assertCookie(rememberedPage);
        await cas.assertPageTitle(rememberedPage, "CAS - Central Authentication Service Log In Successful");
        ttl = await redisTimeToLive(remembered);
        await cas.log(`Remember-me session ${remembered} now expires from Redis in ${ttl} ms`);
        assert(ttl > regularTimeout, `The remember-me session must outlive the regular timeout in Redis, yet expires in ${ttl} ms`);

        await cas.log("The regular session must be gone");
        await cas.gotoLogin(regularPage);
        await cas.assertCookie(regularPage, false);
        const remaining = await ssoSessionsFor();
        assert.equal(remaining.length, 1, `Expected only the remember-me session, found ${JSON.stringify(remaining)}`);
        assert.equal(remaining[0].ticket_granting_ticket, remembered);

        /*
         * The regular session leaves Redis at its own idle timeout too: the registry resolves the policy the remember-me
         * policy delegates to, and takes its idle expiration, so the session is gone from Redis and from the principal's
         * live sessions as soon as CAS ends it.
         */
        assert(regularTtlAfterLogin > 0 && regularTtlAfterLogin <= regularTimeout + 500,
            `The regular session must expire from Redis within ${regularTimeout} ms, yet expires in ${regularTtlAfterLogin} ms`);
        assert.equal(regularKeyAfterTimeout, false, "The regular session must be gone from Redis after its idle timeout");
        assert.equal(liveSessionsAfterTimeout, 1, "Redis must count only the remember-me session as live");
    } finally {
        await cas.closeBrowser(browser);
        await removeAllSessions();
    }
}

/**
 * A session that stays in use ends at the maximum lifetime of its policy (15 seconds), although it is never idle for its
 * idle timeout (12 seconds), and leaves Redis at that time: the Redis expiration of the ticket-granting ticket follows its
 * idle expiration, capped by its maximum expiration.
 */
async function testMaximumLifetime() {
    await removeAllSessions();
    const maximumLifetime = 15000;
    const idleTimeout = 12000;
    const browser = await cas.newBrowser(cas.browserOptions());
    try {
        const page = await cas.newPage(await browser.createBrowserContext());
        await cas.gotoLogin(page);
        await cas.loginWith(page);
        const loggedInAt = Date.now();
        await cas.assertCookie(page);
        const sessions = await ssoSessionsFor();
        assert.equal(sessions.length, 1, `Expected one SSO session, found ${JSON.stringify(sessions)}`);
        const ticketGrantingTicket = sessions[0].ticket_granting_ticket;

        await cas.log("Asking for service tickets to keep the SSO session in use...");
        let lastUsedAt = loggedInAt;
        while (Date.now() - loggedInAt < maximumLifetime - 4000) {
            lastUsedAt = Date.now();
            await cas.gotoLogin(page, SERVICE);
            await cas.assertTicketParameter(page);
            const elapsed = Date.now() - loggedInAt;
            const ttl = await redisTimeToLive(ticketGrantingTicket);
            await cas.log(`${elapsed} ms after login, the ticket-granting ticket expires from Redis in ${ttl} ms`);
            assert(ttl > 0, `The ticket-granting ticket must be in Redis while the session is in use, yet its time to live is ${ttl}`);
            assert(ttl <= maximumLifetime - elapsed + 1000,
                `The ticket-granting ticket must expire from Redis by its maximum lifetime, yet expires in ${ttl} ms, ${elapsed} ms after login`);
            await cas.sleep(1500);
        }

        await cas.sleep(Math.max(0, maximumLifetime + 1500 - (Date.now() - loggedInAt)));
        assert(Date.now() - lastUsedAt < idleTimeout, "The session must not have been idle for its idle timeout");
        await cas.log("The maximum lifetime has passed while the session was in use; the session must be gone");
        assert.equal(await existsInRedis(ticketGrantingTicket), false, "The ticket-granting ticket must be gone from Redis");
        assert.equal(await liveSessionsInRedis(), 0, "Redis must count no live session");
        assert.equal((await ssoSessionsFor()).length, 0);
        await cas.gotoLogin(page, SERVICE);
        await cas.assertTicketParameter(page, false);
        await cas.assertCookie(page, false);
    } finally {
        await cas.closeBrowser(browser);
        await removeAllSessions();
    }
}

/**
 * The number of access tokens for the service that the search index of the Redis ticket registry holds: tickets are tagged
 * with the id of their service, which for an access token is the redirect URI it was asked for, and the tag query escapes
 * every character that is not a letter, a digit or an underscore (RedisTicketRegistry.toTagQuery).
 */
async function accessTokensInRedisFor(service) {
    const escaped = service.replace(/[^A-Za-z0-9_]/g, (character) => `\\${character}`);
    const output = await redisCli("FT.SEARCH", "RedisTicketDocumentTagIndex", `@service:{${escaped}} @prefix:{AT}`, "LIMIT", "0", "0");
    return parseInt(output.split("\n")[0], 10);
}

/**
 * An application whose access token policy allows two active tokens gets two access tokens for its code and is refused
 * the third, as OAuth20DefaultAccessTokenFactory counts the tickets issued for the service through the Redis search index.
 * The factory only applies the limit while the single sign-on session the code was issued from is alive (it lives for 15
 * seconds here), so the session is checked after the third request. Tickets of casuser left by an earlier attempt, access
 * tokens included, are removed first through the user's ticket index.
 */
async function testMaximumActiveAccessTokens() {
    await removeAllSessions();
    await cas.doRequest("https://localhost:8443/cas/actuator/ssoSessions/users/casuser", "DELETE", {"Accept": "application/json"}, 200);
    const redirectUri = "https://localhost:9859/anything/limitedaccesstoken";
    assert.equal(await accessTokensInRedisFor(redirectUri), 0);
    const browser = await cas.newBrowser(cas.browserOptions());
    try {
        const page = await cas.newPage(await browser.createBrowserContext());
        await cas.goto(page, "https://localhost:8443/cas/oidc/oidcAuthorize?response_type=code"
            + `&client_id=client3&scope=${encodeURIComponent("openid profile")}&redirect_uri=${redirectUri}&nonce=3d3a7457f9ad3`);
        await cas.loginWith(page);
        await cas.sleep(2000);
        if (await cas.isVisible(page, "#allow")) {
            await cas.click(page, "#allow");
            await cas.waitForNavigation(page);
        }
        const code = await cas.assertParameter(page, "code");
        const accessTokenUrl = "https://localhost:8443/cas/oidc/token?grant_type=authorization_code"
            + `&client_id=client3&client_secret=secret3&redirect_uri=${redirectUri}&code=${code}`;
        for (let i = 0; i < 2; i++) {
            const payload = await cas.doPost(accessTokenUrl, "", {"Content-Type": "application/json"},
                (res) => res.data, (error) => {
                    throw `Operation failed to obtain access token: ${error}`;
                });
            assert(payload.access_token !== undefined);
        }
        await cas.doPost(accessTokenUrl, "", {"Content-Type": "application/json"}, (res) => {
            throw `Operation must fail to obtain access token but it succeeded: ${JSON.stringify(res.data)}`;
        }, (error) => {
            assert.equal(error.response.status, 400);
            assert.equal(error.response.data.error, "invalid_grant");
        });
        assert.equal((await ssoSessionsFor()).length, 1, "The single sign-on session must still be alive");
        assert.equal(await accessTokensInRedisFor(redirectUri), 2);
    } finally {
        await cas.closeBrowser(browser);
        await removeAllSessions();
        await cas.doRequest("https://localhost:8443/cas/actuator/ssoSessions/users/casuser", "DELETE", {"Accept": "application/json"}, 0);
    }
}

(async () => {
    switch (process.env.SCENARIO_VARIATION) {
    case "remember-me":
        await testRememberMeSession();
        break;
    case "maximum-lifetime":
        await testMaximumLifetime();
        await cas.separator();
        await testMaximumActiveAccessTokens();
        break;
    default:
        await testCasApplication();
        await cas.separator();
        await testOidcApplication();
    }
})();

