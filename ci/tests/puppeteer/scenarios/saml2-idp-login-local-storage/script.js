const path = require("path");
const cas = require("../../cas.js");
const assert = require("assert");

(async () => {
    await cas.updateLogLevel([{
        "package": "org.springframework.webflow",
        "level": "INFO"
    }]);

    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    const response = await cas.goto(page, "https://localhost:8443/cas/idp/metadata");
    await cas.log(`${response.status()} ${response.statusText()}`);
    assert(response.ok());

    try {
        await cas.gotoLogin(page);
        await cas.sleep(1000);

        await cas.updateDuoSecurityUserStatus("duocode");
        await cas.goto(page, "http://localhost:9443/simplesaml/module.php/core/authenticate.php?as=default-sp");
        await cas.sleep(5000);
        await cas.screenshot(page);
        await cas.loginWith(page, "duocode", "Mellon");
        await cas.sleep(5000);
        await cas.screenshot(page);

        await cas.loginDuoSecurityBypassCode(page, "duocode");
        await cas.sleep(5000);
        await cas.screenshot(page);

        await page.waitForSelector("#table_with_attributes", {visible: true});
        await cas.assertInnerTextContains(page, "#content p", "status page of SimpleSAMLphp");
        await cas.assertVisibility(page, "#table_with_attributes");
        const authData = JSON.parse(await cas.innerHTML(page, "details pre"));
        console.dir(authData, {depth: null, colors: true});
    } finally {
        await cas.screenshot(page);
    }
    await cas.closeBrowser(browser);

    await cas.separator();
    await cas.log("A user whose Duo Security account status is bypass skips Duo, and the service still requires the REFEDS MFA profile");
    await cas.updateDuoSecurityUserStatus("duobypass", "ALLOW");
    const bypassBrowser = await cas.newBrowser(cas.browserOptions());
    try {
        const bypassPage = await cas.newPage(bypassBrowser);
        const duoRequests = [];
        bypassPage.on("request", (request) => {
            if (new URL(request.url()).hostname.endsWith("duosecurity.com")) {
                duoRequests.push(request.url());
            }
        });
        await cas.goto(bypassPage, "http://localhost:9443/simplesaml/module.php/core/authenticate.php?as=refeds-sp");
        await cas.sleep(2000);
        await cas.loginWith(bypassPage, "duobypass", "Mellon");
        await cas.sleep(3000);
        await cas.logPage(bypassPage);
        await bypassPage.waitForSelector("#table_with_attributes", {visible: true});
        await cas.assertInnerTextContains(bypassPage, "#table_with_attributes", "casuser@example.org");
        const bypassAuthData = JSON.parse(await cas.innerHTML(bypassPage, "details pre"));
        await cas.log(bypassAuthData);
        assert(bypassAuthData["saml:sp:AuthnContext"] === "https://refeds.org/profile/mfa");
        assert.equal(duoRequests.length, 0, `The browser was sent to Duo Security: ${duoRequests}`);
    } finally {
        await cas.closeBrowser(bypassBrowser);
    }
    await cas.removeDirectoryOrFile(path.join(__dirname, "/saml-md"));
})();
