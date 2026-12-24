const assert = require("assert");
const cas = require("../../cas.js");

(async () => {
    const sms = await cas.mockSmsServer();
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);

    for (let attempt = 1; attempt <= 2; attempt++) {
        await cas.log(`Failed login attempt #${attempt}`);
        await submitLoginFailure(page);
        await cas.assertInnerTextStartsWith(page, "#content div.banner p", "Authentication attempt has failed");
    }
    await cas.log("The next attempt is throttled, which locks the user and tells the user by email and SMS");
    await submitLoginFailure(page);
    await cas.assertInnerText(page, "#content h2", "Access Denied");

    const message = await cas.extractFromEmail(browser);
    assert(/^casuser was locked after 2 failed attempts from \S+$/.test(message), `Unexpected email ${message}`);
    const text = await sms.waitForMessage("13477465342", (msg) => msg.text === "casuser was locked");
    assert(text.from === "3477465300");

    await cas.log("Another lock of the same user is not told again");
    await cas.sleep(11000);
    for (let attempt = 1; attempt <= 3; attempt++) {
        await submitLoginFailure(page);
    }
    await cas.assertInnerText(page, "#content h2", "Access Denied");
    await cas.sleep(2000);
    assert(sms.messages.filter((msg) => msg.to === "13477465342").length === 1, "The user is told only once");

    await cas.closeBrowser(browser);
    await sms.close();
})();

async function submitLoginFailure(page) {
    await cas.gotoLogin(page);
    await cas.loginWith(page, "casuser", "BadPassword1");
}
