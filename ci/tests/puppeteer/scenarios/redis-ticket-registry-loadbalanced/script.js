const assert = require("assert");
const crypto = require("crypto");
const cas = require("../../cas.js");

async function ensureNoSsoSessionsExistAfterLogout(page, port) {
    const url = `https://localhost:${port}/cas/actuator/ssoSessions?type=ALL`;
    await cas.log(`Navigating to ${url}`);
    await page.goto(url);
    const content = await cas.textContent(page, "body");
    const payload = JSON.parse(content);
    await cas.log(payload);
    assert(payload.totalSsoSessions === 0);
}

async function testBasicLoginLogout(browser) {
    const page = await cas.newPage(browser);
    await logoutEverywhere(page);
    const service = "https://localhost:9859/anything/cas";
    await cas.gotoLogin(page, service);
    await cas.sleep(1000);
    await cas.loginWith(page);
    await cas.sleep(8000);
    await cas.screenshot(page);
    const ticket = await cas.assertTicketParameter(page);
    const payload = await cas.validateTicket(service, ticket);
    const authenticationSuccess = payload.serviceResponse.authenticationSuccess;
    assert(authenticationSuccess.user === "casuser");
    await logoutEverywhere(page);
    await ensureNoSsoSessionsExistAfterLogout(page, 8443);
    await ensureNoSsoSessionsExistAfterLogout(page, 8444);
}

async function logoutEverywhere(page) {
    await cas.gotoLogout(page);
    await cas.goto(page, "https://localhost:8444/cas/logout");
}

async function checkTicketValidationAcrossNodes(browser) {
    const page = await cas.newPage(browser);
    await logoutEverywhere(page);

    const service = "https://localhost:9859/anything/100";
    await cas.gotoLogin(page, service);
    await cas.sleep(1000);
    await cas.loginWith(page);
    await cas.sleep(4000);
    const ticket = await cas.assertTicketParameter(page);

    await cas.log("Validating ticket on second node");
    let payload = await cas.validateTicket(service, ticket, "JSON", 8444);
    const authenticationSuccess = payload.serviceResponse.authenticationSuccess;
    assert(authenticationSuccess.user === "casuser");

    await cas.log(`Validating ticket ${ticket} again on original node`);
    payload = await cas.validateTicket(service, ticket, "JSON", 8443);
    const authenticationFailure = payload.serviceResponse.authenticationFailure;
    assert(authenticationFailure.code === "INVALID_TICKET");

    await logoutEverywhere(page);
}

async function ensureSessionsRecorded(page, port, conditions) {
    await cas.log(`Checking for recorded session via CAS server running on ${port}`);
    const url = `https://localhost:${port}/cas/actuator/ssoSessions?type=ALL`;
    await cas.doGet(url, async (res) => {
        const payload = res.data;
        assert(payload.totalSsoSessions === 1);
        for (const ticket in conditions) {
            await cas.log(`Checking for issued ticket ${ticket}`);
            const service = conditions[ticket];
            assert(payload.activeSsoSessions[0].authenticated_services[ticket].id === service);
        }
    }, (error) => {
        throw error;
    }, {
        "Content-Type": "application/json"
    });
}

async function checkSessionsAreSynced(browser) {
    const page = await cas.newPage(browser);
    await logoutEverywhere(page);

    const s1 = "https://localhost:9859/anything/1";
    const s2 = "https://localhost:9859/anything/2";
    const s3 = "https://localhost:9859/anything/3";

    await cas.log("Getting first ticket");
    await cas.gotoLogin(page, s1);
    await cas.sleep(1000);
    await cas.loginWith(page);
    await cas.sleep(4000);
    const ticket1 = await cas.assertTicketParameter(page);

    await cas.log("Getting second ticket");
    await cas.gotoLogin(page, s2);
    await cas.sleep(3000);
    const ticket2 = await cas.assertTicketParameter(page);

    await cas.log("Getting third ticket");
    await cas.gotoLogin(page, s3);
    await cas.sleep(3000);
    const ticket3 = await cas.assertTicketParameter(page);

    const conditions = {
        [ticket1]: s1,
        [ticket2]: s2,
        [ticket3]: s3
    };
    await cas.sleep(3000);
    await ensureSessionsRecorded(page, 8443, conditions);
    await ensureSessionsRecorded(page, 8444, conditions);

    await logoutEverywhere(page);
}

