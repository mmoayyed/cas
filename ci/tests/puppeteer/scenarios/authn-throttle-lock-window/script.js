
const assert = require("assert");
const cas = require("../../cas.js");

const THROTTLES = "https://localhost:8443/cas/actuator/throttles";
const LOCK_WINDOW_SECONDS = 12;

/**
 * Two failed logins within the five second failure range throttle the next attempt, which locks the user for the
 * twelve second lock window: the refusal says how long to wait, attempts stay throttled once the failure range has
 * passed, and the lock is lifted once the lock window has closed. A user locked again while the first lock is
 * remembered is locked for twice as long, and a successful sign-in forgets the earlier locks.
 */
(async () => {
    await cas.doDelete(`${THROTTLES}?clear=true`);
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    await cas.gotoLogout(page);

    const firstLock = await lockUser(page);
    assert(firstLock > LOCK_WINDOW_SECONDS - 3 && firstLock <= LOCK_WINDOW_SECONDS,
        `The first lock must last the lock window, but Retry-After is ${firstLock}`);

    await cas.sleep(6000);
    await cas.log("Log in attempt should remain throttled by the lock window once the failure range has passed");
    await assertThrottled(page);

    await cas.sleep(8000);
    await cas.log("The first lock has closed; failing again locks the user for twice the lock window");
    const secondLock = await lockUser(page);
    assert(secondLock > (2 * LOCK_WINDOW_SECONDS) - 3 && secondLock <= 2 * LOCK_WINDOW_SECONDS,
        `The second lock must last twice the lock window, but Retry-After is ${secondLock}`);
    await cas.sleep((LOCK_WINDOW_SECONDS + 2) * 1000);
    await cas.log("The second lock outlasts the lock window");
    await assertThrottled(page);

    await cas.sleep((secondLock - LOCK_WINDOW_SECONDS) * 1000);
    await cas.log("Once the second lock has closed, the right password logs in");
    await cas.gotoLogin(page);
    await cas.loginWith(page);
    await cas.assertCookie(page);
    await cas.gotoLogout(page);

    await cas.log("A successful sign-in forgets the earlier locks: the next lock lasts the lock window again");
    const thirdLock = await lockUser(page);
    assert(thirdLock > LOCK_WINDOW_SECONDS - 3 && thirdLock <= LOCK_WINDOW_SECONDS,
        `The lock after a successful sign-in must last the lock window, but Retry-After is ${thirdLock}`);

    await cas.doDelete(`${THROTTLES}?username=casuser`);
    await cas.closeBrowser(browser);
})();

/**
 * Fail twice, then make the attempt the failures throttle, which locks the user. The login page is opened once and the
 * later attempts are sent from the form the failed attempt shows again, so that all three fit in the failure range.
 *
 * @param page the page
 * @returns the seconds the refusal asks to wait
 */
async function lockUser(page) {
    await cas.gotoLogin(page);
    for (let i = 1; i <= 2; i++) {
        await cas.log(`Failed log in attempt: ${i}`);
        await cas.loginWith(page, "casuser", "BadPassword1");
        await cas.assertInnerTextStartsWith(page, "#content div.banner p", "Authentication attempt has failed");
    }
    await cas.log("Log in attempt should be throttled");
    const response = await cas.loginWith(page, "casuser", "BadPassword1");
    await cas.assertInnerTextContains(page, "#content p", "You've been throttled.");
    assert.equal(response.status(), 429);
    const retryAfter = Number(response.headers()["retry-after"]);
    await cas.log(`Throttled with Retry-After ${retryAfter}`);
    return retryAfter;
}

async function assertThrottled(page) {
    await cas.gotoLogin(page);
    const response = await cas.loginWith(page);
    await cas.assertInnerTextContains(page, "#content p", "You've been throttled.");
    assert.equal(response.status(), 429);
    assert(Number(response.headers()["retry-after"]) >= 1);
}
