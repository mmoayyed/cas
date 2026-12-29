const cas = require("../../cas.js");

const SERVICE = "https://localhost:9859/anything/adaptive";

async function loginFrom(page, latitude, longitude) {
    await page.setGeolocation({latitude: latitude, longitude: longitude, accuracy: 50});
    await cas.gotoLogin(page, SERVICE);
    await cas.sleep(2000);
    await cas.loginWith(page);
    await cas.sleep(2000);
}

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const context = browser.defaultBrowserContext();
    await context.overridePermissions("https://localhost:8443/cas/login", ["geolocation"]);
    const page = await cas.newPage(browser);

    await cas.log("Logging in from New York, with no earlier login to compare with...");
    await loginFrom(page, 40.71, -74.005);
    await cas.assertTicketParameter(page);
    await cas.gotoLogout(page);

    await cas.log("Logging in from London seconds later, which would take traveling far faster than an airliner...");
    await loginFrom(page, 51.507, -0.127);
    await cas.assertInnerTextContains(page, "#loginErrorsPanel p", "authentication attempt is determined to be risky");
    await cas.assertCookie(page, false);

    await cas.log("Logging in from Newark, close enough to New York to be location noise...");
    await loginFrom(page, 40.735, -74.172);
    await cas.assertTicketParameter(page);

    await cas.closeBrowser(browser);
})();