/**
 * The redisTicketsCache endpoint exposes each node's own first-level cache: a ticket added on one node is cached
 * there and not on the other, evicting it leaves Redis alone, and a ticket removed through the other node is evicted
 * from this node's cache by the registry's messages.
 */
async function checkRedisTicketsCache(browser) {
    const page = await cas.newPage(browser);
    await logoutEverywhere(page);
    const service = "https://localhost:9859/anything/cache";
    await cas.gotoLogin(page, service);
    await cas.sleep(1000);
    await cas.loginWith(page);
    await cas.sleep(3000);
    const ticket = await cas.assertTicketParameter(page);
    const cacheUrl = (port, id) => `https://localhost:${port}/cas/actuator/redisTicketsCache/${id}`;
    const json = {"Accept": "application/json"};

    const cached = await cas.doRequest(cacheUrl(8443, ticket), "GET", json, 200);
    assert(cached.includes(ticket));
    await cas.doRequest(cacheUrl(8444, ticket), "GET", json, 404);

    const sessions = JSON.parse(await cas.doRequest("https://localhost:8443/cas/actuator/ssoSessions?type=ALL", "GET", json, 200));
    const session = sessions.activeSsoSessions.find((entry) => entry.authenticated_services[ticket] !== undefined);
    assert(session !== undefined);
    const tgt = session.ticket_granting_ticket;
    const evicted = await cas.doRequest(cacheUrl(8443, tgt), "DELETE", json, 200);
    assert(evicted.includes(tgt));
    await cas.doRequest(cacheUrl(8443, tgt), "GET", json, 404);
    await cas.doRequest(cacheUrl(8443, tgt), "DELETE", json, 404);
    await cas.gotoLogin(page, undefined, 8443);
    await cas.assertCookie(page);

    const payload = await cas.validateTicket(service, ticket, "JSON", 8444);
    assert(payload.serviceResponse.authenticationSuccess.user === "casuser");
    await cas.sleep(2000);
    await cas.doRequest(cacheUrl(8443, ticket), "GET", json, 404);
    await logoutEverywhere(page);
}

async function checkSsoSessionsWithActuator(browser) {
    await cas.logg("Removing all SSO Sessions");
    await cas.doDelete("https://localhost:8443/cas/actuator/ssoSessions?type=ALL&from=0&count=1000");
    const page = await cas.newPage(browser);
    await logoutEverywhere(page);

    const service = "https://localhost:9859/anything/cas";
    await cas.gotoLogin(page, service);
    await cas.sleep(1000);
    await cas.loginWith(page);
    await cas.sleep(3000);
    const ticket1 = await cas.assertTicketParameter(page);
    const conditions = {
        [ticket1]: service
    };
    for (const port of [8443, 8444]) {
        await ensureSessionsRecorded(page, port, conditions);
    }
    for (const port of [8443, 8444]) {
        await cas.gotoLogin(page, undefined, port);
        await cas.assertCookie(page);
    }
    await cas.log("Removing SSO sessions from original node...");
    await cas.doDelete("https://localhost:8443/cas/actuator/ssoSessions?username=casuser");

    for (const port of [8443, 8444]) {
        await cas.gotoLogin(page, undefined, port);
        await cas.assertCookie(page, false);
    }

    for (const port of [8443, 8444]) {
        const url = `https://localhost:${port}/cas/actuator/ssoSessions?username=casuser`;
        await cas.doGet(url, async (res) => {
            const payload = res.data;
            assert(payload.totalSsoSessions === 0);
        }, (error) => {
            throw error;
        }, {
            "Content-Type": "application/json"
        });
    }
}

const REDIS_CONTAINER = "redis_server_master";

const USER = "casuser";

const ENCRYPTED = process.env.SCENARIO_VARIATION === "encrypted";

const JSON_HEADERS = {"Accept": "application/json"};

/**
 * Digest a value the way RedisKeyGenerator.digest does: the URL-safe Base64 of its SHA-256 digest, without padding.
 */
function digest(value) {
    return crypto.createHash("sha256").update(value, "utf8").digest("base64url");
}

/**
 * The principal as RedisTicketRegistry.toPrincipalKey keys the principal's sessions and ticket index: lower-cased, and
 * digested only when tickets are encrypted (digestIdentifier).
 */
