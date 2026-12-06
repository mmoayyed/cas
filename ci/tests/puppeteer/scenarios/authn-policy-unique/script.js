const assert = require("assert");
const cas = require("../../cas.js");

const SSO_SESSIONS = "https://localhost:8443/cas/actuator/ssoSessions";
const USERNAME = "casuser";
const REFUSED = "You cannot log in at this time, since you have another active single sign-on session in progress";

/*
 * The "redis" variation runs on the Redis ticket registry; the "default" variation turns it off with
 * CasFeatureModule.TicketRegistry.redis.enabled=false and runs on the default in-memory registry.
 */
const REDIS_TICKET_REGISTRY = process.env.SCENARIO_VARIATION === "redis";

async function redis(...args) {
    return cas.dockerExec("redis_server_master", ["redis-cli", ...args]);
}

/*
 * Counts the user's sessions through the ssoSessions actuator. The Redis ticket registry keeps the keys of the user's
 * ticket-granting tickets in the sorted set CAS_PRINCIPAL:<user>, whose live members are what the unique principal
 * policy counts (countSessionsFor), and the keys of all of the user's tickets in CAS_PRINCIPAL_TICKETS:<user>; tickets
 * are not encrypted here, so <user> is the user id in lower case. Both must be gone once the user has no session.
 * With the default registry, nothing may reach Redis.
 */
async function assertSessionCount(expected) {
    const body = await cas.doRequest(`${SSO_SESSIONS}/users/${USERNAME}`, "GET", {"Accept": "application/json"}, 200);
    const sessions = JSON.parse(body).activeSsoSessions;
    await cas.log(`Single sign-on sessions of ${USERNAME}: ${sessions.length}`);
    assert.equal(sessions.length, expected);
    if (REDIS_TICKET_REGISTRY) {
        assert.equal(await redis("ZCARD", `CAS_PRINCIPAL:${USERNAME}`), `${expected}`);
        if (expected === 0) {
            assert.equal(await redis("EXISTS", `CAS_PRINCIPAL:${USERNAME}`, `CAS_PRINCIPAL_TICKETS:${USERNAME}`), "0");
        }
    } else {
        assert.equal(await redis("--scan", "--pattern", "CAS_*"), "");
    }
}

async function login(page, service) {
    await cas.gotoLogin(page, service);
    await cas.loginWith(page);
    await cas.sleep(1000);
}

async function assertLoggedIn(page, service) {
    if (service === undefined) {
        await cas.assertCookie(page);
    } else {
        await cas.assertTicketParameter(page);
    }
}

/*
 * A first login succeeds; a second login for the same user from another browser context is refused while the first
 * session lives; once the first session is logged out the second context logs in, and logging that one out leaves the
 * user without any session.
 */
async function verifyUniqueSession(browser, firstService = undefined, secondService = undefined) {
    const firstContext = await browser.createBrowserContext();
    const secondContext = await browser.createBrowserContext();
    try {
        await cas.logg(`First login for ${USERNAME} with service ${firstService}`);
        const firstPage = await cas.newPage(firstContext);
        await login(firstPage, firstService);
        await assertLoggedIn(firstPage, firstService);
        await assertSessionCount(1);

        await cas.logg(`Second login for ${USERNAME} from another browser context with service ${secondService}`);
        const secondPage = await cas.newPage(secondContext);
        await login(secondPage, secondService);
        await cas.assertInnerTextStartsWith(secondPage, "#loginErrorsPanel p", REFUSED);
        await cas.assertCookie(secondPage, false);
        await assertSessionCount(1);

        await cas.logg("Logging out the first session");
        await cas.gotoLogout(firstPage);
        await cas.sleep(1000);
        await cas.assertCookie(firstPage, false);
        await assertSessionCount(0);

        await cas.logg("Logging in again from the second browser context");
        await login(secondPage, secondService);
        await assertLoggedIn(secondPage, secondService);
        await assertSessionCount(1);

        await cas.logg("Logging out the second session");
        await cas.gotoLogout(secondPage);
        await cas.sleep(1000);
        await assertSessionCount(0);
    } finally {
        await firstContext.close();
        await secondContext.close();
    }
}

(async () => {
    await cas.logg(`Removing sessions of ${USERNAME} left by an earlier attempt`);
    await cas.doRequest(`${SSO_SESSIONS}/users/${USERNAME}`, "DELETE", {"Accept": "application/json"}, 200);
    await assertSessionCount(0);

    const browser = await cas.newBrowser(cas.browserOptions());
    try {
        await verifyUniqueSession(browser);
        await verifyUniqueSession(browser, "https://localhost:9859/anything/cas", "https://localhost:9859/anything/1");
    } finally {
        await cas.closeBrowser(browser);
    }
})();
