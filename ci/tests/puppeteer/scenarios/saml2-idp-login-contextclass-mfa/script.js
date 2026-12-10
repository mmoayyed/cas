
const path = require("path");
const cas = require("../../cas.js");
const assert = require("assert");

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    const response = await cas.goto(page, "https://localhost:8443/cas/idp/metadata");
    await cas.log(`${response.status()} ${response.statusText()}`);
    assert(response.ok());

    await cas.goto(page, "http://localhost:9443/simplesaml/module.php/core/authenticate.php?as=refeds-sp");
    await cas.sleep(1000);

    await cas.loginWith(page);
    await cas.sleep(2000);

    await cas.log("Fetching Scratch codes from /cas/actuator...");
    const scratch = await cas.fetchGoogleAuthenticatorScratchCode();
    await cas.log(`Using scratch code ${scratch} to login...`);
    await cas.screenshot(page);
    await cas.type(page,"#token", scratch);
    await cas.pressEnter(page);
    await cas.waitForNavigation(page);
    await cas.logPage(page);
    await cas.sleep(3000);
    await cas.screenshot(page);

    await page.waitForSelector("#table_with_attributes", {visible: true});
    await cas.assertInnerTextContains(page, "#content p", "status page of SimpleSAMLphp");
    await cas.assertVisibility(page, "#table_with_attributes");
    const authData = JSON.parse(await cas.innerHTML(page, "details pre"));
    await cas.log(authData);
    assert(authData["saml:sp:AuthnContext"] === "https://refeds.org/profile/mfa");
    
    await cas.gotoLogin(page);
    await cas.assertCookie(page);
    await cas.closeBrowser(browser);

    await cas.separator();
    await cas.log("A user for whom the mapped provider is bypassed signs in without it, and CAS does not claim it");
    const bypassBrowser = await cas.newBrowser(cas.browserOptions());
    const bypassPage = await cas.newPage(bypassBrowser);
    await cas.goto(bypassPage, "http://localhost:9443/simplesaml/module.php/core/authenticate.php?as=refeds-sp");
    await cas.sleep(1000);
    await cas.loginWith(bypassPage, "bypassuser", "Mellon");
    await cas.sleep(3000);
    await cas.logPage(bypassPage);
    await bypassPage.waitForSelector("#table_with_attributes", {visible: true});
    const bypassAuthData = JSON.parse(await cas.innerHTML(bypassPage, "details pre"));
    await cas.log(bypassAuthData);
    assert(bypassAuthData["saml:sp:AuthnContext"] === "urn:oasis:names:tc:SAML:2.0:ac:classes:PasswordProtectedTransport");
    await cas.closeBrowser(bypassBrowser);

    await cas.removeDirectoryOrFile(path.join(__dirname, "/saml-md"));
    
})();