function principalKey(user) {
    const id = user.toLowerCase();
    return ENCRYPTED ? digest(id) : id;
}

function sessionsKey(user) {
    return `CAS_PRINCIPAL:${principalKey(user)}`;
}

function ticketIndexKey(user) {
    return `CAS_PRINCIPAL_TICKETS:${principalKey(user)}`;
}

/**
 * The key of a ticket hash, CAS_TICKET:<prefix>:<digest of the ticket id>, whether tickets are encrypted or not.
 */
function ticketKey(ticketId) {
    return `CAS_TICKET:${ticketId.substring(0, ticketId.indexOf("-"))}:${digest(ticketId)}`;
}

async function redisLines(args, input = undefined) {
    const output = await cas.dockerExec(REDIS_CONTAINER, ["redis-cli", "--raw", ...args], input);
    return output === "" ? [] : output.split("\n").map((line) => line.trim());
}

async function redisKeyExists(key) {
    return (await redisLines(["EXISTS", key]))[0] === "1";
}

async function redisSortedSetMembers(key) {
    return (await redisLines(["ZRANGE", key, "0", "-1"])).sort();
}

async function userSessions(port) {
    const body = await cas.doRequest(`https://localhost:${port}/cas/actuator/ssoSessions/users/${USER}`, "GET", JSON_HEADERS, 200);
    const sessions = JSON.parse(body).activeSsoSessions;
    await cas.log(`Node ${port} lists ${sessions.length} session(s) for ${USER}`);
    return sessions;
}

async function userTickets(port, type) {
    const url = `https://localhost:${port}/cas/actuator/ticketRegistry/query?type=${type}&principal=${USER}&decode=true`;
    return JSON.parse(await cas.doRequest(url, "GET", JSON_HEADERS, 200));
}

async function loginInContext(context, service, port) {
    const page = await cas.newPage(context, true);
    await cas.gotoLogin(page, service, port);
    await cas.sleep(1000);
    await cas.loginWith(page);
    await cas.sleep(3000);
    const ticket = await cas.assertTicketParameter(page);
    return {page, ticket};
}

/**
 * A single sign-on session hands out a service ticket without showing the login form; the ticket validates for the user.
 */
async function assertSingleSignOn(page, service, port, validatingPort) {
    await cas.gotoLogin(page, service, port);
    await cas.sleep(2000);
    const ticket = await cas.assertTicketParameter(page);
    const payload = await cas.validateTicket(service, ticket, "JSON", validatingPort);
    assert.equal(payload.serviceResponse.authenticationSuccess?.user, USER);
    return ticket;
}

/**
 * The ticket hash carries the ticket class in its type field only when the body is the deflated JSON of the ticket; an
 * encrypted body has no type (RedisTicketRegistry.buildTicketAsDocument), which tells the variations apart in Redis.
 */
async function assertTicketStorageFormat(ticketId, ticketClass) {
    const key = ticketKey(ticketId);
    assert(await redisKeyExists(key), `Redis has no hash ${key} for ${ticketId}`);
    const type = await redisLines(["HGET", key, "type"]);
    if (ENCRYPTED) {
        assert.deepEqual(type, [], `Encrypted ticket ${key} must not carry a type: ${type}`);
    } else {
        assert.deepEqual(type, [ticketClass]);
    }
}

/**
 * Every key, and every stored value of the ticket registry, read as the command each key type needs, is free of the
 * given values. The values are read in one redis-cli call with escaped output (--no-raw), so binary bodies stay printable.
 */
async function assertRedisHoldsNoneOf(values) {
    const keys = await redisLines(["--scan"]);
    assert(keys.length > 0);
    for (const key of keys) {
        for (const value of values) {
            assert(!key.includes(value), `Redis key ${key} contains ${value}`);
        }
    }
    const types = await redisLines([], keys.map((key) => `TYPE ${key}`).join("\n"));
    assert.equal(types.length, keys.length);
    const readers = {
        "hash": (key) => `HGETALL ${key}`,
        "zset": (key) => `ZRANGE ${key} 0 -1`,
        "set": (key) => `SMEMBERS ${key}`,
        "list": (key) => `LRANGE ${key} 0 -1`,
        "string": (key) => `GET ${key}`
    };
    const commands = keys
        .map((key, index) => readers[types[index]] === undefined ? undefined : readers[types[index]](key))
        .filter((command) => command !== undefined);
    await cas.log(`Reading ${commands.length} of ${keys.length} Redis keys of types ${[...new Set(types)]}`);
    assert(types.includes("hash"));
    assert(types.includes("zset"));
    const stored = await cas.dockerExec(REDIS_CONTAINER, ["redis-cli", "--no-raw"], commands.join("\n"));
    for (const value of values) {
        assert(!stored.includes(value), `A value stored in Redis contains ${value}`);
    }
}

