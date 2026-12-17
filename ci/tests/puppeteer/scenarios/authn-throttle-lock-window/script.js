
const cas = require("../../cas.js");

/**
 * Two failed logins within the five second failure range throttle the next attempt, which locks the user for the
 * twelve second lock window: attempts stay throttled once the failure range has passed, and the right password logs in
 * once the lock window has closed.
 */
(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);

    for (let i = 1; i <= 2; i++) {
        await cas.log(`Failed log in attempt: ${i}`);
        await submitLoginFailure(page);
        await cas.assertInnerTextStartsWith(page, "#content div.banner p", "Authentication attempt has failed");
    }

    await cas.log("Log in attempt should be throttled");
    await submitLoginFailure(page);
    await cas.assertInnerTextContains(page, "#content p", "You've been throttled.");

    await cas.sleep(6000);
    await cas.log("Log in attempt should remain throttled by the lock window once the failure range has passed");
    await cas.gotoLogin(page);
    await cas.loginWith(page);
    await cas.assertInnerTextContains(page, "#content p", "You've been throttled.");

    await cas.sleep(8000);
    await cas.gotoLogin(page);
    await cas.loginWith(page);
    await cas.assertCookie(page);

    await cas.closeBrowser(browser);
})();

async function submitLoginFailure(page) {
    await cas.gotoLogin(page);
    await cas.loginWith(page, "casuser", "BadPassword1");
}
