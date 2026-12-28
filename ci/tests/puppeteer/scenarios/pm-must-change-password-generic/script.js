
const cas = require("../../cas.js");

(async () => {
    const browser = await cas.newBrowser(cas.browserOptions());
    const page = await cas.newPage(browser);
    await cas.log("An account refused the service leaves the login form; the next account must change its own password");
    await cas.gotoLogin(page, "https://localhost:9859/anything/restricted");
    await cas.loginWith(page, "casuser", "Mellon");
    await cas.sleep(1000);
    await cas.assertVisibility(page, "#username");
    await cas.loginWith(page, "mustchangepswd", "mustchangepswd");
    await cas.sleep(2000);
    await cas.assertInnerText(page, "#pwdmain h2", "Hello, mustchangepswd. You must change your password.");
    await cas.type(page,"#password", "Jv!e0mKD&dCNl^Q");
    await cas.type(page,"#confirmedPassword", "Jv!e0mKD&dCNl^Q");
    await cas.pressEnter(page);
    await cas.waitForNavigation(page);
    await cas.assertInnerText(page, "#content h2", "Password Change Successful");
    await cas.closeBrowser(browser);
})();