/**
 * Every single sign-on session of a user stays in the user's session list (CAS_PRINCIPAL:<principal>), whatever the
 * service tracking policy (the variations run MOST_RECENT and ALL): two browsers that log in as the same user on two
 * nodes are both listed by either node and in Redis, logging one of them out leaves the other session working on both
 * nodes, and logging the last one out leaves no session, no ticket and neither the session list nor the ticket index
 * (CAS_PRINCIPAL_TICKETS:<principal>) in Redis. With encryption on, no Redis key or value holds the user id, a ticket id
 * or a service id in clear.
 */
async function checkEverySessionOfUserIsTracked(browser) {
    const contexts = [];
    try {
        await cas.logg(`Removing the sessions of ${USER}`);
        await cas.doRequest(`https://localhost:8443/cas/actuator/ssoSessions/users/${USER}`, "DELETE", JSON_HEADERS, 200);
        await cas.sleep(2000);
        for (const port of [8443, 8444]) {
            assert.equal((await userSessions(port)).length, 0);
        }
        assert(!await redisKeyExists(sessionsKey(USER)), `${sessionsKey(USER)} must be gone once the sessions of ${USER} are removed`);
        assert(!await redisKeyExists(ticketIndexKey(USER)), `${ticketIndexKey(USER)} must be gone once the tickets of ${USER} are removed`);

        const contextA = await browser.createBrowserContext();
        contexts.push(contextA);
        const contextB = await browser.createBrowserContext();
        contexts.push(contextB);

        const serviceA = "https://localhost:9859/anything/redis-session-a";
        const serviceB = "https://localhost:9859/anything/redis-session-b";
        await cas.logg(`Logging in as ${USER} in browser A on 8443 and in browser B on 8444`);
        const loginA = await loginInContext(contextA, serviceA, 8443);
        const loginB = await loginInContext(contextB, serviceB, 8444);
        await cas.sleep(1000);

        let ticketGrantingTicketA = undefined;
        let ticketGrantingTicketB = undefined;
        for (const port of [8443, 8444]) {
            const sessions = await userSessions(port);
            assert.equal(sessions.length, 2, `Node ${port} must list both sessions of ${USER}: ${JSON.stringify(sessions)}`);
            sessions.forEach((session) => assert.equal(session.authenticated_principal, USER));
            const sessionA = sessions.find((session) => session.authenticated_services[loginA.ticket] !== undefined);
            const sessionB = sessions.find((session) => session.authenticated_services[loginB.ticket] !== undefined);
            assert(sessionA !== undefined && sessionB !== undefined);
            assert.notEqual(sessionA.ticket_granting_ticket, sessionB.ticket_granting_ticket);
            if (ticketGrantingTicketA === undefined) {
                ticketGrantingTicketA = sessionA.ticket_granting_ticket;
                ticketGrantingTicketB = sessionB.ticket_granting_ticket;
            }
            assert.equal(sessionA.ticket_granting_ticket, ticketGrantingTicketA);
            assert.equal(sessionB.ticket_granting_ticket, ticketGrantingTicketB);
            assert.equal((await userTickets(port, "TGT")).length, 2);
        }

        await cas.logg(`Checking the session list and the ticket index of ${USER} in Redis`);
        assert.deepEqual(await redisSortedSetMembers(sessionsKey(USER)),
            [ticketKey(ticketGrantingTicketA), ticketKey(ticketGrantingTicketB)].sort());
        const indexed = await redisSortedSetMembers(ticketIndexKey(USER));
        const issued = [ticketGrantingTicketA, ticketGrantingTicketB, loginA.ticket, loginB.ticket].map(ticketKey);
        assert(indexed.includes(ticketKey(ticketGrantingTicketA)) && indexed.includes(ticketKey(ticketGrantingTicketB)),
            `The ticket index of ${USER} must list both ticket-granting tickets: ${indexed}`);
        assert(indexed.every((key) => issued.includes(key)), `The ticket index of ${USER} lists unknown tickets: ${indexed}`);
        await assertTicketStorageFormat(ticketGrantingTicketA, "org.apereo.cas.ticket.TicketGrantingTicketImpl");
        await assertTicketStorageFormat(loginB.ticket, "org.apereo.cas.ticket.ServiceTicketImpl");
        if (ENCRYPTED) {
            await cas.logg("Checking that Redis holds no user id, ticket id or service id in clear");
            await assertRedisHoldsNoneOf([USER, ticketGrantingTicketA, ticketGrantingTicketB, loginA.ticket, loginB.ticket, "localhost:9859"]);
        } else {
            await cas.logg("Checking that Redis keys hold no ticket id in clear");
            const keys = await redisLines(["--scan"]);
            assert(keys.includes(`CAS_PRINCIPAL:${USER}`));
            [ticketGrantingTicketA, ticketGrantingTicketB, loginA.ticket, loginB.ticket]
                .forEach((ticket) => assert(keys.every((key) => !key.includes(ticket)), `A Redis key contains ${ticket}`));
        }

        await cas.logg("Logging out browser B on 8444");
        await cas.gotoLogout(loginB.page, undefined, 8444);
        await cas.sleep(2000);
        for (const port of [8443, 8444]) {
            const sessions = await userSessions(port);
            assert.deepEqual(sessions.map((session) => session.ticket_granting_ticket), [ticketGrantingTicketA]);
        }
        assert.deepEqual(await redisSortedSetMembers(sessionsKey(USER)), [ticketKey(ticketGrantingTicketA)]);
        const remaining = await redisSortedSetMembers(ticketIndexKey(USER));
        assert(remaining.includes(ticketKey(ticketGrantingTicketA)));
        assert(remaining.every((key) => [ticketKey(ticketGrantingTicketA), ticketKey(loginA.ticket)].includes(key)),
            `The ticket index of ${USER} still lists tickets of the session that logged out: ${remaining}`);
        assert(!await redisKeyExists(ticketKey(ticketGrantingTicketB)));
        assert(!await redisKeyExists(ticketKey(loginB.ticket)));

        await cas.logg("Browser A still has single sign-on on both nodes");
        const ticketA2 = await assertSingleSignOn(loginA.page, "https://localhost:9859/anything/redis-session-a2", 8443, 8444);
        const ticketA3 = await assertSingleSignOn(loginA.page, "https://localhost:9859/anything/redis-session-a3", 8444, 8443);

        await cas.logg("Logging out browser A on 8444");
        await cas.gotoLogout(loginA.page, undefined, 8444);
        await cas.sleep(2000);
        for (const port of [8443, 8444]) {
            assert.equal((await userSessions(port)).length, 0);
            assert.equal((await userTickets(port, "TGT")).length, 0);
            assert.equal((await userTickets(port, "ST")).length, 0);
        }
        assert(!await redisKeyExists(sessionsKey(USER)), `${sessionsKey(USER)} must be gone once the last session logged out`);
        assert(!await redisKeyExists(ticketIndexKey(USER)), `${ticketIndexKey(USER)} must be gone once the last session logged out`);
        for (const ticket of [ticketGrantingTicketA, loginA.ticket, ticketA2, ticketA3]) {
            assert(!await redisKeyExists(ticketKey(ticket)), `${ticket} must be gone from Redis`);
        }
    } finally {
        for (const context of contexts) {
            await context.close();
        }
        await cas.doRequest(`https://localhost:8443/cas/actuator/ssoSessions/users/${USER}`, "DELETE", JSON_HEADERS, 0)
            .catch((error) => cas.logr(`Unable to remove the sessions of ${USER}: ${error}`));
    }
}

(async () => {
    let failed = false;
    const browser = await cas.newBrowser(cas.browserOptions());
    const context = await browser.createBrowserContext();
    try {
        await checkSessionsAreSynced(browser);
        await testBasicLoginLogout(browser);
        await checkTicketValidationAcrossNodes(browser);
        await checkRedisTicketsCache(browser);
        await checkSsoSessionsWithActuator(browser);
        await checkEverySessionOfUserIsTracked(browser);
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
