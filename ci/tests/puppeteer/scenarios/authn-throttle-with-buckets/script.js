const cas = require("../../cas.js");
const assert = require("assert");

/**
 * Capacity throttling refuses a login, even with the right password, once the client address has used up its capacity of
 * one authentication request every five seconds, and says when to retry; it lets the client in again once the capacity
 * refills. Failure throttling is on too, and lets a single failed attempt through. The second login page is opened before
 * the first login is sent, so that only typing separates the two logins, well within the five seconds.
 */
(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    try {
        const first = await cas.newPage(await browser.createBrowserContext());
        const second = await cas.newPage(await browser.createBrowserContext());
        await cas.gotoLogin(first);
        await cas.gotoLogin(second);
        await cas.logg("Logging in uses the capacity of the client address");
        let response = await cas.loginWith(first, "casuser", "Mellon", "#username", "#password", 8000);
        assert(response.status() === 200, `First login answered ${response.status()}`);
        assert(response.headers()["x-rate-limit-remaining"] === "0");
        await cas.assertCookie(first);

        await cas.logg("Logging in again at once is refused for capacity, whatever the password");
        response = await cas.loginWith(second, "casuser", "Mellon", "#username", "#password", 8000);
        assert(response.status() === 429, `Second login answered ${response.status()}`);
        assert(response.headers()["x-rate-limit-retry-after-seconds"] !== undefined);
        assert(Number(response.headers()["retry-after"]) >= 1, `Retry-After is ${response.headers()["retry-after"]}`);
        await cas.assertInnerText(second, "#content h2", "Access Denied");
        await cas.assertCookie(second, false);

        await cas.sleep(6000);
        await cas.logg("Once the capacity refills, a wrong password is answered as such");
        const third = await cas.newPage(await browser.createBrowserContext());
        response = await submitLogin(third, "casuser", "BadPassword1");
        assert(response.status() === 401, `Failed login answered ${response.status()}`);
        await cas.assertInnerTextStartsWith(third, "#content div.banner p", "Authentication attempt has failed");

        await cas.sleep(6000);
        await cas.logg("Once the capacity refills again, the right password logs in");
        const fourth = await cas.newPage(await browser.createBrowserContext());
        response = await submitLogin(fourth, "casuser", "Mellon");
        assert(response.status() === 200, `Last login answered ${response.status()}`);
        await cas.assertCookie(fourth);
    } finally {
        await cas.closeBrowser(browser);
    }
})();

async function submitLogin(page, user, password) {
    await cas.gotoLogin(page);
    return cas.loginWith(page, user, password, "#username", "#password", 8000);
}
